use crate::config::LoudnessSettings;
use rodio::source::SeekError;
use rodio::{ChannelCount, SampleRate, Source};
use std::sync::{Arc, Mutex};
use std::time::Duration;

const TARGET_LUFS: f64 = -10.0;
const MAX_BOOST_DB: f64 = 9.0;
const MAX_CUT_DB: f64 = 6.0;
const MAX_FRAGMENT_DB: f64 = 6.0;
const FRAGMENT_STRENGTH: f64 = 0.35;
const SILENCE_LUFS: f64 = -50.0;
const PEAK_CEILING: f32 = 0.985;
const MIN_GAIN: f32 = 0.25118864;
const MAX_GAIN: f32 = 2.8183829;
const ATTACK_SECONDS: f32 = 0.030;
const RELEASE_SECONDS: f32 = 0.800;
const SHORT_BLOCKS: usize = 30;
const GATE_SUB_BLOCKS: usize = 4;
const MAX_GATE_BLOCKS: usize = 36_000;
const ABSOLUTE_GATE_LUFS: f64 = -70.0;

/// Adaptive loudness normalizer matching the Android implementation.
///
/// The target is deliberately -10 LUFS (louder than Spotify's -14), the
/// maximum attenuation is 6 dB, and upward gain is capped by the available
/// peak headroom so 16-bit playback does not clip. Short-term (fragment)
/// corrections are applied with 35% strength to preserve verse/chorus contrast.
pub struct LoudnessSource<S> {
    inner: S,
    params: Arc<Mutex<LoudnessSettings>>,
    cached: LoudnessSettings,
    channels: usize,
    analysis_channels: usize,
    sample_rate: f32,
    filters: Vec<[Biquad; 2]>,
    sub_frames: usize,
    sub_sums: Vec<[f64; SHORT_BLOCKS]>,
    current_sums: Vec<f64>,
    block_energies: Vec<f64>,
    ring_index: usize,
    valid_sub_blocks: usize,
    frames_in_sub: usize,
    channel_cursor: usize,
    peak: f32,
    gain: f32,
    target_gain: f32,
    attack_coeff: f32,
    release_coeff: f32,
    frame: Vec<f32>,
    out_frame: Vec<f32>,
    out_channel: usize,
    have_frame: bool,
    frame_count: usize,
}

impl<S: Source<Item = f32>> LoudnessSource<S> {
    pub fn new(inner: S, params: Arc<Mutex<LoudnessSettings>>) -> Self {
        let channels = (inner.channels().get() as usize).max(1);
        let sample_rate = inner.sample_rate().get() as f32;
        let analysis_channels = channels.min(2);
        let cached = params
            .lock()
            .map(|p| p.clone())
            .unwrap_or_default();
        let magnitude = (sample_rate * 0.1).round() as usize;
        let sub_frames = magnitude.max(1);
        let filters = (0..analysis_channels)
            .map(|_| {
                [
                    Biquad::high_shelf(sample_rate as f64),
                    Biquad::high_pass(sample_rate as f64),
                ]
            })
            .collect();
        let attack_coeff = 1.0 - (-1.0 / (ATTACK_SECONDS * sample_rate)).exp();
        let release_coeff = 1.0 - (-1.0 / (RELEASE_SECONDS * sample_rate)).exp();
        Self {
            inner,
            params,
            cached,
            channels,
            analysis_channels,
            sample_rate,
            filters,
            sub_frames,
            sub_sums: vec![[0.0; SHORT_BLOCKS]; analysis_channels],
            current_sums: vec![0.0; analysis_channels],
            block_energies: Vec::with_capacity(1024),
            ring_index: 0,
            valid_sub_blocks: 0,
            frames_in_sub: 0,
            channel_cursor: 0,
            peak: 0.0,
            gain: 1.0,
            target_gain: 1.0,
            attack_coeff,
            release_coeff,
            frame: vec![0.0; channels],
            out_frame: vec![0.0; channels],
            out_channel: 0,
            have_frame: false,
            frame_count: 0,
        }
    }

    fn refresh(&mut self) {
        let settings = match self.params.lock() {
            Ok(params) => params.clone(),
            Err(_) => return,
        };
        if settings.enabled != self.cached.enabled
            || (settings.target_lufs - self.cached.target_lufs).abs() > 0.01
        {
            self.cached = settings;
            self.reset_meter();
        }
    }

    fn reset_meter(&mut self) {
        for bank in &mut self.filters {
            for filter in bank {
                filter.reset();
            }
        }
        for sums in &mut self.sub_sums {
            sums.fill(0.0);
        }
        self.current_sums.fill(0.0);
        self.block_energies.clear();
        self.ring_index = 0;
        self.valid_sub_blocks = 0;
        self.frames_in_sub = 0;
        self.channel_cursor = 0;
        self.peak = 0.0;
        self.gain = 1.0;
        self.target_gain = 1.0;
    }

    fn update_target(&mut self, update: Update) {
        let short_lufs = update.short_term_lufs;
        if short_lufs.is_nan() || short_lufs < SILENCE_LUFS {
            return;
        }
        let target_lufs = self.cached.target_lufs as f64;
        let track_db = if update.integrated_lufs.is_nan() {
            0.0
        } else {
            (target_lufs - update.integrated_lufs).clamp(-MAX_CUT_DB, MAX_BOOST_DB)
        };
        let fragment_db = ((target_lufs - short_lufs) - track_db)
            .clamp(-MAX_FRAGMENT_DB, MAX_FRAGMENT_DB)
            * FRAGMENT_STRENGTH;
        let desired_db = track_db + fragment_db;
        let loudness_gain =
            (10f64.powf(desired_db / 20.0) as f32).clamp(MIN_GAIN, MAX_GAIN);
        let peak_cap = if update.peak > 0.0001 {
            (PEAK_CEILING / update.peak).clamp(MIN_GAIN, MAX_GAIN)
        } else {
            MAX_GAIN
        };
        self.target_gain = loudness_gain.min(peak_cap);
    }

    fn finish_sub_block(&mut self) -> Update {
        for c in 0..self.analysis_channels {
            self.sub_sums[c][self.ring_index] = self.current_sums[c];
            self.current_sums[c] = 0.0;
        }
        self.ring_index = (self.ring_index + 1) % SHORT_BLOCKS;
        self.valid_sub_blocks = (self.valid_sub_blocks + 1).min(SHORT_BLOCKS);

        if self.valid_sub_blocks >= GATE_SUB_BLOCKS {
            let block_energy = self.energy(GATE_SUB_BLOCKS);
            if block_energy > 0.0 {
                self.block_energies.push(block_energy);
                if self.block_energies.len() > MAX_GATE_BLOCKS {
                    self.block_energies.remove(0);
                }
            }
        }
        let short_energy = self.energy(SHORT_BLOCKS);
        Update {
            integrated_lufs: self.integrated_lufs(),
            short_term_lufs: to_lufs(short_energy),
            peak: self.peak,
        }
    }

    fn push(&mut self, channel: usize, value: f32) -> Option<Update> {
        if channel < self.analysis_channels {
            let mut filtered = value;
            for filter in &mut self.filters[channel] {
                filtered = filter.process(filtered);
            }
            self.current_sums[channel] += (filtered as f64) * (filtered as f64);
        }
        let magnitude = value.abs();
        if magnitude > self.peak {
            self.peak = magnitude;
        }
        self.channel_cursor += 1;
        if self.channel_cursor < self.channels {
            return None;
        }
        self.channel_cursor = 0;
        self.frames_in_sub += 1;
        if self.frames_in_sub < self.sub_frames {
            return None;
        }
        self.frames_in_sub = 0;
        let update = self.finish_sub_block();
        self.peak = 0.0;
        Some(update)
    }

    fn energy(&self, count: usize) -> f64 {
        let n = count.min(self.valid_sub_blocks);
        if n == 0 {
            return 0.0;
        }
        let mut total = 0.0;
        for c in 0..self.analysis_channels {
            let mut index = self.ring_index as isize - 1;
            for _ in 0..n {
                if index < 0 {
                    index += SHORT_BLOCKS as isize;
                }
                total += self.sub_sums[c][index as usize];
                index -= 1;
            }
        }
        total / (n as f64 * 0.1 * self.sample_rate as f64)
    }

    fn integrated_lufs(&self) -> f64 {
        if self.block_energies.is_empty() {
            return f64::NAN;
        }
        let mut ungated_sum = 0.0;
        let mut ungated_count = 0;
        for energy in &self.block_energies {
            let lufs = to_lufs(*energy);
            if lufs > ABSOLUTE_GATE_LUFS {
                ungated_sum += *energy;
                ungated_count += 1;
            }
        }
        if ungated_count == 0 {
            return f64::NAN;
        }
        let relative_gate = to_lufs(ungated_sum / ungated_count as f64) - 10.0;
        let mut gated_sum = 0.0;
        let mut gated_count = 0;
        for energy in &self.block_energies {
            let lufs = to_lufs(*energy);
            if lufs > ABSOLUTE_GATE_LUFS && lufs > relative_gate {
                gated_sum += *energy;
                gated_count += 1;
            }
        }
        if gated_count > 0 {
            to_lufs(gated_sum / gated_count as f64)
        } else {
            f64::NAN
        }
    }

    fn next_frame(&mut self) -> bool {
        for c in 0..self.channels {
            match self.inner.next() {
                Some(value) => self.frame[c] = value,
                None => return false,
            }
        }
        self.frame_count = self.frame_count.wrapping_add(1);
        if self.frame_count % 1024 == 0 {
            self.refresh();
        }

        if !self.cached.enabled {
            self.out_frame.copy_from_slice(&self.frame);
            self.have_frame = true;
            self.out_channel = 0;
            return true;
        }

        for c in 0..self.channels {
            if let Some(update) = self.push(c, self.frame[c]) {
                self.update_target(update);
            }
        }

        let frame_peak = self
            .frame
            .iter()
            .fold(0.0f32, |peak, sample| peak.max(sample.abs()));
        let coeff = if self.target_gain < self.gain {
            self.attack_coeff
        } else {
            self.release_coeff
        };
        self.gain += coeff * (self.target_gain - self.gain);
        let mut applied = self.gain;
        if frame_peak > PEAK_CEILING {
            applied = applied.min(PEAK_CEILING / frame_peak);
        }
        for c in 0..self.channels {
            self.out_frame[c] = (self.frame[c] * applied).clamp(-PEAK_CEILING, PEAK_CEILING);
        }
        self.have_frame = true;
        self.out_channel = 0;
        true
    }
}

impl<S: Source<Item = f32>> Iterator for LoudnessSource<S> {
    type Item = f32;

    fn next(&mut self) -> Option<f32> {
        if !self.have_frame && !self.next_frame() {
            return None;
        }
        let sample = self.out_frame[self.out_channel];
        self.out_channel += 1;
        if self.out_channel == self.channels {
            self.out_channel = 0;
            self.have_frame = false;
        }
        Some(sample)
    }
}

impl<S: Source<Item = f32>> Source for LoudnessSource<S> {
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
        self.inner.total_duration()
    }

    fn try_seek(&mut self, pos: Duration) -> Result<(), SeekError> {
        self.inner.try_seek(pos)?;
        self.reset_meter();
        self.out_frame.fill(0.0);
        self.out_channel = 0;
        self.have_frame = false;
        Ok(())
    }
}

#[derive(Clone, Copy, Debug)]
struct Update {
    integrated_lufs: f64,
    short_term_lufs: f64,
    peak: f32,
}

#[derive(Clone, Copy, Debug)]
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
    fn process(&mut self, x: f32) -> f32 {
        let y = self.b0 * x + self.z1;
        self.z1 = self.b1 * x - self.a1 * y + self.z2;
        self.z2 = self.b2 * x - self.a2 * y;
        y
    }

    fn reset(&mut self) {
        self.z1 = 0.0;
        self.z2 = 0.0;
    }

    fn high_shelf(sample_rate: f64) -> Self {
        let f0 = 1681.974450955533;
        let gain_db = 3.999843853973347;
        let q = 0.7071752369554196;
        let k = (std::f64::consts::PI * f0 / sample_rate).tan();
        let vh = 10f64.powf(gain_db / 20.0);
        let vb = vh.powf(0.4996667741545416);
        let a0 = 1.0 + k / q + k * k;
        Self {
            b0: ((vh + vb * k / q + k * k) / a0) as f32,
            b1: (2.0 * (k * k - vh) / a0) as f32,
            b2: ((vh - vb * k / q + k * k) / a0) as f32,
            a1: (2.0 * (k * k - 1.0) / a0) as f32,
            a2: ((1.0 - k / q + k * k) / a0) as f32,
            z1: 0.0,
            z2: 0.0,
        }
    }

    fn high_pass(sample_rate: f64) -> Self {
        let f0 = 38.13547087602444;
        let q = 0.5003270373238773;
        let k = (std::f64::consts::PI * f0 / sample_rate).tan();
        let a0 = 1.0 + k / q + k * k;
        Self {
            b0: 1.0,
            b1: -2.0,
            b2: 1.0,
            a1: (2.0 * (k * k - 1.0) / a0) as f32,
            a2: ((1.0 - k / q + k * k) / a0) as f32,
            z1: 0.0,
            z2: 0.0,
        }
    }
}

fn to_lufs(energy: f64) -> f64 {
    if energy > 0.0 {
        -0.691 + 10.0 * energy.log10()
    } else {
        f64::NEG_INFINITY
    }
}
