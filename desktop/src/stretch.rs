use rodio::source::SeekError;
use rodio::{ChannelCount, SampleRate, Source};
use std::ffi::c_void;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

/// Tempo range matching the equalizer page on Android (10%..190%).
pub const MIN_SPEED: f32 = 0.10;
pub const MAX_SPEED: f32 = 1.90;
/// Pitch shift range matching the equalizer page on Android.
pub const MIN_PITCH: f32 = -12.0;
pub const MAX_PITCH: f32 = 12.0;

const INPUT_FRAMES: usize = 1024;

#[derive(Clone, Copy, Debug)]
pub struct Rate {
    pub speed: f32,
    pub pitch_semitones: f32,
}

impl Default for Rate {
    fn default() -> Self {
        Self {
            speed: 1.0,
            pitch_semitones: 0.0,
        }
    }
}

impl Rate {
    pub fn clamped(self) -> Self {
        Self {
            speed: self.speed.clamp(MIN_SPEED, MAX_SPEED),
            pitch_semitones: self.pitch_semitones.clamp(MIN_PITCH, MAX_PITCH),
        }
    }

    pub fn pitch_factor(self) -> f32 {
        2.0f32.powf(self.clamped().pitch_semitones / 12.0)
    }
}

unsafe extern "C" {
    fn klyd_stretch_create(sample_rate: i32, channels: i32) -> *mut c_void;
    fn klyd_stretch_destroy(handle: *mut c_void);
    fn klyd_stretch_reset(handle: *mut c_void);
    fn klyd_stretch_set_params(handle: *mut c_void, speed: f32, pitch: f32);
    fn klyd_stretch_input_latency(handle: *mut c_void) -> i32;
    fn klyd_stretch_output_latency(handle: *mut c_void) -> i32;
    fn klyd_stretch_process(
        handle: *mut c_void,
        input: *const f32,
        input_frames: i32,
        output: *mut f32,
        output_frames: i32,
    );
    fn klyd_stretch_flush(handle: *mut c_void, output: *mut f32, capacity_frames: i32) -> i32;
}

/// Pull-based rodio source running the same Signalsmith Stretch engine as the
/// Android playback path. Tempo and pitch are independent: `speed` only changes
/// the input-to-output frame ratio, `pitch_semitones` transposes the spectrum.
pub struct StretchSource<S> {
    inner: S,
    engine: *mut c_void,
    channels: usize,
    sample_rate: u32,
    rate: Arc<Mutex<Rate>>,
    position_ms: Arc<AtomicU64>,
    /// Media position advanced by the output frames emitted so far.
    position_value: f64,
    /// Media position where this source was created or seeked to.
    base_ms: f64,
    input_latency: f64,
    output_latency: f64,
    input: Vec<f32>,
    output: Vec<f32>,
    pending: Vec<f32>,
    pending_pos: usize,
    pending_speed: f64,
    fraction: f64,
    eof: bool,
    flushed: bool,
    applied_speed: f32,
    applied_pitch: f32,
}

// The engine is only touched from the thread that owns the source.
unsafe impl<S: Send> Send for StretchSource<S> {}

impl<S> Drop for StretchSource<S> {
    fn drop(&mut self) {
        if !self.engine.is_null() {
            unsafe { klyd_stretch_destroy(self.engine) };
        }
    }
}

impl<S: Source<Item = f32>> StretchSource<S> {
    pub fn new(inner: S, rate: Arc<Mutex<Rate>>, position_ms: Arc<AtomicU64>) -> Self {
        let channels = inner.channels().get() as usize;
        let sample_rate = inner.sample_rate().get();
        let engine = unsafe { klyd_stretch_create(sample_rate as i32, channels as i32) };
        let initial = rate.lock().map(|r| r.clamped()).unwrap_or_default();
        let pitch = initial.pitch_factor();
        if !engine.is_null() {
            unsafe { klyd_stretch_set_params(engine, initial.speed, pitch) };
        }
        let (input_latency, output_latency) = if engine.is_null() {
            (0.0, 0.0)
        } else {
            unsafe {
                (
                    klyd_stretch_input_latency(engine).max(0) as f64,
                    klyd_stretch_output_latency(engine).max(0) as f64,
                )
            }
        };
        let base_ms = position_ms.load(Ordering::Relaxed) as f64;
        Self {
            inner,
            engine,
            channels,
            sample_rate,
            rate,
            position_ms,
            position_value: base_ms,
            base_ms,
            input_latency,
            output_latency,
            input: Vec::new(),
            output: Vec::new(),
            pending: Vec::new(),
            pending_pos: 0,
            pending_speed: 1.0,
            fraction: 0.0,
            eof: false,
            flushed: false,
            applied_speed: initial.speed,
            applied_pitch: pitch,
        }
    }

    fn current_rate(&self) -> Rate {
        self.rate.lock().map(|r| r.clamped()).unwrap_or_default()
    }

    fn apply_rate(&mut self, rate: Rate) {
        let pitch = rate.pitch_factor();
        if (rate.speed - self.applied_speed).abs() > 1e-4
            || (pitch - self.applied_pitch).abs() > 1e-4
        {
            if !self.engine.is_null() {
                unsafe { klyd_stretch_set_params(self.engine, rate.speed, pitch) };
            }
            self.applied_speed = rate.speed;
            self.applied_pitch = pitch;
        }
    }

    fn flush_engine(&mut self, rate: Rate) -> bool {
        self.apply_rate(rate);
        if self.engine.is_null() {
            self.flushed = true;
            return false;
        }
        let input_latency = unsafe { klyd_stretch_input_latency(self.engine) }.max(0) as f64;
        let output_latency = unsafe { klyd_stretch_output_latency(self.engine) }.max(0) as i32;
        let capacity = ((input_latency / rate.speed as f64).ceil() as i32)
            .saturating_add(output_latency)
            .saturating_add(4)
            .max(1) as usize;
        self.output.resize(capacity * self.channels, 0.0);
        let written =
            unsafe { klyd_stretch_flush(self.engine, self.output.as_mut_ptr(), capacity as i32) };
        self.flushed = true;
        if written <= 0 {
            return false;
        }
        self.pending.clear();
        self.pending
            .extend_from_slice(&self.output[..written as usize * self.channels]);
        self.pending_pos = 0;
        self.pending_speed = rate.speed as f64;
        !self.pending.is_empty()
    }

    fn refill(&mut self) -> bool {
        if self.eof {
            if self.flushed {
                return false;
            }
            let rate = self.current_rate();
            return self.flush_engine(rate);
        }

        let rate = self.current_rate();
        self.apply_rate(rate);

        let channels = self.channels;
        let needed = INPUT_FRAMES * channels;
        self.input.resize(needed, 0.0);
        let mut got_samples = 0usize;
        while got_samples < needed {
            match self.inner.next() {
                Some(sample) => {
                    self.input[got_samples] = sample;
                    got_samples += 1;
                }
                None => break,
            }
        }
        if got_samples == 0 {
            self.eof = true;
            return self.flush_engine(rate);
        }
        let got_frames = got_samples / channels;
        if got_samples < needed || got_samples % channels != 0 {
            self.eof = true;
        }
        if got_frames == 0 {
            self.eof = true;
            return self.flush_engine(rate);
        }

        let exact = got_frames as f64 / rate.speed as f64 + self.fraction;
        let mut out_frames = exact as usize;
        if out_frames < 1 {
            out_frames = 1;
        }
        self.fraction = exact - out_frames as f64;

        self.output.resize(out_frames * channels, 0.0);
        if !self.engine.is_null() {
            unsafe {
                klyd_stretch_process(
                    self.engine,
                    self.input.as_ptr(),
                    got_frames as i32,
                    self.output.as_mut_ptr(),
                    out_frames as i32,
                );
            }
        }
        self.pending.clear();
        self.pending
            .extend_from_slice(&self.output[..out_frames * channels]);
        self.pending_pos = 0;
        self.pending_speed = rate.speed as f64;
        !self.pending.is_empty()
    }
}

impl<S: Source<Item = f32>> Iterator for StretchSource<S> {
    type Item = f32;

    fn next(&mut self) -> Option<f32> {
        if self.pending_pos >= self.pending.len() && !self.refill() {
            return None;
        }
        let sample = *self.pending.get(self.pending_pos)?;
        self.pending_pos += 1;
        if self.pending_pos % self.channels == 0 {
            self.position_value += self.pending_speed * 1000.0 / self.sample_rate as f64;
            // Signalsmith buffers inputLatency input frames plus outputLatency
            // output frames (measured); output frame o is heard as media time
            // proportional to (o - outputLatency) * speed - inputLatency.
            let delay_ms = (self.input_latency + self.output_latency * self.pending_speed)
                * 1000.0
                / self.sample_rate as f64;
            let reported = (self.position_value - delay_ms).max(self.base_ms);
            self.position_ms.store(reported as u64, Ordering::Relaxed);
        }
        Some(sample)
    }
}

impl<S: Source<Item = f32>> Source for StretchSource<S> {
    fn current_span_len(&self) -> Option<usize> {
        None
    }

    fn channels(&self) -> ChannelCount {
        self.inner.channels()
    }

    fn sample_rate(&self) -> SampleRate {
        self.inner.sample_rate()
    }

    fn total_duration(&self) -> Option<Duration> {
        None
    }

    fn try_seek(&mut self, pos: Duration) -> Result<(), SeekError> {
        self.inner.try_seek(pos)?;
        if !self.engine.is_null() {
            unsafe { klyd_stretch_reset(self.engine) };
        }
        self.pending.clear();
        self.pending_pos = 0;
        self.fraction = 0.0;
        self.eof = false;
        self.flushed = false;
        self.applied_speed = -1.0;
        self.applied_pitch = -1.0;
        self.base_ms = pos.as_secs_f64() * 1000.0;
        self.position_value = self.base_ms;
        self.position_ms
            .store(self.base_ms as u64, Ordering::Relaxed);
        Ok(())
    }
}
