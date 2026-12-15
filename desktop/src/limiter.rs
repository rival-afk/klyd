use rodio::source::SeekError;
use rodio::{ChannelCount, SampleRate, Source};
use std::time::Duration;

/// Same ceiling and dynamics as Music Speed Changer's ExportLimiter.
const CEILING: f32 = 0.988553;
const LOOKAHEAD_SECONDS: f32 = 0.005;
const RELEASE_SECONDS: f32 = 0.200;
const ATTACK_SECONDS: f32 = 0.001;

/// Look-ahead brick-wall limiter placed after the equalizer, mirroring the
/// Android chain (stretcher -> EQ -> limiter). The first `lookahead` output
/// frames are silence; the remaining tail is emitted when the inner source
/// ends.
pub struct LimiterSource<S> {
    inner: S,
    channels: usize,
    lookahead: usize,
    ring_size: usize,
    delay: Vec<f32>,
    deque_index: Vec<u64>,
    deque_peak: Vec<f32>,
    head: usize,
    count: usize,
    write_index: u64,
    gain: f32,
    release_coeff: f32,
    attack_coeff: f32,
    out_frame: Vec<f32>,
    out_channel: usize,
    have_frame: bool,
    input_ended: bool,
    tail_next: u64,
    tail_end: u64,
}

impl<S: Source<Item = f32>> LimiterSource<S> {
    pub fn new(inner: S) -> Self {
        let channels = (inner.channels().get() as usize).max(1);
        let sample_rate = inner.sample_rate().get();
        let lookahead = (LOOKAHEAD_SECONDS * sample_rate as f32).ceil() as usize;
        let lookahead = lookahead.max(1);
        let ring_size = lookahead + 2;
        let release_coeff = 1.0 - (-1.0f32 / (RELEASE_SECONDS * sample_rate as f32)).exp();
        let attack_coeff = 1.0 - (-1.0f32 / (ATTACK_SECONDS * sample_rate as f32)).exp();
        Self {
            inner,
            channels,
            lookahead,
            ring_size,
            delay: vec![0.0; ring_size * channels],
            deque_index: vec![0; ring_size],
            deque_peak: vec![0.0; ring_size],
            head: 0,
            count: 0,
            write_index: 0,
            gain: 1.0,
            release_coeff,
            attack_coeff,
            out_frame: vec![0.0; channels],
            out_channel: 0,
            have_frame: false,
            input_ended: false,
            tail_next: 0,
            tail_end: 0,
        }
    }

    fn push_peak(&mut self, index: u64, peak: f32) {
        while self.count > 0 {
            let back = (self.head + self.count - 1) % self.ring_size;
            if self.deque_peak[back] > peak {
                break;
            }
            self.count -= 1;
        }
        let slot = (self.head + self.count) % self.ring_size;
        self.deque_index[slot] = index;
        self.deque_peak[slot] = peak;
        self.count += 1;
    }

    fn drop_old_peaks(&mut self, min_index: u64) {
        while self.count > 0 && self.deque_index[self.head] < min_index {
            self.head = (self.head + 1) % self.ring_size;
            self.count -= 1;
        }
    }

    fn update_gain(&mut self, target: f32) {
        let coeff = if target < self.gain {
            self.attack_coeff
        } else {
            self.release_coeff
        };
        self.gain += coeff * (target - self.gain);
        self.gain = self.gain.clamp(0.0, 1.0);
    }

    fn begin_tail(&mut self) -> bool {
        self.input_ended = true;
        if self.write_index == 0 {
            self.tail_next = 0;
            self.tail_end = 0;
            return false;
        }
        self.tail_next = self.write_index.saturating_sub(self.lookahead as u64);
        self.tail_end = self.write_index.max(self.lookahead as u64);
        self.next_frame()
    }

    fn next_frame(&mut self) -> bool {
        if self.input_ended {
            if self.tail_next >= self.tail_end {
                return false;
            }
            let index = self.tail_next;
            self.tail_next += 1;
            let base = ((index % self.ring_size as u64) as usize) * self.channels;
            let mut peak = 0.0f32;
            for c in 0..self.channels {
                let a = self.delay[base + c].abs();
                if a > peak {
                    peak = a;
                }
            }
            let target = if peak > CEILING { CEILING / peak } else { 1.0 };
            self.update_gain(target);
            for c in 0..self.channels {
                self.out_frame[c] = (self.delay[base + c] * self.gain).clamp(-CEILING, CEILING);
            }
            self.have_frame = true;
            self.out_channel = 0;
            return true;
        }

        let first = match self.inner.next() {
            Some(value) => value,
            None => return self.begin_tail(),
        };
        let base = ((self.write_index % self.ring_size as u64) as usize) * self.channels;
        self.delay[base] = first;
        let mut peak = first.abs();
        for c in 1..self.channels {
            let sample = self.inner.next().unwrap_or(0.0);
            self.delay[base + c] = sample;
            let a = sample.abs();
            if a > peak {
                peak = a;
            }
        }

        self.push_peak(self.write_index, peak);
        self.drop_old_peaks(self.write_index.saturating_sub(self.lookahead as u64));
        let window_peak = if self.count > 0 {
            self.deque_peak[self.head]
        } else {
            0.0
        };
        let target = if window_peak > CEILING {
            CEILING / window_peak
        } else {
            1.0
        };
        self.update_gain(target);

        let out_index = self.write_index as i64 - self.lookahead as i64;
        if out_index < 0 {
            self.out_frame.fill(0.0);
        } else {
            let read_base = ((out_index as u64 % self.ring_size as u64) as usize) * self.channels;
            for c in 0..self.channels {
                self.out_frame[c] =
                    (self.delay[read_base + c] * self.gain).clamp(-CEILING, CEILING);
            }
        }
        self.write_index += 1;
        self.have_frame = true;
        self.out_channel = 0;
        true
    }
}

impl<S: Source<Item = f32>> Iterator for LimiterSource<S> {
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

impl<S: Source<Item = f32>> Source for LimiterSource<S> {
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
        self.delay.fill(0.0);
        self.deque_index.fill(0);
        self.deque_peak.fill(0.0);
        self.head = 0;
        self.count = 0;
        self.write_index = 0;
        self.gain = 1.0;
        self.out_frame.fill(0.0);
        self.out_channel = 0;
        self.have_frame = false;
        self.input_ended = false;
        self.tail_next = 0;
        self.tail_end = 0;
        Ok(())
    }
}
