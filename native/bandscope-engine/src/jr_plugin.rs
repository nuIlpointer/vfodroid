use crate::band_scan::{BandScanner, ScanStatus, SAME_CHANNEL_HZ};
use jr_conventional_dsp::Complex32;
use receiver_core::{
    data::{Format, OperationReception, Stats},
    pipeline::{Audio, ChannelConfig, Pipeline, Received, Status},
    presets::{self, ReceivePreset},
    recording::{AutoTrigger, OutputOptions, Recorder, RecordingStatus},
};
use serde::{Deserialize, Serialize};
use std::{
    collections::{HashMap, HashSet, VecDeque},
    f64::consts::PI,
    path::PathBuf,
    sync::{
        atomic::{AtomicBool, AtomicUsize, Ordering},
        mpsc::{self, SyncSender, TrySendError},
        Arc, Mutex,
    },
    thread::{self, JoinHandle},
    time::{Duration, Instant},
};

pub const CUSTOM_PRESET_ID: &str = "custom";
const MAX_CUSTOM_CHANNELS: usize = 64;
/// Channels found by the band scanner that are kept at the same time.
const MAX_AUTO_CHANNELS: usize = 24;
/// A channel counts as received this long after its last frame lock.
const ACQUIRED_HOLD: Duration = Duration::from_secs(3);
/// How long another group must be clearly better before the focus moves.
const FOCUS_CHALLENGE: Duration = Duration::from_secs(5);

#[derive(Clone, Debug, Deserialize)]
struct CustomChannelInput {
    id: String,
    label: String,
    frequency_hz: f64,
    #[serde(default)]
    format: String,
}

fn parse_format(s: &str) -> Format {
    if s.trim().eq_ignore_ascii_case("common") {
        Format::Common
    } else {
        Format::Slotted
    }
}

fn channel_configs_equal(a: &[ChannelConfig], b: &[ChannelConfig]) -> bool {
    a.len() == b.len()
        && a.iter().zip(b.iter()).all(|(x, y)| {
            x.id == y.id
                && x.label == y.label
                && x.frequency_hz.to_bits() == y.frequency_hz.to_bits()
                && matches!(
                    (x.format, y.format),
                    (Format::Common, Format::Common) | (Format::Slotted, Format::Slotted)
                )
        })
}

/// "D5 音声第1波" -> "D5": the two voice waves and the data wave of one system.
fn channel_group(label: &str) -> Option<&str> {
    let head = label.split_whitespace().next()?;
    let digits = head.strip_prefix('D')?;
    (!digits.is_empty() && digits.bytes().all(|b| b.is_ascii_digit())).then_some(head)
}

fn is_auto_channel(id: &str) -> bool {
    id.starts_with("auto-")
}

#[derive(Clone, Debug)]
struct AutoRecord {
    dir: PathBuf,
    options: OutputOptions,
    hang: Duration,
}

/// Which channels are really being received, and which D system leads.
#[derive(Default)]
struct Acquisition {
    seen: HashMap<String, Instant>,
    focus: Option<String>,
    challenger: Option<(String, Instant)>,
    fed: (u64, u64, Option<Instant>),
}

struct LockedChannel {
    id: String,
    group: Option<String>,
    evm: f64,
}

impl Acquisition {
    fn update(&mut self, locked: &[LockedChannel], focus_busy: bool, now: Instant) {
        for c in locked {
            self.seen.insert(c.id.clone(), now);
        }
        self.seen
            .retain(|_, t| now.duration_since(*t) < ACQUIRED_HOLD);

        let mut groups: HashMap<&str, (f64, u32)> = HashMap::new();
        for c in locked {
            if let Some(g) = &c.group {
                let e = groups.entry(g).or_default();
                e.0 += c.evm;
                e.1 += 1;
            }
        }
        let best = groups
            .iter()
            .map(|(g, (sum, n))| (*g, sum / f64::from(*n)))
            .min_by(|a, b| a.1.total_cmp(&b.1).then(a.0.cmp(b.0)));
        let Some((best, best_evm)) = best else {
            self.challenger = None;
            return;
        };
        let current = self
            .focus
            .as_deref()
            .map(|f| (f, groups.get(f).map(|(sum, n)| sum / f64::from(*n))));
        let better = match current {
            None => {
                self.focus = Some(best.to_string());
                false
            }
            Some((f, _)) if f == best => false,
            // Gone, or clearly worse than the best one.
            Some((_, evm)) => evm.is_none_or(|e| best_evm < 0.7 * e),
        };
        if !better || focus_busy {
            self.challenger = None;
            return;
        }
        match &self.challenger {
            Some((g, since)) if g == best => {
                if now.duration_since(*since) >= FOCUS_CHALLENGE {
                    self.focus = Some(best.to_string());
                    self.challenger = None;
                }
            }
            _ => self.challenger = Some((best.to_string(), now)),
        }
    }
}

const CALL_GAP_US: u64 = 1_000_000;
const ACQUISITION_US: u64 = 120_000;

#[derive(Clone, Copy)]
enum Activity {
    Voice(u64),
    Reset(u64),
}

impl Activity {
    fn time(self) -> u64 {
        match self {
            Self::Voice(t) | Self::Reset(t) => t,
        }
    }
}

#[derive(Default)]
struct CallWindow {
    start: u64,
    last: u64,
}

struct Track {
    id: String,
    progress: u64,
    updated: Instant,
    pending: VecDeque<Activity>,
    call: Option<CallWindow>,
}

struct CallMonitor {
    tracks: Vec<Track>,
}

impl CallMonitor {
    fn new(ids: impl Iterator<Item = String>) -> Self {
        Self {
            tracks: ids
                .map(|id| Track {
                    id,
                    progress: 0,
                    updated: Instant::now(),
                    pending: VecDeque::new(),
                    call: None,
                })
                .collect(),
        }
    }

    fn update(&mut self, channel: usize, progress: u64, activity: Vec<Activity>) {
        if let Some(t) = self.tracks.get_mut(channel) {
            t.progress = progress;
            t.updated = Instant::now();
            t.pending.extend(activity);
            self.advance();
        }
    }

    fn advance(&mut self) {
        let now = Instant::now();
        let live = |t: &Track| now.duration_since(t.updated) < Duration::from_secs(1);
        let watermark = self
            .tracks
            .iter()
            .filter(|t| live(t))
            .map(|t| t.progress.saturating_sub(ACQUISITION_US))
            .min();
        for t in &mut self.tracks {
            if !live(t) {
                t.call = None;
                t.pending.clear();
                continue;
            }
            let Some(watermark) = watermark else {
                continue;
            };
            while t.pending.front().is_some_and(|e| e.time() <= watermark) {
                match t.pending.pop_front().unwrap() {
                    Activity::Reset(_) => t.call = None,
                    Activity::Voice(time) => {
                        if t.call
                            .as_ref()
                            .is_none_or(|c| time.saturating_sub(c.last) >= CALL_GAP_US)
                        {
                            t.call = Some(CallWindow {
                                start: time,
                                last: time,
                            });
                        } else if let Some(c) = &mut t.call {
                            c.last = time;
                        }
                    }
                }
            }
            if t.call
                .as_ref()
                .is_some_and(|c| watermark.saturating_sub(c.last) >= CALL_GAP_US)
            {
                t.call = None;
            }
        }
    }

    fn snapshot(&mut self) -> (Option<String>, Vec<String>) {
        self.advance();
        let mut calls: Vec<_> = self
            .tracks
            .iter()
            .enumerate()
            .filter_map(|(i, t)| t.call.as_ref().map(|c| (c.start, i, t.id.clone())))
            .collect();
        calls.sort_by_key(|c| (c.0, c.1));
        (
            calls.first().map(|c| c.2.clone()),
            calls.into_iter().map(|c| c.2).collect(),
        )
    }
}

#[derive(Clone, Serialize)]
pub struct JrChannelSnapshot {
    pub id: String,
    pub label: String,
    pub frequency_hz: f64,
    pub format: String,
    pub in_band: bool,
    pub carrier_locked: bool,
    pub frame_locked: bool,
    pub input_dbfs: f64,
    pub evm_percent: f64,
    pub frequency_error_hz: f64,
    pub frames: u64,
    pub synchronized_frames: u64,
    pub voice_frames: u64,
    pub rejected_voice: u64,
    pub corrected_bits: u64,
    pub audio_frames: u64,
    pub data: Stats,
    pub dropped_blocks: u64,
    pub audio_drops: u64,
    pub messages: Vec<Received>,
    pub operation_monitor: Option<OperationReception>,
    /// Added by the band scanner rather than by the user or a preset.
    pub auto: bool,
}

#[derive(Clone, Serialize)]
pub struct JrSnapshot {
    pub enabled: bool,
    pub active_preset_id: String,
    pub active_preset_label: String,
    pub running: bool,
    pub input_rate: f64,
    pub input_center_hz: f64,
    pub effective_rate: f64,
    pub effective_center_hz: f64,
    pub decimation: usize,
    pub auto_select_call: bool,
    pub pinned_channel: Option<String>,
    pub selected_channel: Option<String>,
    pub active_calls: Vec<String>,
    pub constellation: Vec<[f32; 2]>,
    pub evm_percent: f64,
    pub channels: Vec<JrChannelSnapshot>,
    pub operation_monitor: Option<OperationReception>,
    pub recording: RecordingStatus,
    pub error: Option<String>,
    pub auto_acquire: bool,
    pub acquired_group: Option<String>,
    pub acquired_channels: Vec<String>,
    pub scan: ScanStatus,
    /// Finished voice-triggered session directories, oldest first.
    pub auto_recorded: Vec<String>,
}

struct WidebandDecimator {
    decim: usize,
    is_nop_nco: bool,
    osc_re: f64,
    osc_im: f64,
    step_re: f64,
    step_im: f64,
    renorm: usize,
    taps: Vec<f32>,
    hist_re: Vec<f32>,
    hist_im: Vec<f32>,
    pos: usize,
    counter: usize,
}

impl WidebandDecimator {
    fn new(input_rate: f64, input_center: f64, target_center: f64, decim: usize) -> Self {
        let decim = decim.max(1);
        let offset = target_center - input_center;
        let nco_inc = -2.0 * PI * offset / input_rate;
        let (step_im, step_re) = nco_inc.sin_cos();
        let n_taps = (decim * 4 + 1).min(97) | 1;
        let half = (n_taps / 2) as isize;
        let fc = (0.42 / decim as f64).clamp(0.01, 0.45);
        let mut taps = Vec::with_capacity(n_taps);
        let mut sum = 0.0f64;
        for i in 0..n_taps {
            let m = i as isize - half;
            let sinc = if m == 0 {
                2.0 * fc
            } else {
                (2.0 * PI * fc * m as f64).sin() / (PI * m as f64)
            };
            let w = 0.42 - 0.5 * (2.0 * PI * i as f64 / (n_taps - 1) as f64).cos()
                + 0.08 * (4.0 * PI * i as f64 / (n_taps - 1) as f64).cos();
            let v = sinc * w;
            sum += v;
            taps.push(v as f32);
        }
        for t in &mut taps {
            *t /= sum as f32;
        }
        Self {
            decim,
            is_nop_nco: nco_inc.abs() < 1e-12,
            osc_re: 1.0,
            osc_im: 0.0,
            step_re,
            step_im,
            renorm: 0,
            taps,
            hist_re: vec![0.0; n_taps],
            hist_im: vec![0.0; n_taps],
            pos: 0,
            counter: 0,
        }
    }

    fn process(&mut self, iq: &[Complex32]) -> Vec<Complex32> {
        if self.decim == 1 && self.is_nop_nco {
            return iq.to_vec();
        }
        let n_taps = self.taps.len();
        let mut out = Vec::with_capacity(iq.len() / self.decim + 2);
        for &s in iq {
            let cs = self.osc_re as f32;
            let sn = self.osc_im as f32;
            let re = s.real * cs - s.imaginary * sn;
            let im = s.real * sn + s.imaginary * cs;
            let next_re = self.osc_re * self.step_re - self.osc_im * self.step_im;
            let next_im = self.osc_re * self.step_im + self.osc_im * self.step_re;
            self.osc_re = next_re;
            self.osc_im = next_im;
            self.renorm += 1;
            if self.renorm == 4096 {
                let inv = 1.0 / self.osc_re.hypot(self.osc_im).max(1e-12);
                self.osc_re *= inv;
                self.osc_im *= inv;
                self.renorm = 0;
            }
            self.hist_re[self.pos] = re;
            self.hist_im[self.pos] = im;
            self.pos += 1;
            if self.pos == n_taps {
                self.pos = 0;
            }
            self.counter += 1;
            if self.counter >= self.decim {
                self.counter = 0;
                let first_len = n_taps - self.pos;
                let mut acc_re = 0.0f32;
                let mut acc_im = 0.0f32;
                for ((&hr, &hi), &t) in self.hist_re[self.pos..]
                    .iter()
                    .zip(&self.hist_im[self.pos..])
                    .zip(&self.taps[..first_len])
                {
                    acc_re += hr * t;
                    acc_im += hi * t;
                }
                for ((&hr, &hi), &t) in self.hist_re[..self.pos]
                    .iter()
                    .zip(&self.hist_im[..self.pos])
                    .zip(&self.taps[first_len..])
                {
                    acc_re += hr * t;
                    acc_im += hi * t;
                }
                out.push(Complex32 {
                    real: acc_re,
                    imaginary: acc_im,
                });
            }
        }
        out
    }
}

struct WorkerBlock {
    sequence: u64,
    start_sample: u64,
    iq: Arc<[Complex32]>,
}

struct SharedChannelState {
    config: ChannelConfig,
    in_band: bool,
    status: Status,
    dropped_blocks: u64,
    audio_drops: u64,
    audio: VecDeque<(u64, Audio)>,
    pending_audio: AtomicUsize,
    progress_us: u64,
    monitored: bool,
}

struct InBandSlot {
    monitor_idx: usize,
    pipe: Pipeline,
    shared: Arc<Mutex<SharedChannelState>>,
    segment_start: u64,
    audio_origin_us: u64,
    last_snapshot: Instant,
    last_voice_at: Option<Instant>,
}

struct FeedState {
    decimator: Option<WidebandDecimator>,
    sequence: u64,
    samples_processed: u64,
    senders: Vec<SyncSender<WorkerBlock>>,
}

pub struct ActiveRuntime {
    generation: u64,
    input_rate: f64,
    input_center_hz: f64,
    effective_rate: f64,
    effective_center_hz: f64,
    decim: usize,
    in_band_count: usize,
    feed_state: Mutex<FeedState>,
    stop: Arc<AtomicBool>,
    channels: Vec<Arc<Mutex<SharedChannelState>>>,
    channel_index: HashMap<String, usize>,
    monitor: Arc<Mutex<CallMonitor>>,
    recorder: Arc<Recorder>,
    group_channel_lists: Vec<Vec<Arc<Mutex<SharedChannelState>>>>,
    handles: Mutex<Vec<JoinHandle<()>>>,
    error: Arc<Mutex<Option<String>>>,
    /// Channels whose calls win automatic selection.
    focus: Mutex<HashSet<String>>,
}

impl ActiveRuntime {
    fn start(
        generation: u64,
        input_rate: f64,
        input_center_hz: f64,
        configs: &[ChannelConfig],
    ) -> Result<Self, String> {
        let mut in_band_configs = Vec::new();
        for c in configs {
            if (c.frequency_hz - input_center_hz).abs() + 4200.0 < input_rate / 2.0 {
                in_band_configs.push(c.clone());
            }
        }

        let mut decim = 1usize;
        let mut effective_center_hz = input_center_hz;
        if input_rate > 320_000.0 && !in_band_configs.is_empty() {
            let min_f = in_band_configs
                .iter()
                .map(|c| c.frequency_hz)
                .fold(f64::INFINITY, f64::min);
            let max_f = in_band_configs
                .iter()
                .map(|c| c.frequency_hz)
                .fold(f64::NEG_INFINITY, f64::max);
            let span = (max_f - min_f) + 14_000.0;
            if span <= 300_000.0 {
                effective_center_hz = 0.5 * (min_f + max_f);
                let max_decim = (input_rate / (span * 1.25).max(200_000.0))
                    .floor()
                    .max(1.0) as usize;
                let target_decim = (input_rate / 240_000.0).floor().max(1.0) as usize;
                decim = target_decim.min(max_decim).max(1);
            }
        }
        let effective_rate = input_rate / decim as f64;
        let decimator = if decim > 1 || (effective_center_hz - input_center_hz).abs() > 1.0 {
            Some(WidebandDecimator::new(
                input_rate,
                input_center_hz,
                effective_center_hz,
                decim,
            ))
        } else {
            None
        };

        let in_band_prelim = configs
            .iter()
            .filter(|c| (c.frequency_hz - effective_center_hz).abs() + 4200.0 < effective_rate / 2.0)
            .count();
        let use_alternate = in_band_prelim <= 2 && cfg!(target_pointer_width = "64");

        let mut channels = Vec::with_capacity(configs.len());
        let mut channel_index = HashMap::with_capacity(configs.len());
        let mut in_band_pairs: Vec<(usize, Pipeline, Arc<Mutex<SharedChannelState>>)> = Vec::new();
        let mut monitor_ids = Vec::new();

        for (idx, c) in configs.iter().enumerate() {
            let in_band = (c.frequency_hz - effective_center_hz).abs() + 4200.0 < effective_rate / 2.0;
            let state = Arc::new(Mutex::new(SharedChannelState {
                config: c.clone(),
                in_band,
                status: Status {
                    input_dbfs: -120.0,
                    ..Status::default()
                },
                dropped_blocks: 0,
                audio_drops: 0,
                audio: VecDeque::new(),
                pending_audio: AtomicUsize::new(0),
                progress_us: 0,
                monitored: false,
            }));
            if in_band {
                if let Ok(pipe) = Pipeline::new_with_alternate(
                    c.clone(),
                    effective_rate,
                    effective_center_hz,
                    use_alternate,
                ) {
                    let m_idx = monitor_ids.len();
                    monitor_ids.push(c.id.clone());
                    in_band_pairs.push((m_idx, pipe, state.clone()));
                } else {
                    state.lock().unwrap().in_band = false;
                }
            }
            channel_index.insert(c.id.clone(), idx);
            channels.push(state);
        }

        let in_band_count = in_band_pairs.len();
        let dynamic_alternate = in_band_count > 2;
        let initial_alt_count = if use_alternate { in_band_count } else { 0 };
        let active_alternate_count = Arc::new(AtomicUsize::new(initial_alt_count));
        let max_dynamic_alt = if cfg!(target_pointer_width = "64") {
            2usize
        } else {
            1usize
        };
        let monitor = Arc::new(Mutex::new(CallMonitor::new(monitor_ids.into_iter())));
        let recorder = Arc::new(Recorder::default());
        let stop = Arc::new(AtomicBool::new(false));
        let error = Arc::new(Mutex::new(None));

        let cores = thread::available_parallelism().map(|n| n.get()).unwrap_or(4);
        let max_workers = cores.saturating_sub(2).clamp(2, 6);
        let worker_count = if in_band_pairs.is_empty() {
            0
        } else {
            in_band_pairs.len().min(max_workers)
        };
        let mut groups: Vec<Vec<InBandSlot>> = (0..worker_count).map(|_| Vec::new()).collect();
        for (i, (m_idx, pipe, shared)) in in_band_pairs.into_iter().enumerate() {
            groups[i % worker_count].push(InBandSlot {
                monitor_idx: m_idx,
                pipe,
                shared,
                segment_start: 0,
                audio_origin_us: 0,
                last_snapshot: Instant::now(),
                last_voice_at: None,
            });
        }

        let mut senders = Vec::with_capacity(worker_count);
        let mut group_channel_lists = Vec::with_capacity(worker_count);
        let mut handles = Vec::with_capacity(worker_count);

        for (w_idx, mut slots) in groups.into_iter().enumerate() {
            let ch_list: Vec<_> = slots.iter().map(|s| s.shared.clone()).collect();
            group_channel_lists.push(ch_list);

            let (tx, rx) = mpsc::sync_channel::<WorkerBlock>(64);
            let cancel = stop.clone();
            let mon = monitor.clone();
            let rec = recorder.clone();
            let err_out = error.clone();
            let alt_count = active_alternate_count.clone();
            let rate = effective_rate;

            let handle = thread::Builder::new()
                .name(format!("jrd-worker-{w_idx}"))
                .spawn(move || {
                    let res = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| -> Result<(), String> {
                        let mut expected = 0u64;
                        let mut busy_ratio = 0.0f64;
                        let mut overload_streak = 0u32;
                        let mut overload_cooldown_until: Option<Instant> = None;
                        let to_us = |samples: u64| (samples as f64 / rate * 1_000_000.0) as u64;
                        loop {
                            if cancel.load(Ordering::Relaxed) {
                                break;
                            }
                            let block = match rx.recv_timeout(Duration::from_millis(80)) {
                                Ok(b) => b,
                                Err(mpsc::RecvTimeoutError::Timeout) => continue,
                                Err(_) => break,
                            };
                            let disc = block.sequence != expected;
                            expected = block.sequence + 1;
                            let end_us = to_us(block.start_sample + block.iq.len() as u64);
                            let work_started = Instant::now();
                            let in_cooldown = overload_cooldown_until
                                .is_some_and(|until| Instant::now() < until);

                            for slot in &mut slots {
                                let mut activity = Vec::new();
                                if disc {
                                    slot.pipe.discontinuity()?;
                                    slot.segment_start = block.start_sample;
                                    activity.push(Activity::Reset(to_us(slot.segment_start)));
                                    let mut st = slot.shared.lock().unwrap();
                                    st.audio.clear();
                                    st.pending_audio.store(0, Ordering::Relaxed);
                                }
                                let channel_id = slot.pipe.config.id.clone();
                                let mut epoch = slot.pipe.status.epoch;
                                let seg_us = to_us(slot.segment_start);
                                let mut voice_seen = false;
                                let audio = slot.pipe.process_observed(&block.iq, |event| {
                                    let time = seg_us + event.frame.bit_offset * 1_000_000 / 9600;
                                    slot.audio_origin_us =
                                        time.saturating_sub(event.index as u64 * 40_000);
                                    if event.epoch != epoch {
                                        activity.push(Activity::Reset(time));
                                        epoch = event.epoch;
                                    }
                                    if event.corrected_bits.is_some() {
                                        voice_seen = true;
                                        activity.push(Activity::Voice(time));
                                    }
                                    rec.push_frame(&channel_id, event);
                                })?;
                                if voice_seen {
                                    slot.last_voice_at = Some(Instant::now());
                                }

                                mon.lock().unwrap().update(slot.monitor_idx, end_us, activity);

                                for a in &audio {
                                    rec.push(a);
                                }
                                let monitored = {
                                    let mut st = slot.shared.lock().unwrap();
                                    st.progress_us = end_us;
                                    if st.status.epoch != slot.pipe.status.epoch {
                                        st.audio.clear();
                                        st.status.epoch = slot.pipe.status.epoch;
                                    }
                                    for a in audio {
                                        if st.audio.len() == 125 {
                                            st.audio.pop_front();
                                            st.audio_drops += 1;
                                        }
                                        st.audio.push_back((
                                            slot.audio_origin_us + a.index as u64 * 40_000,
                                            a,
                                        ));
                                    }
                                    if !st.monitored {
                                        while st
                                            .audio
                                            .front()
                                            .is_some_and(|(time, _)| time.saturating_add(1_500_000) < st.progress_us)
                                        {
                                            st.audio.pop_front();
                                        }
                                    }
                                    st.pending_audio.store(st.audio.len(), Ordering::Relaxed);
                                    if slot.last_snapshot.elapsed() >= Duration::from_millis(120) {
                                        st.status = slot.pipe.snapshot();
                                        slot.last_snapshot = Instant::now();
                                    }
                                    st.monitored
                                };

                                if dynamic_alternate {
                                    let wants_alt = monitored
                                        || slot
                                            .last_voice_at
                                            .is_some_and(|t| t.elapsed() < Duration::from_secs(8));
                                    if wants_alt && !slot.pipe.alternate_enabled() && !in_cooldown {
                                        let mut acquired = false;
                                        let mut cur = alt_count.load(Ordering::Acquire);
                                        while cur < max_dynamic_alt {
                                            match alt_count.compare_exchange_weak(
                                                cur,
                                                cur + 1,
                                                Ordering::AcqRel,
                                                Ordering::Acquire,
                                            ) {
                                                Ok(_) => {
                                                    acquired = true;
                                                    break;
                                                }
                                                Err(next) => cur = next,
                                            }
                                        }
                                        if acquired {
                                            slot.pipe.enable_alternate();
                                        }
                                    } else if !monitored
                                        && slot.pipe.alternate_enabled()
                                        && slot
                                            .last_voice_at
                                            .is_none_or(|t| t.elapsed() > Duration::from_secs(12))
                                    {
                                        slot.pipe.disable_alternate();
                                        let _ = alt_count.fetch_sub(1, Ordering::AcqRel);
                                    }
                                }
                            }

                            let block_sec = (block.iq.len() as f64 / rate).max(1e-6);
                            let ratio = work_started.elapsed().as_secs_f64() / block_sec;
                            busy_ratio = busy_ratio * 0.8 + ratio * 0.2;
                            if busy_ratio > 0.75 {
                                overload_streak = overload_streak.saturating_add(1);
                                if overload_streak >= 10 {
                                    for slot in &mut slots {
                                        if slot.pipe.alternate_enabled() {
                                            slot.pipe.disable_alternate();
                                            let _ = alt_count.fetch_sub(1, Ordering::AcqRel);
                                        }
                                    }
                                    overload_cooldown_until =
                                        Some(Instant::now() + Duration::from_secs(30));
                                    overload_streak = 0;
                                }
                            } else {
                                overload_streak = 0;
                            }
                        }
                        for slot in &mut slots {
                            let tail = slot.pipe.flush()?;
                            for a in &tail {
                                rec.push(a);
                            }
                            let mut st = slot.shared.lock().unwrap();
                            for a in tail {
                                if st.audio.len() == 125 {
                                    st.audio.pop_front();
                                    st.audio_drops += 1;
                                }
                                st.audio.push_back((
                                    slot.audio_origin_us + a.index as u64 * 40_000,
                                    a,
                                ));
                            }
                            st.pending_audio.store(st.audio.len(), Ordering::Relaxed);
                            st.status = slot.pipe.snapshot();
                        }
                        Ok(())
                    }));
                    match res {
                        Ok(Ok(())) => {}
                        Ok(Err(e)) => {
                            *err_out.lock().unwrap() = Some(e);
                        }
                        Err(_) => {
                            *err_out.lock().unwrap() =
                                Some("JR-D worker panicked".to_string());
                        }
                    }
                })
                .map_err(|e| e.to_string())?;

            senders.push(tx);
            handles.push(handle);
        }

        Ok(Self {
            generation,
            input_rate,
            input_center_hz,
            effective_rate,
            effective_center_hz,
            decim,
            in_band_count,
            feed_state: Mutex::new(FeedState {
                decimator,
                sequence: 0,
                samples_processed: 0,
                senders,
            }),
            stop,
            channels,
            channel_index,
            monitor,
            recorder,
            group_channel_lists,
            handles: Mutex::new(handles),
            error,
            focus: Mutex::new(HashSet::new()),
        })
    }

    pub fn has_in_band_channels(&self) -> bool {
        self.in_band_count > 0
    }

    pub fn feed(&self, iq: &[Complex32]) {
        if self.in_band_count == 0 || iq.is_empty() {
            return;
        }
        let mut feed = self.feed_state.lock().unwrap();
        if feed.senders.is_empty() {
            return;
        }
        let block_vec;
        let slice = if let Some(dec) = &mut feed.decimator {
            block_vec = dec.process(iq);
            if block_vec.is_empty() {
                return;
            }
            &block_vec[..]
        } else {
            iq
        };
        let arc_iq: Arc<[Complex32]> = Arc::from(slice);
        let seq = feed.sequence;
        let start_sample = feed.samples_processed;
        feed.samples_processed += slice.len() as u64;
        feed.sequence += 1;
        for (i, tx) in feed.senders.iter().enumerate() {
            match tx.try_send(WorkerBlock {
                sequence: seq,
                start_sample,
                iq: arc_iq.clone(),
            }) {
                Ok(()) => {}
                Err(TrySendError::Full(_)) => {
                    for ch in &self.group_channel_lists[i] {
                        ch.lock().unwrap().dropped_blocks += 1;
                    }
                }
                Err(TrySendError::Disconnected(_)) => {}
            }
        }
    }

    fn configs(&self) -> Vec<ChannelConfig> {
        self.channels
            .iter()
            .map(|c| c.lock().unwrap().config.clone())
            .collect()
    }

    pub fn note_discontinuity(&self) {
        self.feed_state.lock().unwrap().sequence += 1;
    }

    fn channel_by_id(&self, id: &str) -> Option<&Arc<Mutex<SharedChannelState>>> {
        self.channel_index
            .get(id)
            .and_then(|&idx| self.channels.get(idx))
    }

    pub fn stop(&self) {
        self.stop.store(true, Ordering::Relaxed);
        self.feed_state.lock().unwrap().senders.clear();
        let handles: Vec<_> = self.handles.lock().unwrap().drain(..).collect();
        for h in handles {
            let _ = h.join();
        }
        self.recorder.stop();
    }
}

impl Drop for ActiveRuntime {
    fn drop(&mut self) {
        self.stop();
    }
}

const POLY_PHASES: usize = 6;
const POLY_TAPS_PER_PHASE: usize = 24;
const POLY_LEN: usize = POLY_PHASES * POLY_TAPS_PER_PHASE;

fn bessel_i0(x: f64) -> f64 {
    let y = 0.25 * x * x;
    let mut sum = 1.0f64;
    let mut term = 1.0f64;
    for k in 1..=25 {
        term *= y / ((k as f64) * (k as f64));
        sum += term;
        if term < 1e-15 * sum {
            break;
        }
    }
    sum
}

#[inline]
fn soft_limit(x: f32) -> f32 {
    const KNEE: f32 = 0.78;
    const CEIL: f32 = 0.97;
    let a = x.abs();
    if a <= KNEE {
        x
    } else {
        let span = CEIL - KNEE;
        let y = KNEE + span * ((a - KNEE) / span).tanh();
        y.copysign(x)
    }
}

struct Polyphase6x {
    phase_taps: [[f32; POLY_TAPS_PER_PHASE]; POLY_PHASES],
    hist: [f32; POLY_TAPS_PER_PHASE],
    pos: usize,
}

impl Polyphase6x {
    fn new() -> Self {
        let mut h = [0.0f64; POLY_LEN];
        let fc = 3_850.0 / 48_000.0;
        let mid = (POLY_LEN - 1) as f64 / 2.0;
        let beta = 7.5f64;
        let denom = bessel_i0(beta);
        for (i, slot) in h.iter_mut().enumerate() {
            let x = i as f64 - mid;
            let sinc = if x.abs() < 1e-12 {
                2.0 * fc
            } else {
                (2.0 * PI * fc * x).sin() / (PI * x)
            };
            let r = (2.0 * i as f64) / ((POLY_LEN - 1) as f64) - 1.0;
            let w = bessel_i0(beta * (1.0 - r * r).max(0.0).sqrt()) / denom;
            *slot = sinc * w;
        }
        let mut phase_taps = [[0.0f32; POLY_TAPS_PER_PHASE]; POLY_PHASES];
        for p in 0..POLY_PHASES {
            let mut sum = 0.0f64;
            for k in 0..POLY_TAPS_PER_PHASE {
                sum += h[k * POLY_PHASES + p];
            }
            if sum.abs() > 1e-12 {
                for k in 0..POLY_TAPS_PER_PHASE {
                    phase_taps[p][k] = (h[k * POLY_PHASES + p] / sum) as f32;
                }
            }
        }
        Self {
            phase_taps,
            hist: [0.0; POLY_TAPS_PER_PHASE],
            pos: 0,
        }
    }

    fn reset(&mut self) {
        self.hist = [0.0; POLY_TAPS_PER_PHASE];
        self.pos = 0;
    }

    #[allow(dead_code)]
    fn push_sample(&mut self, sample: i16, gain: f32, out: &mut Vec<i16>) {
        self.push_sample_inner(sample as f32, gain, false, out);
    }

    fn push_sample_limited(&mut self, sample: f32, gain: f32, out: &mut Vec<i16>) {
        self.push_sample_inner(sample, gain, true, out);
    }

    fn push_sample_inner(&mut self, sample: f32, gain: f32, soft: bool, out: &mut Vec<i16>) {
        self.hist[self.pos] = sample;
        for p in 0..POLY_PHASES {
            let t = &self.phase_taps[p];
            let mut acc = 0.0f32;
            for (k, &tap) in t.iter().enumerate() {
                let idx = (self.pos + POLY_TAPS_PER_PHASE - k) % POLY_TAPS_PER_PHASE;
                acc += self.hist[idx] * tap;
            }
            let raw = acc * gain;
            let scaled = if soft {
                (soft_limit(raw / 32768.0) * 32767.0).clamp(-32767.0, 32767.0)
            } else {
                raw.clamp(-32767.0, 32767.0)
            };
            out.push(scaled.round() as i16);
        }
        self.pos = (self.pos + 1) % POLY_TAPS_PER_PHASE;
    }
}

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
    fn hpf_butterworth(fs: f64, fc: f64) -> Self {
        let w0 = 2.0 * PI * fc / fs;
        let (sn, cs) = w0.sin_cos();
        let alpha = sn / (2.0 * std::f64::consts::FRAC_1_SQRT_2);
        let a0 = 1.0 + alpha;
        Self {
            b0: ((1.0 + cs) * 0.5 / a0) as f32,
            b1: (-(1.0 + cs) / a0) as f32,
            b2: ((1.0 + cs) * 0.5 / a0) as f32,
            a1: (-2.0 * cs / a0) as f32,
            a2: ((1.0 - alpha) / a0) as f32,
            z1: 0.0,
            z2: 0.0,
        }
    }

    fn high_shelf(fs: f64, fc: f64, gain_db: f64, slope: f64) -> Self {
        let a = 10.0f64.powf(gain_db / 40.0);
        let w0 = 2.0 * PI * fc / fs;
        let (sn, cs) = w0.sin_cos();
        let alpha = (sn * 0.5) * ((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0).max(0.0).sqrt();
        let sq = 2.0 * a.sqrt() * alpha;
        let a0 = (a + 1.0) - (a - 1.0) * cs + sq;
        Self {
            b0: (a * ((a + 1.0) + (a - 1.0) * cs + sq) / a0) as f32,
            b1: (-2.0 * a * ((a - 1.0) + (a + 1.0) * cs) / a0) as f32,
            b2: (a * ((a + 1.0) + (a - 1.0) * cs - sq) / a0) as f32,
            a1: (2.0 * ((a - 1.0) - (a + 1.0) * cs) / a0) as f32,
            a2: (((a + 1.0) - (a - 1.0) * cs - sq) / a0) as f32,
            z1: 0.0,
            z2: 0.0,
        }
    }

    fn reset(&mut self) {
        self.z1 = 0.0;
        self.z2 = 0.0;
    }

    #[inline]
    fn process(&mut self, x: f32) -> f32 {
        let y = self.b0 * x + self.z1;
        self.z1 = self.b1 * x - self.a1 * y + self.z2;
        self.z2 = self.b2 * x - self.a2 * y;
        y
    }
}

struct VoicePostProcessor {
    hpf: Biquad,
    presence: Biquad,
    env_sq: f32,
    current_gain: f32,
    last_out: f32,
}

impl VoicePostProcessor {
    fn new() -> Self {
        Self {
            hpf: Biquad::hpf_butterworth(8_000.0, 200.0),
            presence: Biquad::high_shelf(8_000.0, 1_800.0, 2.5, 0.7),
            env_sq: 0.0,
            current_gain: 1.0,
            last_out: 0.0,
        }
    }

    fn reset_envelope(&mut self) {
        self.env_sq = 0.0;
        self.current_gain = 1.0;
        self.last_out = 0.0;
    }

    fn reset(&mut self) {
        self.hpf.reset();
        self.presence.reset();
        self.reset_envelope();
    }

    fn process_sample(&mut self, sample: i16) -> f32 {
        // 30 ms syllabic RMS attack, 250 ms release; gated below -45 dBFS to avoid noise pumping
        const ENV_ATT: f32 = 0.00416; // 1 - exp(-1 / (0.030 * 8000))
        const ENV_REL: f32 = 0.000500; // 1 - exp(-1 / (0.250 * 8000))
        const GAIN_ATT: f32 = 0.01036; // 1 - exp(-1 / (0.012 * 8000))
        const GAIN_REL: f32 = 0.000446; // 1 - exp(-1 / (0.280 * 8000))
        const GATE_RMS: f32 = 0.0056; // -45 dBFS
        const TARGET_RMS: f32 = 0.2239; // -13 dBFS

        let x = sample as f32 / 32768.0;
        let filtered = self.presence.process(self.hpf.process(x));
        let sq = filtered * filtered;
        let ec = if sq > self.env_sq { ENV_ATT } else { ENV_REL };
        self.env_sq += ec * (sq - self.env_sq);
        let rms = self.env_sq.max(1e-12).sqrt();

        let desired_gain = if rms < GATE_RMS {
            1.0
        } else {
            // 3:1 syllabic compression toward -13 dBFS, bounded [-2.5 dB, +13 dB]
            (TARGET_RMS / rms).powf(2.0 / 3.0).clamp(0.75, 4.5)
        };
        let gc = if desired_gain < self.current_gain {
            GAIN_ATT
        } else {
            GAIN_REL
        };
        self.current_gain += gc * (desired_gain - self.current_gain);

        let y = (filtered * self.current_gain).clamp(-1.5, 1.5);
        self.last_out = y * 32768.0;
        self.last_out
    }
}

pub struct JrAudioDrainer {
    upsampler: Polyphase6x,
    post: VoicePostProcessor,
    last_selected_channel: Option<String>,
    runtime_gen: u64,
    last_frame: Option<(u64, u32)>,
}

impl JrAudioDrainer {
    pub fn new() -> Self {
        Self {
            upsampler: Polyphase6x::new(),
            post: VoicePostProcessor::new(),
            last_selected_channel: None,
            runtime_gen: 0,
            last_frame: None,
        }
    }

    pub fn reset(&mut self) {
        self.upsampler.reset();
        self.post.reset();
        self.last_selected_channel = None;
        self.runtime_gen = 0;
        self.last_frame = None;
    }
}

fn resolve_selected_channel_with(
    rt: &ActiveRuntime,
    auto_select_call: bool,
    pinned_channel: Option<&String>,
) -> (Option<String>, Vec<String>) {
    let (mut preferred, active_calls) = rt.monitor.lock().unwrap().snapshot();
    {
        let focus = rt.focus.lock().unwrap();
        if let Some(id) = active_calls.iter().find(|id| focus.contains(*id)) {
            preferred = Some(id.clone());
        }
    }
    let selected_channel = if !auto_select_call {
        pinned_channel.cloned()
    } else {
        preferred
            .or_else(|| pinned_channel.cloned())
            .or_else(|| active_calls.first().cloned())
    };
    (selected_channel, active_calls)
}

/// Drains ONLY the selected channel's 8 kHz PCM, applies voice post-processing
/// + gap alignment, and upsamples 6x to 48 kHz mono i16.
pub fn drain_runtime_audio(
    rt: &ActiveRuntime,
    auto_select_call: bool,
    pinned_channel: Option<&String>,
    drainer: &mut JrAudioDrainer,
    audio_48k_out: &mut Vec<i16>,
    gain: f32,
) -> bool {
    if drainer.runtime_gen != rt.generation {
        drainer.upsampler.reset();
        drainer.post.reset();
        drainer.last_selected_channel = None;
        drainer.last_frame = None;
        drainer.runtime_gen = rt.generation;
    }
    let (selected_channel, _) = resolve_selected_channel_with(rt, auto_select_call, pinned_channel);
    if selected_channel != drainer.last_selected_channel {
        if let Some(prev_id) = drainer.last_selected_channel.as_deref() {
            if let Some(prev_arc) = rt.channel_by_id(prev_id) {
                prev_arc.lock().unwrap().monitored = false;
            }
        }
        drainer.upsampler.reset();
        drainer.post.reset();
        drainer.last_frame = None;
        drainer.last_selected_channel = selected_channel.clone();
    }
    let Some(sel_id) = selected_channel.as_deref() else {
        return false;
    };

    let mut drained_audio = Vec::new();
    if let Some(ch_arc) = rt.channel_by_id(sel_id) {
        let mut ch = ch_arc.lock().unwrap();
        ch.monitored = true;
        if ch.pending_audio.load(Ordering::Relaxed) > 0 || !ch.audio.is_empty() {
            drained_audio.extend(ch.audio.drain(..).map(|(_, a)| a));
            ch.pending_audio.store(0, Ordering::Relaxed);
        }
    }

    for frame in drained_audio {
        let mut fade_in = false;
        if let Some((prev_ep, prev_idx)) = drainer.last_frame {
            if frame.epoch != prev_ep {
                drainer.post.reset_envelope();
                fade_in = true;
            } else if frame.index > prev_idx + 1 {
                let missing = (frame.index - prev_idx - 1) as usize;
                if missing <= 3 {
                    let decay_base = drainer.post.last_out;
                    let total_pad = missing * 320;
                    for k in 0..total_pad {
                        let pad = if k < 64 {
                            decay_base * (1.0 - (k as f32 / 64.0))
                        } else {
                            0.0
                        };
                        drainer.upsampler.push_sample_limited(pad, gain, audio_48k_out);
                    }
                    fade_in = true;
                } else {
                    drainer.post.reset_envelope();
                    fade_in = true;
                }
            }
        }
        for (i, &sample) in frame.pcm.iter().enumerate() {
            let mut processed = drainer.post.process_sample(sample);
            if fade_in && i < 24 {
                processed *= (i + 1) as f32 / 24.0;
            }
            drainer
                .upsampler
                .push_sample_limited(processed, gain, audio_48k_out);
        }
        drainer.last_frame = Some((frame.epoch, frame.index));
    }

    true
}

pub struct JrSnapshotParams {
    enabled: bool,
    active_preset_id: String,
    preset_label: String,
    input_rate: f64,
    input_center_hz: f64,
    auto_select_call: bool,
    pinned_channel: Option<String>,
    last_error: Option<String>,
    fallback_configs: Vec<ChannelConfig>,
    runtime: Option<Arc<ActiveRuntime>>,
    auto_acquire: bool,
    acquired_group: Option<String>,
    acquired_channels: Vec<String>,
    scan: ScanStatus,
    auto_recorded: Vec<String>,
}

impl JrSnapshotParams {
    pub fn build(self) -> JrSnapshot {
        let Some(rt) = self.runtime.as_ref() else {
            let channels = self
                .fallback_configs
                .into_iter()
                .map(|c| JrChannelSnapshot {
                    auto: is_auto_channel(&c.id),
                    id: c.id,
                    label: c.label,
                    frequency_hz: c.frequency_hz,
                    format: format!("{:?}", c.format),
                    in_band: false,
                    carrier_locked: false,
                    frame_locked: false,
                    input_dbfs: -120.0,
                    evm_percent: 0.0,
                    frequency_error_hz: 0.0,
                    frames: 0,
                    synchronized_frames: 0,
                    voice_frames: 0,
                    rejected_voice: 0,
                    corrected_bits: 0,
                    audio_frames: 0,
                    data: Stats::default(),
                    dropped_blocks: 0,
                    audio_drops: 0,
                    messages: Vec::new(),
                    operation_monitor: None,
                })
                .collect();
            return JrSnapshot {
                enabled: self.enabled,
                active_preset_id: self.active_preset_id,
                active_preset_label: self.preset_label,
                running: false,
                input_rate: self.input_rate,
                input_center_hz: self.input_center_hz,
                effective_rate: self.input_rate,
                effective_center_hz: self.input_center_hz,
                decimation: 1,
                auto_select_call: self.auto_select_call,
                pinned_channel: self.pinned_channel.clone(),
                selected_channel: self.pinned_channel,
                active_calls: Vec::new(),
                constellation: Vec::new(),
                evm_percent: 0.0,
                channels,
                operation_monitor: None,
                recording: RecordingStatus::default(),
                error: self.last_error,
                auto_acquire: self.auto_acquire,
                acquired_group: self.acquired_group,
                acquired_channels: self.acquired_channels,
                scan: self.scan,
                auto_recorded: self.auto_recorded,
            };
        };

        let (selected_channel, active_calls) =
            resolve_selected_channel_with(rt, self.auto_select_call, self.pinned_channel.as_ref());

        let mut selected_constellation = Vec::new();
        let mut selected_evm = 0.0f64;
        let mut latest_op_monitor: Option<OperationReception> = None;

        let mut ch_snapshots = Vec::with_capacity(rt.channels.len());
        for ch_arc in &rt.channels {
            let ch = ch_arc.lock().unwrap();
            let is_selected = selected_channel.as_deref() == Some(ch.config.id.as_str());
            if is_selected {
                selected_constellation = ch.status.constellation.clone();
                selected_evm = ch.status.evm_percent;
            }
            if let Some(op) = &ch.status.operation_monitor {
                let replace = latest_op_monitor
                    .as_ref()
                    .is_none_or(|cur| op.last_received_at > cur.last_received_at);
                if replace {
                    latest_op_monitor = Some(op.clone());
                }
            }
            ch_snapshots.push(JrChannelSnapshot {
                auto: is_auto_channel(&ch.config.id),
                id: ch.config.id.clone(),
                label: ch.config.label.clone(),
                frequency_hz: ch.config.frequency_hz,
                format: format!("{:?}", ch.config.format),
                in_band: ch.in_band,
                carrier_locked: ch.status.carrier_locked,
                frame_locked: ch.status.frame_locked,
                input_dbfs: ch.status.input_dbfs,
                evm_percent: ch.status.evm_percent,
                frequency_error_hz: ch.status.frequency_error_hz,
                frames: ch.status.frames,
                synchronized_frames: ch.status.synchronized_frames,
                voice_frames: ch.status.voice_frames,
                rejected_voice: ch.status.rejected_voice,
                corrected_bits: ch.status.corrected_bits,
                audio_frames: ch.status.audio_frames,
                data: ch.status.data.clone(),
                dropped_blocks: ch.dropped_blocks,
                audio_drops: ch.audio_drops,
                messages: ch.status.messages.iter().take(40).cloned().collect(),
                operation_monitor: ch.status.operation_monitor.clone(),
            });
        }

        if selected_constellation.is_empty() {
            if let Some(best) = ch_snapshots
                .iter()
                .find(|c| c.carrier_locked && c.in_band)
                .or_else(|| ch_snapshots.iter().find(|c| c.in_band))
            {
                if let Some(ch_arc) = rt.channel_by_id(&best.id) {
                    let ch = ch_arc.lock().unwrap();
                    selected_constellation = ch.status.constellation.clone();
                    selected_evm = ch.status.evm_percent;
                }
            }
        }

        let err = rt.error.lock().unwrap().clone().or(self.last_error);
        JrSnapshot {
            enabled: self.enabled,
            active_preset_id: self.active_preset_id,
            active_preset_label: self.preset_label,
            running: true,
            input_rate: rt.input_rate,
            input_center_hz: rt.input_center_hz,
            effective_rate: rt.effective_rate,
            effective_center_hz: rt.effective_center_hz,
            decimation: rt.decim,
            auto_select_call: self.auto_select_call,
            pinned_channel: self.pinned_channel,
            selected_channel,
            active_calls,
            constellation: selected_constellation,
            evm_percent: selected_evm,
            channels: ch_snapshots,
            operation_monitor: latest_op_monitor,
            recording: rt.recorder.snapshot(),
            error: err,
            auto_acquire: self.auto_acquire,
            acquired_group: self.acquired_group,
            acquired_channels: self.acquired_channels,
            scan: self.scan,
            auto_recorded: self.auto_recorded,
        }
    }
}

pub struct JrPluginManager {
    presets: Vec<ReceivePreset>,
    active_preset_id: String,
    enabled_channel_ids: HashSet<String>,
    custom_channels: Vec<ChannelConfig>,
    enabled: bool,
    auto_select_call: bool,
    pinned_channel: Option<String>,
    runtime: Option<Arc<ActiveRuntime>>,
    next_generation: u64,
    input_rate: f64,
    input_center_hz: f64,
    recording_dir: Option<PathBuf>,
    recording_options: OutputOptions,
    last_error: Option<String>,
    auto_acquire: bool,
    acquisition: Acquisition,
    auto_channels: Vec<ChannelConfig>,
    found: Vec<f64>,
    scanner: Option<Arc<BandScanner>>,
    auto_record: Option<AutoRecord>,
    auto_recorded: Arc<Mutex<Vec<String>>>,
    #[cfg(test)]
    test_drainer: JrAudioDrainer,
}

impl Drop for JrPluginManager {
    fn drop(&mut self) {
        self.stop_runtime();
    }
}

impl JrPluginManager {
    pub fn new() -> Self {
        let presets = presets::catalog()
            .expect("bundled JR presets must be valid")
            .to_vec();
        let active = presets.first().expect("at least one JR preset");
        let enabled_channel_ids: HashSet<String> =
            active.channels.iter().map(|c| c.id.clone()).collect();
        let active_preset_id = active.id.clone();
        Self {
            presets,
            active_preset_id,
            enabled_channel_ids,
            custom_channels: Vec::new(),
            enabled: false,
            auto_select_call: true,
            pinned_channel: None,
            runtime: None,
            next_generation: 1,
            input_rate: 240_000.0,
            input_center_hz: 352_603_125.0,
            recording_dir: None,
            recording_options: OutputOptions::default(),
            last_error: None,
            auto_acquire: false,
            acquisition: Acquisition::default(),
            auto_channels: Vec::new(),
            found: Vec::new(),
            scanner: None,
            auto_record: None,
            auto_recorded: Arc::default(),
            #[cfg(test)]
            test_drainer: JrAudioDrainer::new(),
        }
    }

    fn stop_runtime(&mut self) {
        if let Some(rt) = self.runtime.take() {
            rt.stop();
        }
    }

    pub fn runtime_arc(&self) -> Option<Arc<ActiveRuntime>> {
        self.runtime.clone()
    }

    pub fn drain_params(&self) -> Option<(Arc<ActiveRuntime>, bool, Option<String>)> {
        let rt = self.runtime.clone()?;
        Some((rt, self.auto_select_call, self.pinned_channel.clone()))
    }

    #[allow(dead_code)]
    pub fn is_running(&self) -> bool {
        self.enabled && self.runtime.is_some()
    }

    pub fn scanner_arc(&self) -> Option<Arc<BandScanner>> {
        self.scanner.clone()
    }

    fn scanning_mode(&self) -> bool {
        self.auto_acquire && self.active_preset_id == CUSTOM_PRESET_ID
    }

    /// Whether digital audio replaces the analog demodulator. While scanning,
    /// analog stays audible until a digital channel is actually received.
    pub fn has_in_band_channels(&self) -> bool {
        self.enabled
            && !(self.scanning_mode()
                && self.auto_select_call
                && self.acquisition.seen.is_empty())
            && self
                .runtime
                .as_ref()
                .is_some_and(|rt| rt.has_in_band_channels())
    }

    pub fn presets_json(&self) -> String {
        serde_json::to_string(&self.presets).unwrap_or_else(|_| "[]".into())
    }

    pub fn load_external_presets(&mut self, json: &str) -> Result<String, String> {
        let parsed = presets::parse(json)?;
        self.presets = parsed;
        if let Some(first) = self.presets.first() {
            let id = first.id.clone();
            self.select_preset(&id)?;
        }
        Ok(self.presets_json())
    }

    pub fn reset_builtin_presets(&mut self) -> Result<String, String> {
        self.presets = presets::catalog()?.to_vec();
        if let Some(first) = self.presets.first() {
            let id = first.id.clone();
            self.select_preset(&id)?;
        }
        Ok(self.presets_json())
    }

    pub fn select_preset(&mut self, id: &str) -> Result<(), String> {
        let preset = self
            .presets
            .iter()
            .find(|p| p.id == id)
            .ok_or_else(|| format!("Unknown JR preset: {id}"))?
            .clone();
        self.active_preset_id = preset.id;
        self.enabled_channel_ids = preset.channels.iter().map(|c| c.id.clone()).collect();
        self.pinned_channel = None;
        self.rebuild_runtime_if_needed();
        Ok(())
    }

    #[cfg(test)]
    pub fn set_call_selection(&mut self, auto_select: bool, pinned: Option<String>) {
        self.auto_select_call = auto_select;
        self.pinned_channel = pinned.filter(|s| !s.is_empty());
    }

    pub fn set_custom_channels_json(&mut self, json: &str) -> Result<(), String> {
        let items: Vec<CustomChannelInput> =
            serde_json::from_str(json).map_err(|e| format!("Invalid custom channels JSON: {e}"))?;
        let mut parsed = Vec::with_capacity(items.len().min(MAX_CUSTOM_CHANNELS));
        let mut seen_ids = HashSet::new();
        let mut seen_freqs = HashSet::new();

        for item in items {
            let freq = item.frequency_hz.round();
            if !freq.is_finite() || !(100_000.0..=10_000_000_000.0).contains(&freq) {
                continue;
            }
            let freq_u64 = freq as u64;
            let trimmed_id = item.id.trim();
            let id = if trimmed_id.is_empty() {
                format!("custom-{freq_u64}")
            } else {
                trimmed_id.to_string()
            };
            if seen_ids.contains(&id) || seen_freqs.contains(&freq_u64) {
                continue;
            }
            seen_ids.insert(id.clone());
            seen_freqs.insert(freq_u64);
            let trimmed_label = item.label.trim();
            let label = if trimmed_label.is_empty() {
                format!("{:.5} MHz", freq / 1_000_000.0)
            } else {
                trimmed_label.to_string()
            };
            parsed.push(ChannelConfig {
                id,
                label,
                frequency_hz: freq,
                format: parse_format(&item.format),
            });
            if parsed.len() == MAX_CUSTOM_CHANNELS {
                break;
            }
        }

        if channel_configs_equal(&self.custom_channels, &parsed) {
            return Ok(());
        }

        self.custom_channels = parsed;
        if self.active_preset_id == CUSTOM_PRESET_ID {
            if let Some(pin) = self.pinned_channel.as_deref() {
                if !self.active_configs().iter().any(|c| c.id == pin) {
                    self.pinned_channel = None;
                }
            }
            if self.enabled {
                self.rebuild_runtime_if_needed();
            }
            self.update_known_channels();
        }
        Ok(())
    }

    pub fn configure(
        &mut self,
        enabled: bool,
        preset_id: &str,
        enabled_channels: Option<HashSet<String>>,
        auto_select: bool,
        pinned: Option<String>,
    ) {
        let mut need_rebuild = false;
        if preset_id == CUSTOM_PRESET_ID {
            if self.active_preset_id != CUSTOM_PRESET_ID {
                self.active_preset_id = CUSTOM_PRESET_ID.to_string();
                self.pinned_channel = None;
                need_rebuild = true;
            }
        } else {
            if !preset_id.is_empty() && preset_id != self.active_preset_id {
                if let Some(preset) = self.presets.iter().find(|p| p.id == preset_id).cloned() {
                    self.active_preset_id = preset.id;
                    self.enabled_channel_ids = preset.channels.iter().map(|c| c.id.clone()).collect();
                    self.pinned_channel = None;
                    need_rebuild = true;
                }
            }
            if let Some(ids) = enabled_channels {
                if ids != self.enabled_channel_ids {
                    self.enabled_channel_ids = ids;
                    need_rebuild = true;
                }
            }
        }
        self.auto_select_call = auto_select;
        let configs = self.active_configs();
        self.pinned_channel = pinned.filter(|s| configs.iter().any(|c| c.id == *s));

        if self.enabled != enabled {
            self.enabled = enabled;
            if !enabled {
                self.stop_runtime();
                self.sync_scanner(true);
                return;
            }
            need_rebuild = true;
        }
        if enabled && (need_rebuild || self.runtime.is_none()) {
            self.rebuild_runtime_if_needed();
        }
        self.sync_scanner(false);
    }

    /// Follow whatever is receivable: every wave of a JR preset regardless of
    /// the manual selection, or any compatible carrier in custom mode.
    pub fn set_auto_acquire(&mut self, enabled: bool) {
        if self.auto_acquire == enabled {
            return;
        }
        let before = self.active_configs();
        self.auto_acquire = enabled;
        self.acquisition = Acquisition::default();
        self.found.clear();
        if !enabled {
            self.auto_channels.clear();
        }
        if let Some(rt) = &self.runtime {
            rt.focus.lock().unwrap().clear();
        }
        let after = self.active_configs();
        if let Some(pin) = self.pinned_channel.as_deref() {
            if !after.iter().any(|c| c.id == pin) {
                self.pinned_channel = None;
            }
        }
        if self.enabled && !channel_configs_equal(&before, &after) {
            self.rebuild_runtime_if_needed();
        }
        self.sync_scanner(false);
    }

    fn sync_scanner(&mut self, restart: bool) {
        let wanted = self.enabled && self.scanning_mode();
        if restart || !wanted {
            self.scanner = None;
        }
        if wanted && self.scanner.is_none() {
            let known = self.active_configs().iter().map(|c| c.frequency_hz).collect();
            match BandScanner::start(self.input_rate, self.input_center_hz, known) {
                Ok(s) => self.scanner = Some(Arc::new(s)),
                Err(e) => self.last_error = Some(e),
            }
        }
    }

    fn update_known_channels(&self) {
        if let Some(s) = &self.scanner {
            s.set_known(self.active_configs().iter().map(|c| c.frequency_hz).collect());
        }
    }

    /// Periodic housekeeping, driven by the snapshot poll.
    pub fn tick(&mut self) {
        if !self.enabled || !self.auto_acquire {
            return;
        }
        if let Some(s) = &self.scanner {
            self.found.extend(s.take_confirmed());
        }
        if !self.found.is_empty() {
            // Adding a channel restarts the decoders, so never cut a call.
            let busy = self
                .runtime
                .as_ref()
                .is_some_and(|rt| rt.monitor.lock().unwrap().snapshot().0.is_some());
            if !busy {
                let found = std::mem::take(&mut self.found);
                self.adopt(&found);
            }
        }
        self.update_acquisition(Instant::now());
    }

    fn adopt(&mut self, found: &[f64]) {
        let mut changed = false;
        for &frequency_hz in found {
            let known = self.active_configs();
            if known
                .iter()
                .any(|c| (c.frequency_hz - frequency_hz).abs() < SAME_CHANNEL_HZ)
            {
                continue;
            }
            if self.auto_channels.len() >= MAX_AUTO_CHANNELS {
                // Drop the oldest one that is not being received now.
                let seen = &self.acquisition.seen;
                let Some(old) = self
                    .auto_channels
                    .iter()
                    .position(|c| !seen.contains_key(&c.id))
                else {
                    break;
                };
                self.auto_channels.remove(old);
            }
            self.auto_channels.push(ChannelConfig {
                id: format!("auto-{}", frequency_hz as u64),
                label: format!("自動検出 {:.5}", frequency_hz / 1e6),
                frequency_hz,
                format: Format::Slotted,
            });
            changed = true;
        }
        if changed {
            self.rebuild_runtime_if_needed();
            self.update_known_channels();
        }
    }

    fn update_acquisition(&mut self, now: Instant) {
        let Some(rt) = self.runtime.clone() else {
            return;
        };
        // Lock flags freeze when the input stops, so require fresh samples.
        let samples = rt.feed_state.lock().unwrap().samples_processed;
        let fed = &mut self.acquisition.fed;
        if (fed.0, fed.1) != (rt.generation, samples) {
            *fed = (rt.generation, samples, (samples > 0).then_some(now));
        }
        let live = fed
            .2
            .is_some_and(|t| now.duration_since(t) < Duration::from_secs(1));
        let mut locked = Vec::new();
        if live {
            for ch in &rt.channels {
                let ch = ch.lock().unwrap();
                if ch.in_band && ch.status.frame_locked {
                    locked.push(LockedChannel {
                        id: ch.config.id.clone(),
                        group: channel_group(&ch.config.label).map(String::from),
                        evm: ch.status.evm_percent,
                    });
                }
            }
        }
        let busy = {
            let calls = rt.monitor.lock().unwrap().snapshot().1;
            let focus = rt.focus.lock().unwrap();
            calls.iter().any(|id| focus.contains(id))
        };
        self.acquisition.update(&locked, busy, now);
        let focus = self.acquisition.focus.clone();
        *rt.focus.lock().unwrap() = self
            .active_configs()
            .into_iter()
            .filter(|c| focus.is_some() && channel_group(&c.label) == focus.as_deref())
            .map(|c| c.id)
            .collect();
    }

    /// `None` turns voice-triggered recording off.
    pub fn set_auto_record(&mut self, dir: Option<PathBuf>, options: OutputOptions, hang: Duration) {
        let next = dir.map(|dir| AutoRecord { dir, options, hang });
        let same = match (&self.auto_record, &next) {
            (None, None) => true,
            (Some(a), Some(b)) => {
                a.dir == b.dir
                    && a.hang == b.hang
                    && a.options.raw_frames == b.options.raw_frames
                    && a.options.data_messages == b.options.data_messages
            }
            _ => false,
        };
        if same {
            return;
        }
        self.auto_record = next;
        // A manual recording keeps running; auto resumes when it stops.
        if self.recording_dir.is_none() {
            if let Some(rt) = self.runtime.clone() {
                rt.recorder.stop();
                self.arm_auto_record(&rt);
            }
        }
    }

    fn arm_auto_record(&mut self, rt: &ActiveRuntime) {
        let Some(auto) = &self.auto_record else {
            return;
        };
        let trigger = AutoTrigger {
            hang: auto.hang,
            completed: self.auto_recorded.clone(),
        };
        let armed = rt
            .recorder
            .start_auto(&auto.dir, &rt.configs(), auto.options, trigger);
        if let Err(e) = armed {
            self.last_error = Some(e);
        }
    }

    pub fn set_stream_params(&mut self, rate: f64, center_hz: f64) {
        let changed = (rate - self.input_rate).abs() > 1.0
            || (center_hz - self.input_center_hz).abs() > 1.0;
        self.input_rate = rate;
        self.input_center_hz = center_hz;
        if changed {
            self.found.clear();
            self.auto_channels
                .retain(|c| (c.frequency_hz - center_hz).abs() + 4200.0 < rate / 2.0);
        }
        if changed && self.enabled {
            self.rebuild_runtime_if_needed();
            self.sync_scanner(true);
        }
    }

    pub fn start_recording(&mut self, dir: PathBuf, opts: OutputOptions) -> Result<RecordingStatus, String> {
        let rt = self
            .runtime
            .clone()
            .ok_or_else(|| "JR-D プラグインを有効にして受信を開始してから録音してください".to_string())?;
        if rt.recorder.snapshot().auto {
            rt.recorder.stop();
        }
        match rt.recorder.start_with_options(&dir, &rt.configs(), opts) {
            Ok(status) => {
                self.recording_dir = Some(dir);
                self.recording_options = opts;
                Ok(status)
            }
            Err(e) => {
                if self.recording_dir.is_none() {
                    self.arm_auto_record(&rt);
                }
                Err(e)
            }
        }
    }

    pub fn stop_recording(&mut self) -> RecordingStatus {
        self.recording_dir = None;
        if let Some(rt) = self.runtime.clone() {
            let status = rt.recorder.stop();
            self.arm_auto_record(&rt);
            status
        } else {
            RecordingStatus::default()
        }
    }

    fn active_configs(&self) -> Vec<ChannelConfig> {
        if self.active_preset_id == CUSTOM_PRESET_ID {
            let mut configs = self.custom_channels.clone();
            for c in &self.auto_channels {
                if configs.len() < MAX_CUSTOM_CHANNELS
                    && !configs
                        .iter()
                        .any(|k| (k.frequency_hz - c.frequency_hz).abs() < SAME_CHANNEL_HZ)
                {
                    configs.push(c.clone());
                }
            }
            return configs;
        }
        let Some(preset) = self.presets.iter().find(|p| p.id == self.active_preset_id) else {
            return Vec::new();
        };
        preset
            .channels
            .iter()
            .filter(|c| self.auto_acquire || self.enabled_channel_ids.contains(&c.id))
            .cloned()
            .collect()
    }

    fn rebuild_runtime_if_needed(&mut self) {
        self.stop_runtime();
        self.last_error = None;
        if !self.enabled {
            return;
        }
        let configs = self.active_configs();
        if configs.is_empty() {
            return;
        }
        let gen = self.next_generation;
        self.next_generation = self.next_generation.wrapping_add(1).max(1);
        match ActiveRuntime::start(gen, self.input_rate, self.input_center_hz, &configs) {
            Ok(rt) => {
                if let Some(dir) = &self.recording_dir {
                    if let Err(e) =
                        rt.recorder
                            .start_with_options(dir, &rt.configs(), self.recording_options)
                    {
                        self.last_error = Some(e);
                    }
                } else {
                    self.arm_auto_record(&rt);
                }
                self.runtime = Some(Arc::new(rt));
            }
            Err(e) => {
                self.last_error = Some(e);
            }
        }
    }

    pub fn snapshot_params(&self) -> JrSnapshotParams {
        let preset_label = if self.active_preset_id == CUSTOM_PRESET_ID {
            "任意周波数".to_string()
        } else {
            self.presets
                .iter()
                .find(|p| p.id == self.active_preset_id)
                .map(|p| p.label.clone())
                .unwrap_or_default()
        };
        let fallback_configs = if self.runtime.is_none() {
            self.active_configs()
        } else {
            Vec::new()
        };
        JrSnapshotParams {
            enabled: self.enabled,
            active_preset_id: self.active_preset_id.clone(),
            preset_label,
            input_rate: self.input_rate,
            input_center_hz: self.input_center_hz,
            auto_select_call: self.auto_select_call,
            pinned_channel: self.pinned_channel.clone(),
            last_error: self.last_error.clone(),
            fallback_configs,
            runtime: self.runtime.clone(),
            auto_acquire: self.auto_acquire,
            acquired_group: self
                .acquisition
                .focus
                .clone()
                .filter(|_| !self.acquisition.seen.is_empty()),
            acquired_channels: {
                let mut ids: Vec<_> = self.acquisition.seen.keys().cloned().collect();
                ids.sort();
                ids
            },
            scan: self.scanner.as_ref().map(|s| s.status()).unwrap_or_default(),
            auto_recorded: self.auto_recorded.lock().unwrap().clone(),
        }
    }

    #[cfg(test)]
    pub fn drain_audio(&mut self, audio_48k_out: &mut Vec<i16>, gain: f32) -> bool {
        let Some(rt) = self.runtime.as_ref() else {
            return false;
        };
        drain_runtime_audio(
            rt,
            self.auto_select_call,
            self.pinned_channel.as_ref(),
            &mut self.test_drainer,
            audio_48k_out,
            gain,
        )
    }

    #[cfg(test)]
    pub fn snapshot(&self) -> JrSnapshot {
        self.snapshot_params().build()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bundled_jr_presets_contain_east_22ch_and_112_routes() {
        let mgr = JrPluginManager::new();
        let east = mgr.presets.iter().find(|p| p.id == "east").expect("east preset");
        assert_eq!(east.channels.len(), 22);
        assert_eq!(east.routes.len(), 112);
        assert!((east.center_hz - 352_603_125.0).abs() < 1.0);
    }

    #[test]
    fn jr_runtime_decimates_wideband_stream_for_22_channels() {
        let mgr = JrPluginManager::new();
        let east = mgr.presets.iter().find(|p| p.id == "east").unwrap();
        let rt = ActiveRuntime::start(1, 2_048_000.0, 352_603_125.0, &east.channels).unwrap();
        assert_eq!(rt.decim, 8);
        assert!((rt.effective_rate - 256_000.0).abs() < 1.0);
        assert!(rt.channels.iter().all(|c| c.lock().unwrap().in_band));
        let zeros = vec![Complex32::default(); 8192];
        rt.feed(&zeros);
        std::thread::sleep(Duration::from_millis(40));
        rt.stop();
        assert!(rt.error.lock().unwrap().is_none());
    }

    #[test]
    fn jr_polyphase_upsampler_preserves_dc_and_suppresses_images() {
        let mut up = Polyphase6x::new();
        let mut dc_out = Vec::new();
        for _ in 0..40 {
            up.push_sample(10_000, 1.0, &mut dc_out);
        }
        // After 24-sample warm-up (144 output samples), all 6 phases must hold DC within +/- 1
        for &s in &dc_out[144..] {
            assert!((s - 10_000).abs() <= 1, "DC ripple detected: {s}");
        }

        let measure_sine_db = |up: &mut Polyphase6x, input_freq_hz: f64, probe_freq_hz: f64| -> f64 {
            up.reset();
            let mut out = Vec::new();
            for n in 0..960 {
                let x = (12_000.0 * (2.0 * PI * input_freq_hz * n as f64 / 8_000.0).sin()).round()
                    as i16;
                up.push_sample(x, 1.0, &mut out);
            }
            let steady = &out[384..];
            let mut re = 0.0f64;
            let mut im = 0.0f64;
            for (i, &s) in steady.iter().enumerate() {
                let ph = 2.0 * PI * probe_freq_hz * i as f64 / 48_000.0;
                re += s as f64 * ph.cos();
                im -= s as f64 * ph.sin();
            }
            let mag = (re * re + im * im).sqrt() / steady.len() as f64;
            20.0 * mag.max(1e-6).log10()
        };

        let db_1k = measure_sine_db(&mut up, 1_000.0, 1_000.0);
        let db_3k4 = measure_sine_db(&mut up, 3_400.0, 3_400.0);
        let db_5k_img = measure_sine_db(&mut up, 3_000.0, 5_000.0);
        let db_7k_img = measure_sine_db(&mut up, 1_000.0, 7_000.0);

        assert!(
            db_1k - db_3k4 < 1.0,
            "expected < 1.0 dB 3.4 kHz droop, got {:.2} dB",
            db_1k - db_3k4
        );
        assert!(
            db_1k - db_5k_img > 60.0,
            "expected > 60 dB 5 kHz image suppression, got {:.2} dB",
            db_1k - db_5k_img
        );
        assert!(
            db_1k - db_7k_img > 60.0,
            "expected > 60 dB 7 kHz image suppression, got {:.2} dB",
            db_1k - db_7k_img
        );
    }

    #[test]
    fn voice_post_processor_levels_speech_gates_noise_and_soft_limits() {
        let synth = |post: &mut VoicePostProcessor, amp: f32, samples: usize| -> Vec<f32> {
            (0..samples)
                .map(|i| {
                    let s = (amp * 32767.0 * (2.0 * PI * 1_000.0 * i as f64 / 8_000.0).sin() as f32)
                        .round() as i16;
                    post.process_sample(s)
                })
                .collect()
        };
        let rms_of = |xs: &[f32]| -> f64 {
            (xs.iter().map(|&v| (v as f64 / 32768.0).powi(2)).sum::<f64>() / xs.len() as f64).sqrt()
        };

        let mut post = VoicePostProcessor::new();
        // Quiet -55 dBFS noise must NOT be boosted (gated below -46 dBFS)
        let quiet = synth(&mut post, 10.0f32.powf(-55.0 / 20.0), 1600);
        let quiet_rms = rms_of(&quiet[800..]);
        assert!(quiet_rms < 0.004, "noise gate failed, quiet rms={quiet_rms}");

        // Compare -34 dBFS quiet speech vs -12 dBFS loud speech (22 dB raw spread)
        post.reset();
        let soft = synth(&mut post, 10.0f32.powf(-34.0 / 20.0), 4000);
        let soft_rms = rms_of(&soft[2400..]);
        post.reset();
        let loud = synth(&mut post, 10.0f32.powf(-12.0 / 20.0), 4000);
        let loud_rms = rms_of(&loud[2400..]);
        let spread_db = 20.0 * (loud_rms / soft_rms.max(1e-6)).log10();
        assert!(
            spread_db < 12.0,
            "expected speech AGC to compress 22 dB spread below 12 dB, got {spread_db:.2} dB"
        );

        // Soft limiter must bound extreme user gain cleanly below full scale without wrap/overflow
        let mut up = Polyphase6x::new();
        let mut hot = Vec::new();
        for _ in 0..80 {
            up.push_sample_limited(32000.0, 3.0, &mut hot);
        }
        let max_abs = hot.iter().map(|&s| s.unsigned_abs()).max().unwrap_or(0);
        assert!(max_abs <= 31800, "soft limiter ceiling exceeded: {max_abs}");
    }

    #[test]
    fn drain_runtime_audio_pads_short_gaps_and_skips_long_pauses() {
        let mut mgr = JrPluginManager::new();
        mgr.set_stream_params(240_000.0, 352_603_125.0);
        mgr.configure(true, "east", None, false, None);

        let first_id = {
            let rt = mgr.runtime.as_ref().unwrap();
            rt.channels[0].lock().unwrap().config.id.clone()
        };
        mgr.set_call_selection(false, Some(first_id.clone()));

        let push_idx = |rt: &Arc<ActiveRuntime>, idx: u32| {
            let mut ch = rt.channels[0].lock().unwrap();
            ch.audio.push_back((
                0,
                Audio {
                    channel: first_id.clone(),
                    epoch: 0,
                    index: idx,
                    pcm: vec![2_000; 320],
                },
            ));
        };

        // Drain idx=0 then idx=2 -> 1 missing frame (40 ms = 1920 @ 48 kHz) must be padded -> 3 * 1920 = 5760
        {
            let rt = mgr.runtime.as_ref().unwrap().clone();
            push_idx(&rt, 0);
            push_idx(&rt, 2);
        }
        let mut out_short_gap = Vec::new();
        assert!(mgr.drain_audio(&mut out_short_gap, 1.0));
        assert_eq!(out_short_gap.len(), 5_760);

        // Drain idx=10 -> gap of 7 frames (> 3) must NOT pad multi-second silence -> 1920 samples
        {
            let rt = mgr.runtime.as_ref().unwrap().clone();
            push_idx(&rt, 10);
        }
        let mut out_long_pause = Vec::new();
        assert!(mgr.drain_audio(&mut out_long_pause, 1.0));
        assert_eq!(out_long_pause.len(), 1_920);
    }

    #[test]
    fn jr_has_in_band_channels_tracks_rf_center_and_drains_48k_audio() {
        let mut mgr = JrPluginManager::new();
        mgr.set_stream_params(240_000.0, 352_603_125.0);
        mgr.configure(true, "east", None, false, None);
        assert!(mgr.has_in_band_channels());

        let first_id = {
            let rt = mgr.runtime.as_ref().expect("active runtime");
            rt.channels[0].lock().unwrap().config.id.clone()
        };
        mgr.set_call_selection(false, Some(first_id.clone()));

        let pcm_8k: Vec<i16> = (0..320)
            .map(|i| (12_000.0 * (2.0 * PI * 1_000.0 * i as f64 / 8_000.0).sin()).round() as i16)
            .collect();
        {
            let rt = mgr.runtime.as_ref().unwrap();
            let mut ch = rt.channels[0].lock().unwrap();
            ch.audio.push_back((
                0,
                Audio {
                    channel: first_id,
                    epoch: 0,
                    index: 0,
                    pcm: pcm_8k,
                },
            ));
        }

        let mut out_48k = Vec::new();
        assert!(mgr.drain_audio(&mut out_48k, 1.0));
        assert_eq!(out_48k.len(), 1920);
        let rms = (out_48k.iter().map(|&s| (s as f64).powi(2)).sum::<f64>()
            / out_48k.len() as f64)
            .sqrt();
        assert!(rms > 3000.0, "expected strong 48 kHz upsampled JR audio, rms={rms}");

        mgr.set_stream_params(240_000.0, 82_500_000.0);
        assert!(mgr.is_running());
        assert!(!mgr.has_in_band_channels());
    }

    #[test]
    fn jr_snapshot_does_not_prune_or_steal_pending_voice_frames() {
        let mut mgr = JrPluginManager::new();
        mgr.set_stream_params(240_000.0, 352_603_125.0);
        mgr.configure(true, "east", None, false, None);

        let first_id = {
            let rt = mgr.runtime.as_ref().expect("active runtime");
            let id = rt.channels[0].lock().unwrap().config.id.clone();
            let mut ch = rt.channels[0].lock().unwrap();
            ch.progress_us = 1_000_000;
            ch.audio.push_back((
                0,
                Audio {
                    channel: id.clone(),
                    epoch: 0,
                    index: 0,
                    pcm: vec![4_000; 320],
                },
            ));
            id
        };

        for _ in 0..5 {
            let _snap = mgr.snapshot();
        }
        {
            let rt = mgr.runtime.as_ref().unwrap();
            let ch = rt.channels[0].lock().unwrap();
            assert_eq!(ch.audio.len(), 1);
            assert!(!ch.monitored);
        }

        mgr.set_call_selection(false, Some(first_id));
        let mut out_48k = Vec::new();
        assert!(mgr.drain_audio(&mut out_48k, 1.0));
        assert_eq!(out_48k.len(), 1920);
        assert_eq!(mgr.runtime.as_ref().unwrap().channels[0].lock().unwrap().audio.len(), 0);
    }

    #[test]
    fn jr_runtime_22_channels_keeps_zero_dropped_blocks_under_realtime_feed() {
        let mgr = JrPluginManager::new();
        let east = mgr.presets.iter().find(|p| p.id == "east").unwrap();
        let rt = ActiveRuntime::start(1, 240_000.0, 352_603_125.0, &east.channels).unwrap();
        let block = vec![
            Complex32 {
                real: 0.05,
                imaginary: -0.04,
            };
            8192
        ];
        // Feed 1.2 seconds of 240 kS/s blocks at realistic USB pacing (34 ms per block)
        for _ in 0..35 {
            rt.feed(&block);
            std::thread::sleep(Duration::from_millis(34));
        }
        std::thread::sleep(Duration::from_millis(80));
        rt.stop();
        assert!(rt.error.lock().unwrap().is_none());
        let dropped: u64 = rt
            .channels
            .iter()
            .map(|c| c.lock().unwrap().dropped_blocks)
            .sum();
        assert_eq!(dropped, 0, "expected zero dropped blocks across 22 channels");
    }

    #[test]
    fn custom_mode_tracks_arbitrary_vhf_channels_at_narrow_and_wideband_rates() {
        let mut mgr = JrPluginManager::new();
        mgr.set_stream_params(240_000.0, 150_150_000.0);
        mgr.set_custom_channels_json(
            r#"[
                {"id":"odk-1","label":"Odakyu V1","frequency_hz":150125000.4,"format":"slotted"},
                {"id":"odk-dup","label":"Duplicate Freq","frequency_hz":150125000.0,"format":"slotted"},
                {"id":"odk-c","label":"Odakyu C","frequency_hz":150187500,"format":"common"},
                {"id":"odk-oob","label":"Out of band","frequency_hz":153000000,"format":"slotted"}
            ]"#,
        )
        .unwrap();
        mgr.configure(true, CUSTOM_PRESET_ID, None, false, Some("odk-1".into()));

        assert!(mgr.is_running());
        assert!(mgr.has_in_band_channels());
        let gen1 = mgr.runtime.as_ref().unwrap().generation;

        let snap = mgr.snapshot();
        assert_eq!(snap.active_preset_id, CUSTOM_PRESET_ID);
        assert_eq!(snap.active_preset_label, "任意周波数");
        assert_eq!(snap.channels.len(), 3, "duplicate frequency must be deduplicated");
        assert_eq!(snap.channels[0].frequency_hz, 150_125_000.0);
        assert_eq!(snap.channels[0].format, "Slotted");
        assert_eq!(snap.channels[1].format, "Common");
        assert!(snap.channels[0].in_band);
        assert!(snap.channels[1].in_band);
        assert!(!snap.channels[2].in_band);
        assert_eq!(snap.selected_channel.as_deref(), Some("odk-1"));

        // Re-applying identical channels (modulo rounding) must NOT restart workers
        mgr.set_custom_channels_json(
            r#"[
                {"id":"odk-1","label":"Odakyu V1","frequency_hz":150125000,"format":"slotted"},
                {"id":"odk-c","label":"Odakyu C","frequency_hz":150187500,"format":"common"},
                {"id":"odk-oob","label":"Out of band","frequency_hz":153000000,"format":"slotted"}
            ]"#,
        )
        .unwrap();
        assert_eq!(mgr.runtime.as_ref().unwrap().generation, gen1);

        // Drain 48 kHz audio from custom channel
        let pcm_8k: Vec<i16> = (0..320)
            .map(|i| (10_000.0 * (2.0 * PI * 1_000.0 * i as f64 / 8_000.0).sin()).round() as i16)
            .collect();
        {
            let rt = mgr.runtime.as_ref().unwrap();
            let mut ch = rt.channels[0].lock().unwrap();
            ch.audio.push_back((
                0,
                Audio {
                    channel: "odk-1".into(),
                    epoch: 0,
                    index: 0,
                    pcm: pcm_8k,
                },
            ));
        }
        let mut out_48k = Vec::new();
        assert!(mgr.drain_audio(&mut out_48k, 1.0));
        assert_eq!(out_48k.len(), 1920);

        // Wideband 2.048 MS/s decimates cleanly around nearby custom cluster
        mgr.set_stream_params(2_048_000.0, 150_000_000.0);
        let rt_wb = mgr.runtime.as_ref().unwrap();
        assert_eq!(rt_wb.decim, 8);
        assert!((rt_wb.effective_rate - 256_000.0).abs() < 1.0);
        let zeros = vec![Complex32::default(); 8192];
        rt_wb.feed(&zeros);
        std::thread::sleep(Duration::from_millis(30));
        assert!(rt_wb.error.lock().unwrap().is_none());

        // Switching back to JR East preserves all 22 channels untouched
        mgr.set_stream_params(240_000.0, 352_603_125.0);
        mgr.configure(true, "east", None, true, None);
        let east_snap = mgr.snapshot();
        assert_eq!(east_snap.active_preset_id, "east");
        assert_eq!(east_snap.channels.len(), 22);
    }

    fn locked(id: &str, group: &str, evm: f64) -> LockedChannel {
        LockedChannel {
            id: id.into(),
            group: Some(group.into()),
            evm,
        }
    }

    #[test]
    fn focus_follows_the_received_system_with_hysteresis() {
        assert_eq!(channel_group("D5 音声第1波"), Some("D5"));
        assert_eq!(channel_group("旅客一斉情報"), None);
        let t0 = Instant::now();
        let at = |s: u64| t0 + Duration::from_secs(s);
        let mut a = Acquisition::default();
        a.update(&[locked("x", "D5", 10.0)], false, at(0));
        assert_eq!(a.focus.as_deref(), Some("D5"));
        // Slightly better is not enough; clearly better must last and may not
        // interrupt a call.
        a.update(&[locked("x", "D5", 10.0), locked("y", "D3", 9.0)], false, at(1));
        a.update(&[locked("x", "D5", 10.0), locked("y", "D3", 9.0)], false, at(8));
        assert_eq!(a.focus.as_deref(), Some("D5"));
        a.update(&[locked("x", "D5", 20.0), locked("y", "D3", 9.0)], false, at(9));
        a.update(&[locked("x", "D5", 20.0), locked("y", "D3", 9.0)], true, at(15));
        assert_eq!(a.focus.as_deref(), Some("D5"));
        a.update(&[locked("y", "D3", 9.0)], false, at(16));
        a.update(&[locked("y", "D3", 9.0)], false, at(21));
        assert_eq!(a.focus.as_deref(), Some("D3"));
        a.update(&[], false, at(30));
        assert!(a.seen.is_empty());
    }

    #[test]
    fn auto_acquire_overrides_the_manual_wave_selection_of_a_preset() {
        let mut mgr = JrPluginManager::new();
        mgr.set_stream_params(240_000.0, 352_603_125.0);
        let one = HashSet::from(["352556250".to_string()]);
        mgr.configure(true, "east", Some(one.clone()), true, None);
        assert_eq!(mgr.snapshot().channels.len(), 1);
        mgr.set_auto_acquire(true);
        assert_eq!(mgr.snapshot().channels.len(), 22);
        let generation = mgr.runtime.as_ref().unwrap().generation;
        mgr.set_auto_acquire(true);
        mgr.configure(true, "east", Some(one), true, None);
        assert_eq!(mgr.runtime.as_ref().unwrap().generation, generation);
        assert!(mgr.scanner.is_none());
        mgr.set_auto_acquire(false);
        assert_eq!(mgr.snapshot().channels.len(), 1);
    }

    /// Feeds at real-time pace while polling like the app does.
    fn play(mgr: &mut JrPluginManager, iq: &[Complex32], rate: f64) {
        for block in iq.chunks((rate * 0.04) as usize) {
            if let Some(rt) = mgr.runtime_arc() {
                rt.feed(block);
            }
            if let Some(s) = mgr.scanner_arc() {
                s.feed(block);
            }
            mgr.tick();
            thread::sleep(Duration::from_millis(40));
        }
    }

    #[test]
    fn scans_adopts_and_records_a_private_railway_call_end_to_end() {
        use crate::band_scan::test_signal::{add_pi4dqpsk, noise, voice_bits};
        let (rate, center) = (240_000.0, 150_100_000.0);
        let dir = std::env::temp_dir().join(format!("vfodroid-auto-{}", std::process::id()));
        std::fs::create_dir(&dir).unwrap();

        let mut mgr = JrPluginManager::new();
        mgr.set_stream_params(rate, center);
        mgr.set_auto_acquire(true);
        mgr.set_auto_record(
            Some(dir.clone()),
            OutputOptions::default(),
            Duration::from_secs(1),
        );
        mgr.configure(true, CUSTOM_PRESET_ID, None, true, None);
        assert!(mgr.runtime.is_none(), "nothing registered yet");
        assert!(!mgr.has_in_band_channels(), "analog must stay audible");

        let mut iq = noise((rate * 5.0) as usize, 0.002);
        add_pi4dqpsk(&mut iq, &voice_bits(125), rate, 25_000.0, 0.05);
        play(&mut mgr, &iq, rate);

        let snap = mgr.snapshot();
        assert_eq!(snap.channels.len(), 1);
        let ch = &snap.channels[0];
        assert_eq!((ch.frequency_hz, ch.auto), (150_125_000.0, true));
        assert!(ch.voice_frames > 50, "voice frames: {}", ch.voice_frames);
        assert_eq!(snap.selected_channel.as_deref(), Some("auto-150125000"));
        assert_eq!((snap.recording.state.as_str(), snap.recording.auto), ("recording", true));
        assert!(mgr.has_in_band_channels());

        // Silence: the session closes by itself and analog audio returns.
        play(&mut mgr, &noise((rate * 4.5) as usize, 0.002), rate);
        let snap = mgr.snapshot();
        assert_eq!(snap.recording.state, "armed");
        assert_eq!(snap.auto_recorded.len(), 1);
        assert!(PathBuf::from(&snap.auto_recorded[0])
            .join("150125000Hz-000001.wav")
            .is_file());
        assert!(!mgr.has_in_band_channels());

        // Manual recording takes over and auto recording is armed again after.
        let manual = mgr.start_recording(dir.clone(), OutputOptions::default()).unwrap();
        assert!(!manual.auto);
        mgr.stop_recording();
        let rec = mgr.snapshot().recording;
        assert_eq!((rec.state.as_str(), rec.auto), ("armed", true));

        // Registering the found frequency replaces the automatic entry.
        mgr.set_custom_channels_json(
            r#"[{"id":"mine","label":"Mine","frequency_hz":150125000}]"#,
        )
        .unwrap();
        let ids: Vec<_> = mgr.snapshot().channels.into_iter().map(|c| c.id).collect();
        assert_eq!(ids, ["mine"]);
        drop(mgr);
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
