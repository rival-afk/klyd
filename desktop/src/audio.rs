use crate::config::{EqSettings, LoudnessSettings};
use crate::limiter::LimiterSource;
use crate::loudness::LoudnessSource;
use crate::stretch::{Rate, StretchSource};
use crossbeam_channel::{bounded, Receiver, Sender, TryRecvError};
use rodio::source::SeekError;
use rodio::{ChannelCount, SampleRate};
use rodio::{Decoder, DeviceSinkBuilder, Player, Source};
use std::fs::File;
use std::io::BufReader;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

#[derive(Clone, Debug)]
pub enum AudioCmd {
    Play {
        path: PathBuf,
        start_ms: u64,
        duration_ms: u64,
    },
    Pause,
    Resume,
    Toggle,
    Stop,
    Seek(u64),
    SetVolume(f32),
    SetEq(EqSettings),
    SetLoudness(LoudnessSettings),
    SetRate(Rate),
    Shutdown,
}

#[derive(Clone, Debug)]
pub enum AudioEvent {
    TrackEnded,
    Prepared {
        path: PathBuf,
        duration_ms: u64,
    },
    Error(String),
    DeviceError(String),
}

#[derive(Clone, Debug, Default)]
pub struct Snapshot {
    pub path: Option<PathBuf>,
    pub position_ms: u64,
    pub duration_ms: u64,
    pub playing: bool,
    pub volume: f32,
    pub device_ok: bool,
}

pub struct AudioHandle {
    tx: Sender<AudioCmd>,
    events: Receiver<AudioEvent>,
    snapshot: Arc<Mutex<Snapshot>>,
    _thread: std::thread::JoinHandle<()>,
}

impl AudioHandle {
    pub fn spawn(volume: f32, eq: EqSettings, loudness: LoudnessSettings) -> Self {
        let (cmd_tx, cmd_rx) = bounded(64);
        let (event_tx, event_rx) = bounded(128);
        let snapshot = Arc::new(Mutex::new(Snapshot {
            volume,
            device_ok: false,
            ..Default::default()
        }));
        let snap = snapshot.clone();
        let handle = std::thread::Builder::new()
            .name("klyd-audio".to_string())
            .spawn(move || audio_thread(cmd_rx, event_tx, snap, volume, eq, loudness))
            .expect("cannot spawn audio thread");
        Self {
            tx: cmd_tx,
            events: event_rx,
            snapshot,
            _thread: handle,
        }
    }

    pub fn send(&self, cmd: AudioCmd) {
        let _ = self.tx.send(cmd);
    }

    pub fn drain(&self) -> Vec<AudioEvent> {
        let mut out = Vec::new();
        loop {
            match self.events.try_recv() {
                Ok(event) => out.push(event),
                Err(TryRecvError::Empty | TryRecvError::Disconnected) => break,
            }
        }
        out
    }

    pub fn snapshot(&self) -> Snapshot {
        self.snapshot
            .lock()
            .map(|s| s.clone())
            .unwrap_or_default()
    }
}

fn audio_thread(
    cmds: Receiver<AudioCmd>,
    events: Sender<AudioEvent>,
    snapshot: Arc<Mutex<Snapshot>>,
    mut volume: f32,
    eq: EqSettings,
    loudness: LoudnessSettings,
) {
    let stream = match DeviceSinkBuilder::open_default_sink() {
        Ok(stream) => stream,
        Err(err) => {
            let _ = events.send(AudioEvent::DeviceError(err.to_string()));
            if let Ok(mut snap) = snapshot.lock() {
                snap.device_ok = false;
            }
            // Keep the command channel drained so the UI stays responsive and
            // reports a meaningful error on each attempt.
            while let Ok(cmd) = cmds.recv() {
                match cmd {
                    AudioCmd::Shutdown => break,
                    AudioCmd::SetVolume(v) => volume = v,
                    AudioCmd::Play { .. } => {
                        let _ = events.send(AudioEvent::Error(
                            "Аудиоустройство не найдено".to_string(),
                        ));
                    }
                    _ => {}
                }
            }
            return;
        }
    };

    let mixer = stream.mixer().clone();
    let eq_params = Arc::new(Mutex::new(eq));
    let loudness_params = Arc::new(Mutex::new(loudness));
    let rate = Arc::new(Mutex::new(Rate::default()));
    let position_ms = Arc::new(AtomicU64::new(0));
    let mut player: Option<Player> = None;
    let mut duration_ms = 0u64;
    let mut paused = false;
    let mut ended_reported = false;
    let mut last_publish = Instant::now();

    if let Ok(mut snap) = snapshot.lock() {
        snap.device_ok = true;
        snap.volume = volume;
    }

    loop {
        let cmd = match cmds.recv_timeout(Duration::from_millis(100)) {
            Ok(cmd) => Some(cmd),
            Err(crossbeam_channel::RecvTimeoutError::Timeout) => None,
            Err(crossbeam_channel::RecvTimeoutError::Disconnected) => break,
        };

        if let Some(cmd) = cmd {
            match cmd {
                AudioCmd::Play {
                    path,
                    start_ms,
                    duration_ms: known_duration,
                } => {
                    player = None;
                    ended_reported = false;
                    position_ms.store(start_ms, Ordering::Relaxed);
                    match open_player(
                        &mixer,
                        &path,
                        eq_params.clone(),
                        loudness_params.clone(),
                        rate.clone(),
                        position_ms.clone(),
                        volume,
                    ) {
                        Ok(p) => {
                            if start_ms > 0 {
                                if let Err(err) = p.try_seek(Duration::from_millis(start_ms)) {
                                    let _ = events.send(AudioEvent::Error(format!(
                                        "Не удалось перемотать: {err}"
                                    )));
                                }
                            }
                            duration_ms = known_duration;
                            p.play();
                            paused = false;
                            player = Some(p);
                            let _ = events.send(AudioEvent::Prepared {
                                path: path.clone(),
                                duration_ms,
                            });
                            if let Ok(mut snap) = snapshot.lock() {
                                snap.path = Some(path);
                                snap.position_ms = start_ms;
                                snap.duration_ms = duration_ms;
                                snap.playing = true;
                                snap.volume = volume;
                                snap.device_ok = true;
                            }
                        }
                        Err(err) => {
                            player = None;
                            let _ = events.send(AudioEvent::Error(err));
                            if let Ok(mut snap) = snapshot.lock() {
                                snap.playing = false;
                                snap.path = None;
                            }
                        }
                    }
                }
                AudioCmd::Pause => {
                    if let Some(p) = &player {
                        p.pause();
                    }
                    paused = true;
                    if let Ok(mut snap) = snapshot.lock() {
                        snap.playing = false;
                    }
                }
                AudioCmd::Resume => {
                    if let Some(p) = &player {
                        p.play();
                    }
                    paused = false;
                    if let Ok(mut snap) = snapshot.lock() {
                        snap.playing = true;
                    }
                }
                AudioCmd::Toggle => {
                    if paused {
                        if let Some(p) = &player {
                            p.play();
                        }
                        paused = false;
                        if let Ok(mut snap) = snapshot.lock() {
                            snap.playing = true;
                        }
                    } else {
                        if let Some(p) = &player {
                            p.pause();
                        }
                        paused = true;
                        if let Ok(mut snap) = snapshot.lock() {
                            snap.playing = false;
                        }
                    }
                }
                AudioCmd::Stop => {
                    player = None;
                    paused = false;
                    position_ms.store(0, Ordering::Relaxed);
                    if let Ok(mut snap) = snapshot.lock() {
                        snap.playing = false;
                        snap.position_ms = 0;
                        snap.path = None;
                    }
                }
                AudioCmd::Seek(ms) => {
                    if let Some(p) = &player {
                        if let Err(err) = p.try_seek(Duration::from_millis(ms)) {
                            let _ = events.send(AudioEvent::Error(format!(
                                "Не удалось перемотать: {err}"
                            )));
                        } else {
                            position_ms.store(ms, Ordering::Relaxed);
                            if let Ok(mut snap) = snapshot.lock() {
                                snap.position_ms = ms;
                            }
                        }
                    }
                }
                AudioCmd::SetVolume(v) => {
                    volume = v.clamp(0.0, 1.5);
                    if let Some(p) = &player {
                        p.set_volume(volume);
                    }
                    if let Ok(mut snap) = snapshot.lock() {
                        snap.volume = volume;
                    }
                }
                AudioCmd::SetEq(settings) => {
                    if let Ok(mut params) = eq_params.lock() {
                        *params = settings;
                    }
                }
                AudioCmd::SetLoudness(settings) => {
                    if let Ok(mut params) = loudness_params.lock() {
                        *params = settings;
                    }
                }
                AudioCmd::SetRate(value) => {
                    if let Ok(mut params) = rate.lock() {
                        *params = value.clamped();
                    }
                }
                AudioCmd::Shutdown => break,
            }
        }

        if let Some(p) = &player {
            if p.empty() && !ended_reported {
                ended_reported = true;
                position_ms.store(duration_ms, Ordering::Relaxed);
                let _ = events.send(AudioEvent::TrackEnded);
                if let Ok(mut snap) = snapshot.lock() {
                    snap.playing = false;
                    snap.position_ms = duration_ms;
                }
                player = None;
            } else if !p.empty() {
                let pos = position_ms.load(Ordering::Relaxed);
                if last_publish.elapsed() >= Duration::from_millis(200) {
                    last_publish = Instant::now();
                    if let Ok(mut snap) = snapshot.lock() {
                        snap.position_ms = pos.min(duration_ms.max(pos));
                        snap.duration_ms = duration_ms;
                        snap.playing = !paused;
                        snap.volume = volume;
                    }
                }
            }
        }
    }

    drop(player);
    drop(stream);
}

fn open_player(
    mixer: &rodio::mixer::Mixer,
    path: &std::path::Path,
    eq: Arc<Mutex<EqSettings>>,
    loudness: Arc<Mutex<LoudnessSettings>>,
    rate: Arc<Mutex<Rate>>,
    position_ms: Arc<AtomicU64>,
    volume: f32,
) -> Result<Player, String> {
    let file = File::open(path).map_err(|err| format!("Не удалось открыть файл: {err}"))?;
    let decoder = Decoder::new(BufReader::new(file))
        .map_err(|err| format!("Не удалось декодировать: {err}"))?;
    // Same chain shape as Android: stretcher -> equalizer -> loudness -> limiter.
    // Tempo and pitch are applied by Signalsmith instead of rodio's resampler,
    // so changing speed no longer shifts the pitch.
    let stretched = StretchSource::new(decoder, rate, position_ms);
    let equalized = EqSource::new(stretched, eq);
    let normalized = LoudnessSource::new(equalized, loudness);
    let limited = LimiterSource::new(normalized);
    let player = Player::connect_new(mixer);
    player.set_volume(volume);
    player.append(limited);
    Ok(player)
}

// ---------------------------------------------------------------------------
// Equalizer

#[derive(Clone, Copy, Debug, Default)]
struct Biquad {
    b0: f32,
    b1: f32,
    b2: f32,
    a1: f32,
    a2: f32,
    z1: f32,
    z2: f32,
}

impl Biquad {
    fn bypass() -> Self {
        Self {
            b0: 1.0,
            ..Default::default()
        }
    }

    fn process(&mut self, x: f32) -> f32 {
        let y = self.b0 * x + self.z1;
        self.z1 = self.b1 * x - self.a1 * y + self.z2;
        self.z2 = self.b2 * x - self.a2 * y;
        y
    }

    fn peaking(fs: f32, freq: f32, q: f32, db: f32) -> Self {
        if db.abs() < 0.001 || fs <= 0.0 {
            return Self::bypass();
        }
        let a = 10f32.powf(db / 40.0);
        let w0 = 2.0 * std::f32::consts::PI * freq / fs;
        let alpha = w0.sin() / (2.0 * q);
        let cos = w0.cos();
        let b0 = 1.0 + alpha * a;
        let b1 = -2.0 * cos;
        let b2 = 1.0 - alpha * a;
        let a0 = 1.0 + alpha / a;
        let a1 = -2.0 * cos;
        let a2 = 1.0 - alpha / a;
        Self {
            b0: b0 / a0,
            b1: b1 / a0,
            b2: b2 / a0,
            a1: a1 / a0,
            a2: a2 / a0,
            ..Default::default()
        }
    }

    fn low_shelf(fs: f32, freq: f32, db: f32) -> Self {
        if db.abs() < 0.001 || fs <= 0.0 {
            return Self::bypass();
        }
        let a = 10f32.powf(db / 40.0);
        let w0 = 2.0 * std::f32::consts::PI * freq / fs;
        let cos = w0.cos();
        let sin = w0.sin();
        let alpha = sin / 2.0 * 2f32.sqrt();
        let two_sqrt_a_alpha = 2.0 * a.sqrt() * alpha;
        let b0 = a * ((a + 1.0) - (a - 1.0) * cos + two_sqrt_a_alpha);
        let b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cos);
        let b2 = a * ((a + 1.0) - (a - 1.0) * cos - two_sqrt_a_alpha);
        let a0 = (a + 1.0) + (a - 1.0) * cos + two_sqrt_a_alpha;
        let a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cos);
        let a2 = (a + 1.0) + (a - 1.0) * cos - two_sqrt_a_alpha;
        Self {
            b0: b0 / a0,
            b1: b1 / a0,
            b2: b2 / a0,
            a1: a1 / a0,
            a2: a2 / a0,
            ..Default::default()
        }
    }

    fn high_shelf(fs: f32, freq: f32, db: f32) -> Self {
        if db.abs() < 0.001 || fs <= 0.0 {
            return Self::bypass();
        }
        let a = 10f32.powf(db / 40.0);
        let w0 = 2.0 * std::f32::consts::PI * freq / fs;
        let cos = w0.cos();
        let sin = w0.sin();
        let alpha = sin / 2.0 * 2f32.sqrt();
        let two_sqrt_a_alpha = 2.0 * a.sqrt() * alpha;
        let b0 = a * ((a + 1.0) + (a - 1.0) * cos + two_sqrt_a_alpha);
        let b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cos);
        let b2 = a * ((a + 1.0) + (a - 1.0) * cos - two_sqrt_a_alpha);
        let a0 = (a + 1.0) - (a - 1.0) * cos + two_sqrt_a_alpha;
        let a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cos);
        let a2 = (a + 1.0) - (a - 1.0) * cos - two_sqrt_a_alpha;
        Self {
            b0: b0 / a0,
            b1: b1 / a0,
            b2: b2 / a0,
            a1: a1 / a0,
            a2: a2 / a0,
            ..Default::default()
        }
    }
}

const BAND_FREQS: [f32; 8] = [60.0, 150.0, 400.0, 1_000.0, 2_000.0, 4_000.0, 8_000.0, 16_000.0];

struct EqSource<S> {
    inner: S,
    params: Arc<Mutex<EqSettings>>,
    filters: Vec<Vec<Biquad>>,
    channels: usize,
    sample_rate: f32,
    channel: usize,
    frames: usize,
    cached: EqSettings,
    preamp: f32,
}

impl<S: Source<Item = f32>> EqSource<S> {
    fn new(inner: S, params: Arc<Mutex<EqSettings>>) -> Self {
        let channels = inner.channels().get() as usize;
        let sample_rate = inner.sample_rate().get() as f32;
        let settings = params.lock().map(|p| p.clone()).unwrap_or_default();
        let mut this = Self {
            inner,
            params,
            filters: vec![Vec::new(); channels.max(1)],
            channels: channels.max(1),
            sample_rate,
            channel: 0,
            frames: 0,
            cached: settings.clone(),
            preamp: preamp(&settings),
        };
        this.rebuild(&settings);
        this
    }

    fn rebuild(&mut self, settings: &EqSettings) {
        self.preamp = preamp(settings);
        for channel in &mut self.filters {
            channel.clear();
            if !settings.enabled {
                continue;
            }
            channel.push(Biquad::low_shelf(self.sample_rate, 100.0, settings.bass_db));
            channel.push(Biquad::high_shelf(self.sample_rate, 10_000.0, settings.treble_db));
            for (i, freq) in BAND_FREQS.iter().enumerate() {
                channel.push(Biquad::peaking(
                    self.sample_rate,
                    *freq,
                    1.0,
                    settings.bands_db[i],
                ));
            }
        }
    }

    fn refresh(&mut self) {
        let settings = match self.params.lock() {
            Ok(params) => params.clone(),
            Err(_) => return,
        };
        if settings.enabled == self.cached.enabled
            && (settings.preamp_db - self.cached.preamp_db).abs() < 0.001
            && (settings.bass_db - self.cached.bass_db).abs() < 0.001
            && (settings.treble_db - self.cached.treble_db).abs() < 0.001
            && settings
                .bands_db
                .iter()
                .zip(self.cached.bands_db.iter())
                .all(|(a, b)| (a - b).abs() < 0.001)
        {
            return;
        }
        self.rebuild(&settings);
        self.cached = settings;
    }
}

fn preamp(settings: &EqSettings) -> f32 {
    if settings.enabled {
        10f32.powf(settings.preamp_db / 20.0)
    } else {
        1.0
    }
}

impl<S: Source<Item = f32>> Iterator for EqSource<S> {
    type Item = f32;

    fn next(&mut self) -> Option<f32> {
        let sample = self.inner.next()?;
        let settings_enabled = self.cached.enabled;
        if !settings_enabled {
            self.channel = (self.channel + 1) % self.channels;
            self.frames = self.frames.wrapping_add(1);
            if self.frames % 1024 == 0 {
                self.refresh();
            }
            return Some(sample);
        }
        let channel = self.channel;
        self.channel = (self.channel + 1) % self.channels;
        self.frames = self.frames.wrapping_add(1);
        if self.frames % 1024 == 0 {
            self.refresh();
        }
        let mut value = sample * self.preamp;
        if let Some(filters) = self.filters.get_mut(channel) {
            for filter in filters.iter_mut() {
                value = filter.process(value);
            }
        }
        Some(value)
    }
}

impl<S: Source<Item = f32>> Source for EqSource<S> {
    fn current_span_len(&self) -> Option<usize> {
        self.inner.current_span_len()
    }

    fn channels(&self) -> ChannelCount {
        self.inner.channels()
    }

    fn sample_rate(&self) -> SampleRate {
        self.inner.sample_rate()
    }

    fn total_duration(&self) -> Option<Duration> {
        self.inner.total_duration()
    }

    fn try_seek(&mut self, pos: Duration) -> Result<(), SeekError> {
        for channel in &mut self.filters {
            for filter in channel {
                filter.z1 = 0.0;
                filter.z2 = 0.0;
            }
        }
        self.inner.try_seek(pos)
    }
}
