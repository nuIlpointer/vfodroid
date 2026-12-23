//! Finds JR-D compatible carriers anywhere in the received band.
//!
//! An averaged FFT nominates carriers of roughly one 6.25 kHz channel. Each
//! nominee gets a short trial decode, and only frequencies whose frame sync
//! actually locks are reported, so analog and foreign signals are ignored.
use jr_conventional_dsp::Complex32;
use receiver_core::{
    data::Format,
    pipeline::{ChannelConfig, Pipeline},
};
use rustfft::{num_complex::Complex, FftPlanner};
use serde::Serialize;
use std::{
    collections::HashMap,
    f64::consts::PI,
    sync::{
        atomic::{AtomicBool, AtomicU64, Ordering},
        mpsc::{self, RecvTimeoutError, SyncSender},
        Arc, Mutex,
    },
    thread::{self, JoinHandle},
    time::Duration,
};

/// Two frequencies closer than this are the same channel.
pub const SAME_CHANNEL_HZ: f64 = 3_000.0;
const MAX_PROBES: usize = if cfg!(target_pointer_width = "64") { 4 } else { 2 };
const PROBE_SECONDS: f64 = 2.5;
const AVERAGED_SEGMENTS: usize = 64;
const MIN_SNR_DB: f64 = 6.0;
const LOCK_FRAMES: u64 = 3;

#[derive(Clone, Debug, Default, Serialize)]
pub struct ScanStatus {
    pub active: bool,
    /// Carriers currently visible that are not being decoded yet.
    pub carriers: usize,
    pub probing_hz: Vec<f64>,
}

#[derive(Default)]
struct Shared {
    known: Vec<f64>,
    confirmed: Vec<f64>,
    status: ScanStatus,
}

struct Block {
    sequence: u64,
    iq: Vec<Complex32>,
}

pub struct BandScanner {
    tx: Mutex<Option<SyncSender<Block>>>,
    sequence: AtomicU64,
    stop: Arc<AtomicBool>,
    shared: Arc<Mutex<Shared>>,
    handle: Mutex<Option<JoinHandle<()>>>,
}

impl BandScanner {
    pub fn start(rate: f64, center: f64, known: Vec<f64>) -> Result<Self, String> {
        let shared = Arc::new(Mutex::new(Shared {
            known,
            ..Shared::default()
        }));
        let stop = Arc::new(AtomicBool::new(false));
        let (tx, rx) = mpsc::sync_channel::<Block>(32);
        let (out, cancel) = (shared.clone(), stop.clone());
        let handle = thread::Builder::new()
            .name("jrd-scan".into())
            .spawn(move || {
                let mut worker = Worker::new(rate, center);
                let mut expected = 0;
                while !cancel.load(Ordering::Relaxed) {
                    match rx.recv_timeout(Duration::from_millis(100)) {
                        Ok(block) => {
                            if block.sequence != expected {
                                worker.discontinuity();
                            }
                            expected = block.sequence + 1;
                            worker.process(&block.iq, &out);
                        }
                        Err(RecvTimeoutError::Timeout) => {}
                        Err(RecvTimeoutError::Disconnected) => break,
                    }
                }
            })
            .map_err(|e| e.to_string())?;
        Ok(Self {
            tx: Mutex::new(Some(tx)),
            sequence: AtomicU64::new(0),
            stop,
            shared,
            handle: Mutex::new(Some(handle)),
        })
    }

    /// Never blocks: a block that does not fit is dropped and the trial
    /// decoders resynchronize.
    pub fn feed(&self, iq: &[Complex32]) {
        let sequence = self.sequence.fetch_add(1, Ordering::Relaxed);
        if let Some(tx) = self.tx.lock().unwrap().as_ref() {
            let _ = tx.try_send(Block {
                sequence,
                iq: iq.to_vec(),
            });
        }
    }

    pub fn note_discontinuity(&self) {
        self.sequence.fetch_add(1, Ordering::Relaxed);
    }

    /// Frequencies already decoded elsewhere and therefore not worth probing.
    pub fn set_known(&self, known: Vec<f64>) {
        self.shared.lock().unwrap().known = known;
    }

    pub fn take_confirmed(&self) -> Vec<f64> {
        std::mem::take(&mut self.shared.lock().unwrap().confirmed)
    }

    pub fn status(&self) -> ScanStatus {
        self.shared.lock().unwrap().status.clone()
    }
}

impl Drop for BandScanner {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        self.tx.lock().unwrap().take();
        if let Some(h) = self.handle.lock().unwrap().take() {
            let _ = h.join();
        }
    }
}

/// Japanese land-mobile channels sit on 6.25 kHz or 10 kHz rasters; both are
/// multiples of 1.25 kHz. Prefer the digital raster when it is close.
fn snap_to_raster(hz: f64) -> f64 {
    let digital = (hz / 6_250.0).round() * 6_250.0;
    if (hz - digital).abs() <= 900.0 {
        digital
    } else {
        (hz / 1_250.0).round() * 1_250.0
    }
}

/// `power` runs from -rate/2 to +rate/2. Returns (offset from center, SNR dB),
/// strongest first.
fn find_carriers(power: &[f64], rate: f64) -> Vec<(f64, f64)> {
    let n = power.len();
    let bin = rate / n as f64;
    let half = (2_400.0 / bin).round().max(1.0) as usize;
    // Skip the roll-off at both band edges.
    let edge = ((rate * 0.04 + 4_200.0) / bin).ceil() as usize;
    if n < 2 * edge + 4 * half {
        return Vec::new();
    }
    let mut sorted = power[edge..n - edge].to_vec();
    sorted.sort_by(f64::total_cmp);
    // A low percentile stays on the noise even when the band is crowded.
    let floor = sorted[sorted.len() / 4].max(1e-20);
    let width = 2 * half + 1;
    let mut prefix = vec![0.0; n + 1];
    for i in 0..n {
        prefix[i + 1] = prefix[i] + power[i];
    }
    let channel = |i: usize| (prefix[i + half + 1] - prefix[i - half]) / width as f64;
    let mut peaks: Vec<(usize, f64)> = (edge..n - edge)
        .map(|i| (i, channel(i)))
        .filter(|(_, p)| 10.0 * (p / floor).log10() >= MIN_SNR_DB)
        .collect();
    peaks.sort_by(|a, b| b.1.total_cmp(&a.1));
    let mut taken: Vec<usize> = Vec::new();
    let mut found = Vec::new();
    let spacing = (5_000.0 / bin) as usize;
    for (i, p) in peaks {
        if taken.iter().any(|&t| t.abs_diff(i) < spacing) {
            continue;
        }
        taken.push(i);
        let span = &power[i - half..=i + half];
        let total: f64 = span.iter().sum();
        // Spurs and the DC spike put nearly everything in a couple of bins.
        let strongest = span.iter().copied().fold(0.0, f64::max);
        if strongest > 0.6 * total {
            continue;
        }
        let (mut weight, mut moment) = (0.0, 0.0);
        for (k, &v) in span.iter().enumerate() {
            let v = (v - floor).max(0.0);
            weight += v;
            moment += v * (k as f64 - half as f64);
        }
        let center = i as f64 + if weight > 0.0 { moment / weight } else { 0.0 };
        found.push((
            (center - n as f64 / 2.0) * bin,
            10.0 * (p / floor).log10(),
        ));
        if found.len() == 64 {
            break;
        }
    }
    found
}

struct Probe {
    frequency_hz: f64,
    pipe: Pipeline,
    samples: u64,
}

struct Rejection {
    until: u64,
    strikes: u32,
}

struct Worker {
    rate: f64,
    center: f64,
    fft: Arc<dyn rustfft::Fft<f32>>,
    window: Vec<f32>,
    segment: Vec<Complex<f32>>,
    scratch: Vec<Complex<f32>>,
    power: Vec<f64>,
    averaged: usize,
    clock: u64,
    probes: Vec<Probe>,
    rejected: HashMap<i64, Rejection>,
}

impl Worker {
    fn new(rate: f64, center: f64) -> Self {
        let n = ((rate / 300.0).max(64.0) as usize).next_power_of_two();
        let fft = FftPlanner::new().plan_fft_forward(n);
        let window = (0..n)
            .map(|i| (0.5 - 0.5 * (2.0 * PI * i as f64 / n as f64).cos()) as f32)
            .collect();
        Self {
            rate,
            center,
            scratch: vec![Complex::default(); fft.get_inplace_scratch_len()],
            fft,
            window,
            segment: Vec::with_capacity(n),
            power: vec![0.0; n],
            averaged: 0,
            clock: 0,
            probes: Vec::new(),
            rejected: HashMap::new(),
        }
    }

    fn discontinuity(&mut self) {
        self.segment.clear();
        self.probes.retain_mut(|p| p.pipe.discontinuity().is_ok());
    }

    fn process(&mut self, iq: &[Complex32], shared: &Mutex<Shared>) {
        self.clock += iq.len() as u64;
        self.run_probes(iq, shared);
        let n = self.window.len();
        for s in iq {
            self.segment.push(Complex::new(s.real, s.imaginary));
            if self.segment.len() < n {
                continue;
            }
            for (v, w) in self.segment.iter_mut().zip(&self.window) {
                *v *= *w;
            }
            self.fft
                .process_with_scratch(&mut self.segment, &mut self.scratch);
            for (i, v) in self.segment.iter().enumerate() {
                self.power[(i + n / 2) % n] += v.norm_sqr() as f64;
            }
            self.segment.clear();
            self.averaged += 1;
            if self.averaged == AVERAGED_SEGMENTS {
                self.nominate(shared);
                self.power.fill(0.0);
                self.averaged = 0;
            }
        }
    }

    fn run_probes(&mut self, iq: &[Complex32], shared: &Mutex<Shared>) {
        let limit = (PROBE_SECONDS * self.rate) as u64;
        let mut i = 0;
        while i < self.probes.len() {
            let p = &mut self.probes[i];
            p.samples += iq.len() as u64;
            let decoded = p.pipe.process(iq).is_ok();
            if decoded && p.pipe.status.synchronized_frames >= LOCK_FRAMES {
                shared.lock().unwrap().confirmed.push(p.frequency_hz);
                self.rejected.remove(&Self::key(p.frequency_hz));
                // Stay quiet until the owner lists the channel as known.
                self.reject(i, 5.0);
            } else if !decoded || p.samples >= limit {
                let strikes = self
                    .rejected
                    .get(&Self::key(self.probes[i].frequency_hz))
                    .map_or(0, |r| r.strikes);
                // A call may start on a frequency that failed a moment ago,
                // so the first retries come quickly.
                self.reject(i, (5.0 * f64::from(1 << strikes.min(4))).min(60.0));
            } else {
                i += 1;
            }
        }
    }

    fn key(frequency_hz: f64) -> i64 {
        (frequency_hz / 1_250.0).round() as i64
    }

    fn reject(&mut self, index: usize, seconds: f64) {
        let probe = self.probes.swap_remove(index);
        let entry = self
            .rejected
            .entry(Self::key(probe.frequency_hz))
            .or_insert(Rejection {
                until: 0,
                strikes: 0,
            });
        entry.until = self.clock + (seconds * self.rate) as u64;
        entry.strikes += 1;
    }

    fn nominate(&mut self, shared: &Mutex<Shared>) {
        let known = shared.lock().unwrap().known.clone();
        let near = |a: f64, b: f64| (a - b).abs() < SAME_CHANNEL_HZ;
        self.probes
            .retain(|p| !known.iter().any(|&k| near(k, p.frequency_hz)));
        let stale = (120.0 * self.rate) as u64;
        let clock = self.clock;
        self.rejected.retain(|_, r| r.until + stale > clock);

        let mut carriers = 0;
        for (offset, _) in find_carriers(&self.power, self.rate) {
            let frequency_hz = snap_to_raster(self.center + offset);
            if known.iter().any(|&k| near(k, frequency_hz)) {
                continue;
            }
            carriers += 1;
            if self.probes.len() >= MAX_PROBES
                || self.probes.iter().any(|p| near(p.frequency_hz, frequency_hz))
                || self
                    .rejected
                    .get(&Self::key(frequency_hz))
                    .is_some_and(|r| r.until > clock)
            {
                continue;
            }
            let config = ChannelConfig {
                id: "probe".into(),
                label: String::new(),
                frequency_hz,
                format: Format::Slotted,
            };
            if let Ok(pipe) = Pipeline::new_with_alternate(config, self.rate, self.center, false) {
                self.probes.push(Probe {
                    frequency_hz,
                    pipe,
                    samples: 0,
                });
            }
        }
        shared.lock().unwrap().status = ScanStatus {
            active: true,
            carriers,
            probing_hz: self.probes.iter().map(|p| p.frequency_hz).collect(),
        };
    }
}

#[cfg(test)]
pub(crate) mod test_signal {
    use super::*;

    /// Valid voice envelopes, back to back.
    pub fn voice_bits(frames: usize) -> Vec<u8> {
        let mut bits = Vec::with_capacity(frames * 384);
        for f in 0..frames {
            let mut payload: [u8; 20] =
                std::array::from_fn(|i| (i as u8).wrapping_mul(41) ^ (f as u8).wrapping_mul(29));
            payload[19] &= 0x3f;
            for byte in receiver_core::synthesis::voice(&payload, false) {
                bits.extend((0..8).rev().map(|b| byte >> b & 1));
            }
        }
        bits
    }

    /// Adds a pi/4-DQPSK carrier (4800 baud, raised cosine, 0.35 roll-off).
    pub fn add_pi4dqpsk(out: &mut [Complex32], bits: &[u8], rate: f64, offset: f64, amp: f64) {
        let mut phase = 0.0f64;
        let symbols: Vec<(f64, f64)> = bits
            .chunks_exact(2)
            .map(|b| {
                phase += match (b[0], b[1]) {
                    (0, 0) => PI / 4.0,
                    (0, 1) => 3.0 * PI / 4.0,
                    (1, 1) => -3.0 * PI / 4.0,
                    _ => -PI / 4.0,
                };
                (phase.cos(), phase.sin())
            })
            .collect();
        let pulse = |t: f64| {
            if t.abs() < 1e-9 {
                return 1.0;
            }
            let d = 1.0 - (0.7 * t).powi(2);
            let sinc = (PI * t).sin() / (PI * t);
            if d.abs() < 1e-6 {
                sinc * PI / 4.0
            } else {
                sinc * (0.35 * PI * t).cos() / d
            }
        };
        for (n, s) in out.iter_mut().enumerate() {
            let t = n as f64 * 4_800.0 / rate;
            let k = t as i64;
            let (mut re, mut im) = (0.0, 0.0);
            for j in k - 5..=k + 6 {
                if let Some(&(a, b)) = usize::try_from(j).ok().and_then(|j| symbols.get(j)) {
                    let p = pulse(t - j as f64);
                    re += a * p;
                    im += b * p;
                }
            }
            let (sn, cs) = (2.0 * PI * offset * n as f64 / rate).sin_cos();
            s.real += (amp * (re * cs - im * sn)) as f32;
            s.imaginary += (amp * (re * sn + im * cs)) as f32;
        }
    }

    pub fn add_fm(out: &mut [Complex32], rate: f64, offset: f64, amp: f64) {
        for (n, s) in out.iter_mut().enumerate() {
            let t = n as f64 / rate;
            let ph = 2.0 * PI * offset * t + 3.0 * (2.0 * PI * 700.0 * t).sin();
            s.real += (amp * ph.cos()) as f32;
            s.imaginary += (amp * ph.sin()) as f32;
        }
    }

    pub fn noise(samples: usize, amp: f32) -> Vec<Complex32> {
        let mut x = 0x9e37_79b9_7f4a_7c15u64;
        let mut next = || {
            x ^= x >> 12;
            x ^= x << 25;
            x ^= x >> 27;
            ((x.wrapping_mul(0x2545_f491_4f6c_dd1d) >> 40) as f32 / 8_388_608.0 - 1.0) * amp
        };
        (0..samples)
            .map(|_| Complex32 {
                real: next(),
                imaginary: next(),
            })
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::{test_signal::*, *};

    fn scan(iq: &[Complex32], rate: f64, center: f64, known: Vec<f64>) -> Vec<f64> {
        let shared = Mutex::new(Shared {
            known,
            ..Shared::default()
        });
        let mut worker = Worker::new(rate, center);
        for block in iq.chunks(8192) {
            worker.process(block, &shared);
        }
        let mut found = shared.into_inner().unwrap().confirmed;
        found.sort_by(f64::total_cmp);
        found
    }

    #[test]
    fn raster_prefers_digital_channels_and_keeps_10_khz_channels() {
        assert_eq!(snap_to_raster(150_125_310.0), 150_125_000.0);
        assert_eq!(snap_to_raster(352_656_100.0), 352_656_250.0);
        assert_eq!(snap_to_raster(153_290_200.0), 153_290_000.0);
    }

    #[test]
    fn finds_digital_carriers_and_ignores_fm_spur_and_known_channels() {
        let (rate, center) = (240_000.0, 150_100_000.0);
        let mut iq = noise((rate * 3.0) as usize, 0.002);
        let bits = voice_bits(75);
        add_pi4dqpsk(&mut iq, &bits, rate, 25_000.0, 0.05); // 150.125
        add_pi4dqpsk(&mut iq, &bits, rate, -43_750.0 + 250.0, 0.02); // 150.05625, off tune
        add_pi4dqpsk(&mut iq, &bits, rate, 62_500.0, 0.05); // already decoded
        add_fm(&mut iq, rate, -80_000.0, 0.2);
        for (n, s) in iq.iter_mut().enumerate() {
            s.real += 0.1 + 0.1 * (2.0 * PI * 50_000.0 * n as f64 / rate).cos() as f32;
        }
        assert_eq!(
            scan(&iq, rate, center, vec![150_162_500.0]),
            [150_056_250.0, 150_125_000.0]
        );
    }

    #[test]
    fn finds_carrier_in_a_2_mhz_capture() {
        let (rate, center) = (2_048_000.0, 150_000_000.0);
        let mut iq = noise((rate * 2.0) as usize, 0.01);
        add_pi4dqpsk(&mut iq, &voice_bits(50), rate, 606_250.0, 0.03);
        assert_eq!(scan(&iq, rate, center, Vec::new()), [150_606_250.0]);
    }
}
