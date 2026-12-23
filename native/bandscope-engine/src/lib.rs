mod demod;
mod iq_recorder;
mod band_scan;
mod jr_plugin;
mod sources;
mod spectrum;
#[cfg(windows)]
mod windows_host;

use demod::{DemodMode, GeneralDemodulator};
use iq_recorder::IqRecorder;
use jni::objects::{JByteArray, JClass, JFloatArray, JShortArray, JString};
use jni::sys::{jboolean, jdouble, jfloat, jint, jlong, jstring};
use jni::JNIEnv;
use jr_conventional_dsp::Complex32;
use jr_plugin::{ActiveRuntime, JrAudioDrainer, JrPluginManager};
use receiver_core::recording::OutputOptions;
use sources::{IqFileSource, RtlTcpLiveCommands, RtlTcpParams, RtlTcpSource, SimulatorSource};
use spectrum::{SpectrumAnalyzer, WindowKind};
use std::collections::VecDeque;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

const MAX_AUDIO_RING: usize = 96_000; // 2.0 sec @ 48 kHz

struct StreamState {
    source_kind: i32,
    sample_rate: f64,
    center_hz: f64,
    running: bool,
    progress: f64,
    error: Option<String>,
}

struct EngineCore {
    stream: StreamState,
    analyzer: SpectrumAnalyzer,
    demod: GeneralDemodulator,
    iq_recorder: IqRecorder,
    vfo_offset_hz: f64,
    demod_mode: DemodMode,
    channel_dbfs: f32,
    squelch_open: bool,
}

struct EngineShared {
    core: Mutex<EngineCore>,
    jr: Mutex<JrPluginManager>,
    jr_audio: Mutex<JrAudioDrainer>,
    audio_out: Mutex<VecDeque<i16>>,
    cu8_scratch: Mutex<Vec<Complex32>>,
    tcp_cmds: Mutex<RtlTcpLiveCommands>,
    jr_audio_priority: AtomicBool,
    jr_has_in_band: AtomicBool,
    jr_squelch_open: AtomicBool,
    audio_gain_bits: AtomicU32,
}

impl EngineShared {
    fn new() -> Self {
        let mut analyzer = SpectrumAnalyzer::new(2048);
        analyzer.set_sample_rate(240_000.0);
        let mut jr = JrPluginManager::new();
        jr.set_stream_params(240_000.0, 352_603_125.0);
        let jr_has_in_band = jr.has_in_band_channels();
        Self {
            core: Mutex::new(EngineCore {
                stream: StreamState {
                    source_kind: 3, // Simulator default until started
                    sample_rate: 240_000.0,
                    center_hz: 352_603_125.0,
                    running: false,
                    progress: 0.0,
                    error: None,
                },
                analyzer,
                demod: GeneralDemodulator::new(240_000.0),
                iq_recorder: IqRecorder::new(),
                vfo_offset_hz: 0.0,
                demod_mode: DemodMode::Nfm,
                channel_dbfs: -90.0,
                squelch_open: false,
            }),
            jr: Mutex::new(jr),
            jr_audio: Mutex::new(JrAudioDrainer::new()),
            audio_out: Mutex::new(VecDeque::with_capacity(MAX_AUDIO_RING)),
            cu8_scratch: Mutex::new(Vec::with_capacity(16384)),
            tcp_cmds: Mutex::new(RtlTcpLiveCommands::default()),
            jr_audio_priority: AtomicBool::new(true),
            jr_has_in_band: AtomicBool::new(jr_has_in_band),
            jr_squelch_open: AtomicBool::new(false),
            audio_gain_bits: AtomicU32::new(1.0f32.to_bits()),
        }
    }

    #[inline]
    fn jr_owns_audio(&self) -> bool {
        self.jr_audio_priority.load(Ordering::Relaxed)
            && self.jr_has_in_band.load(Ordering::Relaxed)
    }

    #[inline]
    fn sync_jr_in_band_flag(&self, has_in_band: bool) {
        self.jr_has_in_band.store(has_in_band, Ordering::Relaxed);
    }

    fn push_audio(&self, samples: &[i16]) {
        if samples.is_empty() {
            return;
        }
        let mut ring = self.audio_out.lock().unwrap();
        let overflow = ring.len().saturating_add(samples.len()).saturating_sub(MAX_AUDIO_RING);
        if overflow > 0 {
            let drop_n = overflow.min(ring.len());
            ring.drain(..drop_n);
        }
        ring.extend(samples.iter().copied());
    }

    fn drain_jr_into_audio_ring(&self) {
        let params = self.jr.lock().unwrap().drain_params();
        let Some((rt, auto_select, pinned)) = params else {
            self.jr_squelch_open.store(false, Ordering::Relaxed);
            return;
        };
        let gain = f32::from_bits(self.audio_gain_bits.load(Ordering::Relaxed));
        let mut jr_pcm = Vec::new();
        let active = {
            let mut drainer = self.jr_audio.lock().unwrap();
            jr_plugin::drain_runtime_audio(
                &rt,
                auto_select,
                pinned.as_ref(),
                &mut drainer,
                &mut jr_pcm,
                gain,
            )
        };
        self.jr_squelch_open
            .store(active || !jr_pcm.is_empty(), Ordering::Relaxed);
        if !jr_pcm.is_empty() {
            self.push_audio(&jr_pcm);
        }
    }

    fn process_iq_block(&self, iq: &[Complex32]) {
        if iq.is_empty() {
            return;
        }
        let (jr_rt, scanner): (Option<Arc<ActiveRuntime>>, _) = {
            let jr = self.jr.lock().unwrap();
            (jr.runtime_arc(), jr.scanner_arc())
        };
        if let Some(ref rt) = jr_rt {
            rt.feed(iq);
        }
        if let Some(scanner) = scanner {
            scanner.feed(iq);
        }

        let jr_owns = self.jr_owns_audio();
        let mut gen_pcm = Vec::new();
        {
            let mut c = self.core.lock().unwrap();
            c.analyzer.push_iq(iq);
            c.iq_recorder.push_iq(iq);
            if jr_owns {
                c.channel_dbfs = estimate_dbfs_fast(iq);
            } else if c.demod_mode != DemodMode::RawOff {
                c.demod.process(iq, &mut gen_pcm);
                c.channel_dbfs = c.demod.channel_dbfs;
                c.squelch_open = c.demod.squelch_open;
            }
        }

        if jr_owns {
            self.drain_jr_into_audio_ring();
        } else if !gen_pcm.is_empty() {
            self.push_audio(&gen_pcm);
        }
    }
}

struct EngineHandle {
    shared: Arc<EngineShared>,
    worker_stop: Arc<AtomicBool>,
    worker_thread: Option<JoinHandle<()>>,
}

impl EngineHandle {
    fn new() -> Self {
        Self {
            shared: Arc::new(EngineShared::new()),
            worker_stop: Arc::new(AtomicBool::new(false)),
            worker_thread: None,
        }
    }

    fn stop_internal_source(&mut self) {
        self.worker_stop.store(true, Ordering::Relaxed);
        if let Some(h) = self.worker_thread.take() {
            let _ = h.join();
        }
        self.worker_stop.store(false, Ordering::Relaxed);
        {
            let mut c = self.shared.core.lock().unwrap();
            c.stream.running = false;
            c.stream.progress = 0.0;
        }
        self.shared.audio_out.lock().unwrap().clear();
        self.shared.jr_audio.lock().unwrap().reset();
        self.shared.jr_squelch_open.store(false, Ordering::Relaxed);
    }

    fn feed_cu8_bytes(&self, bytes: &[u8]) {
        let count = bytes.len() / 2;
        if count == 0 {
            return;
        }
        let mut iq = std::mem::take(&mut *self.shared.cu8_scratch.lock().unwrap());
        iq.clear();
        iq.reserve(count);
        for pair in bytes[..count * 2].chunks_exact(2) {
            iq.push(Complex32 {
                real: (pair[0] as f32 - 127.5) / 128.0,
                imaginary: (pair[1] as f32 - 127.5) / 128.0,
            });
        }
        self.shared.process_iq_block(&iq);
        *self.shared.cu8_scratch.lock().unwrap() = iq;
    }

    #[cfg(test)]
    fn feed_complex_block(&self, iq: &[Complex32]) {
        self.shared.process_iq_block(iq);
    }
}

impl Drop for EngineHandle {
    fn drop(&mut self) {
        self.stop_internal_source();
    }
}

fn estimate_dbfs_fast(iq: &[Complex32]) -> f32 {
    if iq.is_empty() {
        return -120.0;
    }
    let mut sum = 0.0f64;
    let mut n = 0usize;
    for s in iq.iter().step_by(4) {
        sum += (s.real as f64) * (s.real as f64) + (s.imaginary as f64) * (s.imaginary as f64);
        n += 1;
    }
    let avg = (sum / n.max(1) as f64).max(1e-12);
    (10.0 * avg.log10()) as f32
}

fn jstr(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(|v| v.into()).unwrap_or_default()
}

fn to_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s)
        .map(|v| v.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeCreate(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    let res = std::panic::catch_unwind(|| {
        let handle = Box::new(EngineHandle::new());
        Box::into_raw(handle) as jlong
    });
    res.unwrap_or(0)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeDestroy(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
) {
    if ptr != 0 {
        let _ = std::panic::catch_unwind(|| unsafe {
            drop(Box::from_raw(ptr as *mut EngineHandle));
        });
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeConfigureSpectrum(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    fft_size: jint,
    window_kind: jint,
    averaging: jfloat,
    peak_hold: jboolean,
    dc_remove: jboolean,
) {
    if ptr == 0 {
        return;
    }
    let _ = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let mut c = h.shared.core.lock().unwrap();
        c.analyzer.configure(
            fft_size.max(512) as usize,
            WindowKind::from_i32(window_kind),
            averaging,
            peak_hold != 0,
            dc_remove != 0,
        );
    });
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeResetPeakHold(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
) {
    if ptr == 0 {
        return;
    }
    let _ = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        h.shared.core.lock().unwrap().analyzer.reset_peak_hold();
    });
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeConfigureDemod(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    vfo_offset_hz: jdouble,
    mode: jint,
    bandwidth_hz: jdouble,
    squelch_db: jfloat,
    deemphasis_us: jint,
    audio_gain: jfloat,
    jr_audio_priority: jboolean,
) {
    if ptr == 0 {
        return;
    }
    let _ = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let gain = audio_gain.max(0.0);
        h.shared.audio_gain_bits.store(gain.to_bits(), Ordering::Relaxed);
        h.shared
            .jr_audio_priority
            .store(jr_audio_priority != 0, Ordering::Relaxed);
        let mut c = h.shared.core.lock().unwrap();
        let sr = c.stream.sample_rate;
        let dm = DemodMode::from_i32(mode);
        c.vfo_offset_hz = vfo_offset_hz;
        c.demod_mode = dm;
        c.demod.configure(
            sr,
            vfo_offset_hz,
            dm,
            bandwidth_hz,
            squelch_db,
            deemphasis_us.max(0) as u32,
            gain,
        );
    });
}

fn set_stream_running(shared: &EngineShared, source_kind: i32, sr: f64, center_hz: f64) {
    {
        let mut c = shared.core.lock().unwrap();
        c.stream.source_kind = source_kind;
        c.stream.sample_rate = sr;
        c.stream.center_hz = center_hz;
        c.stream.running = true;
        c.stream.error = None;
        c.stream.progress = 0.0;
        c.analyzer.set_sample_rate(sr);
        c.demod.set_sample_rate(sr);
    }
    let has_in_band = {
        let mut jr = shared.jr.lock().unwrap();
        jr.set_stream_params(sr, center_hz);
        jr.has_in_band_channels()
    };
    shared.sync_jr_in_band_flag(has_in_band);
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeStartExternalUsb(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    sample_rate: jdouble,
    center_hz: jdouble,
) {
    if ptr == 0 {
        return;
    }
    let _ = std::panic::catch_unwind(|| {
        let h = unsafe { &mut *(ptr as *mut EngineHandle) };
        h.stop_internal_source();
        let sr = sample_rate.clamp(48_000.0, 3_200_000.0);
        set_stream_running(&h.shared, 0, sr, center_hz);
    });
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeUpdateStreamCenter(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    sample_rate: jdouble,
    center_hz: jdouble,
) {
    if ptr == 0 {
        return;
    }
    let _ = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let sr = sample_rate.clamp(48_000.0, 3_200_000.0);
        let (rate_changed, center_changed) = {
            let mut c = h.shared.core.lock().unwrap();
            let rc = (c.stream.sample_rate - sr).abs() > 1.0;
            let cc = (c.stream.center_hz - center_hz).abs() > 1.0;
            c.stream.sample_rate = sr;
            c.stream.center_hz = center_hz;
            if rc {
                c.analyzer.set_sample_rate(sr);
                c.demod.set_sample_rate(sr);
            }
            (rc, cc)
        };
        if rate_changed || center_changed {
            let mut cmds = h.shared.tcp_cmds.lock().unwrap();
            if center_changed {
                cmds.pending_center_hz = Some(center_hz.round().clamp(1.0, u32::MAX as f64) as u32);
            }
            if rate_changed {
                cmds.pending_sample_rate =
                    Some(sample_rate.round().clamp(225_001.0, 3_200_000.0) as u32);
            }
        }
        let has_in_band = {
            let mut jr = h.shared.jr.lock().unwrap();
            jr.set_stream_params(sr, center_hz);
            jr.has_in_band_channels()
        };
        h.shared.sync_jr_in_band_flag(has_in_band);
    });
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeUpdateRtlTcpRfParams(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    gain_db: jdouble,
    ppm: jint,
    direct_sampling: jint,
    offset_tuning: jboolean,
    bias_tee: jboolean,
) {
    if ptr == 0 {
        return;
    }
    let _ = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let mut cmds = h.shared.tcp_cmds.lock().unwrap();
        cmds.pending_gain_db = Some(if gain_db.is_nan() || gain_db < -20.0 {
            None
        } else {
            Some(gain_db)
        });
        cmds.pending_ppm = Some(ppm);
        cmds.pending_direct_sampling = Some(direct_sampling.clamp(0, 2) as u8);
        cmds.pending_offset_tuning = Some(offset_tuning != 0);
        cmds.pending_bias_tee = Some(bias_tee != 0);
    });
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeFeedCu8(
    env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    data: JByteArray,
    length: jint,
) {
    if ptr == 0 || length <= 1 {
        return;
    }
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let byte_len = (length as usize) & !1;
        let mut raw = vec![0i8; byte_len];
        if env.get_byte_array_region(&data, 0, &mut raw).is_err() {
            return;
        }
        let u8_slice: &[u8] =
            unsafe { std::slice::from_raw_parts(raw.as_ptr() as *const u8, byte_len) };
        h.feed_cu8_bytes(u8_slice);
    }));
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeNotifyDiscontinuity(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
) {
    if ptr == 0 {
        return;
    }
    let _ = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let (rt, scanner) = {
            let jr = h.shared.jr.lock().unwrap();
            (jr.runtime_arc(), jr.scanner_arc())
        };
        if let Some(rt) = rt {
            rt.note_discontinuity();
        }
        if let Some(scanner) = scanner {
            scanner.note_discontinuity();
        }
    });
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeStartRtlTcp(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    host: JString,
    port: jint,
    sample_rate: jint,
    center_hz: jlong,
    gain_db: jdouble,
    ppm: jint,
    direct_sampling: jint,
    offset_tuning: jboolean,
    bias_tee: jboolean,
) -> jstring {
    if ptr == 0 {
        return to_jstring(&mut env, "Engine handle is null");
    }
    let host_str = jstr(&mut env, &host);
    let res = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| -> Result<(), String> {
        let h = unsafe { &mut *(ptr as *mut EngineHandle) };
        h.stop_internal_source();

        let sr = (sample_rate as u32).clamp(225_001, 3_200_000);
        let chz = (center_hz as u64).clamp(100_000, u32::MAX as u64) as u32;
        let params = RtlTcpParams {
            host: host_str,
            port: (port as u16).max(1),
            sample_rate: sr,
            center_hz: chz,
            gain_db: if gain_db.is_nan() || gain_db < -20.0 {
                None
            } else {
                Some(gain_db)
            },
            ppm,
            direct_sampling: direct_sampling.clamp(0, 2) as u8,
            offset_tuning: offset_tuning != 0,
            bias_tee: bias_tee != 0,
        };

        set_stream_running(&h.shared, 1, sr as f64, chz as f64);

        let shared = h.shared.clone();
        let stop = h.worker_stop.clone();

        let th = thread::Builder::new()
            .name("bs-rtltcp".into())
            .spawn(move || {
                let mut src = match RtlTcpSource::open(&params, &stop) {
                    Ok(s) => s,
                    Err(e) => {
                        let mut c = shared.core.lock().unwrap();
                        c.stream.running = false;
                        c.stream.error = Some(e);
                        return;
                    }
                };
                let block_len = ((params.sample_rate as f64 * 0.04).round() as usize).clamp(1024, 32768);
                let mut buf = vec![Complex32::default(); block_len];
                while !stop.load(Ordering::Relaxed) {
                    let pending = {
                        let mut guard = shared.tcp_cmds.lock().unwrap();
                        std::mem::take(&mut *guard)
                    };
                    if let Err(e) = src.flush_taken_commands(pending) {
                        let mut c = shared.core.lock().unwrap();
                        c.stream.running = false;
                        c.stream.error = Some(e);
                        break;
                    }
                    match src.read(&mut buf) {
                        Ok(None) => continue,
                        Ok(Some(n)) => shared.process_iq_block(&buf[..n]),
                        Err(e) => {
                            let mut c = shared.core.lock().unwrap();
                            c.stream.running = false;
                            c.stream.error = Some(e);
                            break;
                        }
                    }
                }
            })
            .map_err(|e| e.to_string())?;
        h.worker_thread = Some(th);
        Ok(())
    }));

    match res {
        Ok(Ok(())) => to_jstring(&mut env, ""),
        Ok(Err(e)) => to_jstring(&mut env, &e),
        Err(_) => to_jstring(&mut env, "RTL-TCP start panicked"),
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeStartIqFile(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    path: JString,
    fallback_rate: jdouble,
    center_hz: jdouble,
    loop_file: jboolean,
) -> jstring {
    if ptr == 0 {
        return to_jstring(&mut env, "Engine handle is null");
    }
    let path_str = jstr(&mut env, &path);
    let res = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| -> Result<(), String> {
        let h = unsafe { &mut *(ptr as *mut EngineHandle) };
        h.stop_internal_source();

        let (mut src, rate) =
            IqFileSource::open(PathBuf::from(&path_str), fallback_rate, loop_file != 0)?;

        set_stream_running(&h.shared, 2, rate, center_hz);

        let shared = h.shared.clone();
        let stop = h.worker_stop.clone();
        let th = thread::Builder::new()
            .name("bs-iqfile".into())
            .spawn(move || {
                let block_len = ((rate * 0.035).round() as usize).clamp(1024, 32768);
                let mut buf = vec![Complex32::default(); block_len];
                let start = Instant::now();
                let mut total_samples = 0u64;
                while !stop.load(Ordering::Relaxed) {
                    match src.read(&mut buf) {
                        Ok((0, _)) => {
                            let mut c = shared.core.lock().unwrap();
                            c.stream.running = false;
                            c.stream.progress = 1.0;
                            break;
                        }
                        Ok((n, prog)) => {
                            total_samples += n as u64;
                            {
                                let mut c = shared.core.lock().unwrap();
                                c.stream.progress = prog;
                            }
                            shared.process_iq_block(&buf[..n]);
                            let target = Duration::from_secs_f64(total_samples as f64 / rate);
                            while !stop.load(Ordering::Relaxed) && start.elapsed() < target {
                                thread::sleep(
                                    (target - start.elapsed().min(target))
                                        .min(Duration::from_millis(15)),
                                );
                            }
                        }
                        Err(e) => {
                            let mut c = shared.core.lock().unwrap();
                            c.stream.running = false;
                            c.stream.error = Some(e);
                            break;
                        }
                    }
                }
            })
            .map_err(|e| e.to_string())?;
        h.worker_thread = Some(th);
        Ok(())
    }));
    match res {
        Ok(Ok(())) => to_jstring(&mut env, ""),
        Ok(Err(e)) => to_jstring(&mut env, &e),
        Err(_) => to_jstring(&mut env, "IQ file start panicked"),
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeStartSimulator(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    sample_rate: jdouble,
    center_hz: jdouble,
) {
    if ptr == 0 {
        return;
    }
    let _ = std::panic::catch_unwind(|| {
        let h = unsafe { &mut *(ptr as *mut EngineHandle) };
        h.stop_internal_source();
        let sr = sample_rate.clamp(48_000.0, 2_400_000.0);
        set_stream_running(&h.shared, 3, sr, center_hz);
        let shared = h.shared.clone();
        let stop = h.worker_stop.clone();
        let th = thread::Builder::new()
            .name("bs-sim".into())
            .spawn(move || {
                let mut sim = SimulatorSource::new();
                let mut buf = Vec::new();
                let mut next_tick = Instant::now();
                while !stop.load(Ordering::Relaxed) {
                    let (rate, center) = {
                        let c = shared.core.lock().unwrap();
                        (c.stream.sample_rate, c.stream.center_hz)
                    };
                    let n = ((rate * 0.03).round() as usize).clamp(1024, 32768);
                    buf.resize(n, Complex32::default());
                    sim.fill(&mut buf, rate, center);
                    shared.process_iq_block(&buf);

                    next_tick += Duration::from_secs_f64(n as f64 / rate);
                    let now = Instant::now();
                    if next_tick > now {
                        thread::sleep((next_tick - now).min(Duration::from_millis(40)));
                    } else if now.duration_since(next_tick) > Duration::from_millis(200) {
                        next_tick = now;
                    }
                }
            })
            .ok();
        h.worker_thread = th;
    });
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeStopSource(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
) {
    if ptr == 0 {
        return;
    }
    let _ = std::panic::catch_unwind(|| {
        let h = unsafe { &mut *(ptr as *mut EngineHandle) };
        h.stop_internal_source();
    });
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeReadSpectrum(
    env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    live_out: JFloatArray,
    peak_out: JFloatArray,
    bins: jint,
    view_start: jfloat,
    view_end: jfloat,
) -> jint {
    if ptr == 0 || bins <= 0 {
        return 0;
    }
    let res = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let count = bins as usize;
        let mut live = vec![-120.0f32; count];
        let mut peak = vec![-120.0f32; count];
        {
            let c = h.shared.core.lock().unwrap();
            c.analyzer
                .read_resampled(&mut live, &mut peak, view_start, view_end);
        }
        let _ = env.set_float_array_region(&live_out, 0, &live);
        let _ = env.set_float_array_region(&peak_out, 0, &peak);
        count as jint
    }));
    res.unwrap_or(0)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeReadAudio(
    env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    pcm_out: JShortArray,
    max_samples: jint,
) -> jint {
    if ptr == 0 || max_samples <= 0 {
        return 0;
    }
    let res = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        if h.shared.jr_owns_audio() {
            h.shared.drain_jr_into_audio_ring();
        }
        let mut drained = Vec::with_capacity(max_samples as usize);
        {
            let mut ring = h.shared.audio_out.lock().unwrap();
            let take_n = (max_samples as usize).min(ring.len());
            for _ in 0..take_n {
                if let Some(s) = ring.pop_front() {
                    drained.push(s);
                }
            }
        }
        if !drained.is_empty() {
            let _ = env.set_short_array_region(&pcm_out, 0, &drained);
        }
        drained.len() as jint
    }));
    res.unwrap_or(0)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeGetStreamTelemetryJson(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
) -> jstring {
    if ptr == 0 {
        return to_jstring(&mut env, "{}");
    }
    let json = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let jr_owns = h.shared.jr_owns_audio();
        let (running, source_kind, sample_rate, center_hz, progress, error, channel_dbfs, demod_squelch, iq_rec) = {
            let c = h.shared.core.lock().unwrap();
            (
                c.stream.running,
                c.stream.source_kind,
                c.stream.sample_rate,
                c.stream.center_hz,
                c.stream.progress,
                c.stream.error.clone(),
                c.channel_dbfs,
                c.squelch_open,
                c.iq_recorder.status(),
            )
        };
        let squelch_open = if jr_owns {
            h.shared.jr_squelch_open.load(Ordering::Relaxed)
        } else {
            demod_squelch
        };
        serde_json::json!({
            "running": running,
            "source_kind": source_kind,
            "sample_rate": sample_rate,
            "center_hz": center_hz,
            "progress": progress,
            "error": error,
            "channel_dbfs": channel_dbfs,
            "squelch_open": squelch_open,
            "iq_recording": iq_rec.recording,
            "iq_rec_seconds": iq_rec.duration_sec,
            "iq_rec_bytes": iq_rec.bytes,
            "iq_rec_dropped": iq_rec.dropped_blocks,
        })
        .to_string()
    })
    .unwrap_or_else(|_| "{}".into());
    to_jstring(&mut env, &json)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeGetJrPresetsJson(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
) -> jstring {
    if ptr == 0 {
        return to_jstring(&mut env, "[]");
    }
    let json = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        h.shared.jr.lock().unwrap().presets_json()
    })
    .unwrap_or_else(|_| "[]".into());
    to_jstring(&mut env, &json)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeLoadJrExternalPresetsJson(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    json_text: JString,
) -> jstring {
    if ptr == 0 {
        return to_jstring(&mut env, "{\"ok\":false,\"error\":\"null\"}");
    }
    let txt = jstr(&mut env, &json_text);
    let out = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let (res, has_in_band) = {
            let mut jr = h.shared.jr.lock().unwrap();
            let r = jr.load_external_presets(&txt);
            let ib = jr.has_in_band_channels();
            (r, ib)
        };
        h.shared.sync_jr_in_band_flag(has_in_band);
        match res {
            Ok(catalog) => serde_json::json!({ "ok": true, "presets_json": catalog }).to_string(),
            Err(e) => serde_json::json!({ "ok": false, "error": e }).to_string(),
        }
    })
    .unwrap_or_else(|_| "{\"ok\":false,\"error\":\"panic\"}".into());
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeResetJrPresets(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
) -> jstring {
    if ptr == 0 {
        return to_jstring(&mut env, "[]");
    }
    let out = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let (res, has_in_band) = {
            let mut jr = h.shared.jr.lock().unwrap();
            let r = jr.reset_builtin_presets().unwrap_or_else(|_| "[]".into());
            let ib = jr.has_in_band_channels();
            (r, ib)
        };
        h.shared.sync_jr_in_band_flag(has_in_band);
        res
    })
    .unwrap_or_else(|_| "[]".into());
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeSetJrCustomChannelsJson(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    channels_json: JString,
) {
    if ptr == 0 {
        return;
    }
    let txt = jstr(&mut env, &channels_json);
    let _ = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let has_in_band = {
            let mut jr = h.shared.jr.lock().unwrap();
            let _ = jr.set_custom_channels_json(&txt);
            jr.has_in_band_channels()
        };
        h.shared.sync_jr_in_band_flag(has_in_band);
    });
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeSetJrConfig(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    enabled: jboolean,
    preset_id: JString,
    enabled_channels_csv: JString,
    auto_select_call: jboolean,
    pinned_channel: JString,
) {
    if ptr == 0 {
        return;
    }
    let pid = jstr(&mut env, &preset_id);
    let csv = jstr(&mut env, &enabled_channels_csv);
    let pin = jstr(&mut env, &pinned_channel);
    let _ = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let ids = if csv.is_empty() {
            None
        } else {
            Some(
                csv.split(',')
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(String::from)
                    .collect(),
            )
        };
        let has_in_band = {
            let mut jr = h.shared.jr.lock().unwrap();
            jr.configure(
                enabled != 0,
                &pid,
                ids,
                auto_select_call != 0,
                if pin.is_empty() { None } else { Some(pin) },
            );
            jr.has_in_band_channels()
        };
        h.shared.sync_jr_in_band_flag(has_in_band);
    });
}

/// An empty `record_dir` turns voice-triggered recording off.
#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeSetJrAutoMode(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    auto_acquire: jboolean,
    record_dir: JString,
    raw_frames: jboolean,
    data_messages: jboolean,
    hang_seconds: jint,
) {
    if ptr == 0 {
        return;
    }
    let dir = jstr(&mut env, &record_dir);
    let _ = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let has_in_band = {
            let mut jr = h.shared.jr.lock().unwrap();
            jr.set_auto_acquire(auto_acquire != 0);
            jr.set_auto_record(
                (!dir.is_empty()).then(|| PathBuf::from(&dir)),
                OutputOptions {
                    audio: true,
                    raw_frames: raw_frames != 0,
                    data_messages: data_messages != 0,
                },
                Duration::from_secs(hang_seconds.clamp(1, 120) as u64),
            );
            jr.has_in_band_channels()
        };
        h.shared.sync_jr_in_band_flag(has_in_band);
    });
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativePollJrSnapshotJson(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
) -> jstring {
    if ptr == 0 {
        return to_jstring(&mut env, "{}");
    }
    let json = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let (params, has_in_band) = {
            let mut jr = h.shared.jr.lock().unwrap();
            jr.tick();
            (jr.snapshot_params(), jr.has_in_band_channels())
        };
        h.shared.sync_jr_in_band_flag(has_in_band);
        let snap = params.build();
        serde_json::to_string(&snap).unwrap_or_else(|_| "{}".into())
    })
    .unwrap_or_else(|_| "{}".into());
    to_jstring(&mut env, &json)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeStartJrRecording(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    dir_path: JString,
    audio: jboolean,
    raw_frames: jboolean,
    data_messages: jboolean,
) -> jstring {
    if ptr == 0 {
        return to_jstring(&mut env, "{\"ok\":false}");
    }
    let dir = jstr(&mut env, &dir_path);
    let out = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let mut jr = h.shared.jr.lock().unwrap();
        let opts = OutputOptions {
            audio: audio != 0,
            raw_frames: raw_frames != 0,
            data_messages: data_messages != 0,
        };
        match jr.start_recording(PathBuf::from(dir), opts) {
            Ok(status) => serde_json::json!({ "ok": true, "recording": status }).to_string(),
            Err(e) => serde_json::json!({ "ok": false, "error": e }).to_string(),
        }
    })
    .unwrap_or_else(|_| "{\"ok\":false}".into());
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeStopJrRecording(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
) -> jstring {
    if ptr == 0 {
        return to_jstring(&mut env, "{}");
    }
    let out = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let status = h.shared.jr.lock().unwrap().stop_recording();
        serde_json::to_string(&status).unwrap_or_else(|_| "{}".into())
    })
    .unwrap_or_else(|_| "{}".into());
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeStartIqRecording(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    dir_path: JString,
    center_hz: jdouble,
    sample_rate: jdouble,
) -> jstring {
    if ptr == 0 {
        return to_jstring(&mut env, "{\"ok\":false}");
    }
    let dir = jstr(&mut env, &dir_path);
    let out = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let mut c = h.shared.core.lock().unwrap();
        match c
            .iq_recorder
            .start(PathBuf::from(dir), center_hz, sample_rate)
        {
            Ok(status) => serde_json::json!({ "ok": true, "recording": status }).to_string(),
            Err(e) => serde_json::json!({ "ok": false, "error": e }).to_string(),
        }
    })
    .unwrap_or_else(|_| "{\"ok\":false}".into());
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_bandscope_sdr_nativebridge_SdrNativeEngine_nativeStopIqRecording(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
) -> jstring {
    if ptr == 0 {
        return to_jstring(&mut env, "{}");
    }
    let out = std::panic::catch_unwind(|| {
        let h = unsafe { &*(ptr as *const EngineHandle) };
        let status = h.shared.core.lock().unwrap().iq_recorder.stop();
        serde_json::to_string(&status).unwrap_or_else(|_| "{}".into())
    })
    .unwrap_or_else(|_| "{}".into());
    to_jstring(&mut env, &out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn simulator_populates_spectrum_around_jr_east_band() {
        let handle = EngineHandle::new();
        {
            let mut c = handle.shared.core.lock().unwrap();
            c.analyzer.configure(2048, WindowKind::BlackmanHarris, 0.8, true, true);
        }
        let mut sim = SimulatorSource::new();
        let mut iq = vec![Complex32::default(); 8192];
        sim.fill(&mut iq, 240_000.0, 352_603_125.0);
        handle.feed_complex_block(&iq);
        let mut live = vec![0.0f32; 512];
        let mut peak = vec![0.0f32; 512];
        handle
            .shared
            .core
            .lock()
            .unwrap()
            .analyzer
            .read_resampled(&mut live, &mut peak, 0.0, 1.0);
        let max_db = live.iter().copied().fold(-130.0f32, f32::max);
        let min_db = live.iter().copied().fold(0.0f32, f32::min);
        assert!(max_db - min_db > 15.0, "expected clear JR-D comb peaks over noise: min={min_db}, max={max_db}");
    }

    #[test]
    fn jr_audio_priority_blocks_nfm_static_leak() {
        let handle = EngineHandle::new();
        handle.shared.jr_audio_priority.store(true, Ordering::Relaxed);
        {
            let mut c = handle.shared.core.lock().unwrap();
            c.demod_mode = DemodMode::Nfm;
            c.demod.configure(240_000.0, 0.0, DemodMode::Nfm, 12_500.0, -120.0, 50, 1.0);
        }
        let has_in_band = {
            let mut jr = handle.shared.jr.lock().unwrap();
            jr.configure(true, "east", None, true, None);
            assert!(jr.is_running());
            jr.has_in_band_channels()
        };
        handle.shared.sync_jr_in_band_flag(has_in_band);
        assert!(has_in_band);

        // Feed wideband noise IQ that would produce loud NFM static if general demod leaked
        let mut iq = Vec::with_capacity(8192);
        let mut state: u32 = 0x12345678;
        for _ in 0..8192 {
            state = state.wrapping_mul(1664525).wrapping_add(1013904223);
            let r = ((state >> 16) as i16) as f32 / 32768.0 * 0.2;
            state = state.wrapping_mul(1664525).wrapping_add(1013904223);
            let i = ((state >> 16) as i16) as f32 / 32768.0 * 0.2;
            iq.push(Complex32 { real: r, imaginary: i });
        }
        for _ in 0..4 {
            handle.feed_complex_block(&iq);
        }
        std::thread::sleep(Duration::from_millis(40));
        handle.feed_complex_block(&iq);

        let ring = handle.shared.audio_out.lock().unwrap();
        assert!(
            ring.is_empty(),
            "NFM static leaked into audio_out while jr_audio_priority is active ({} samples)",
            ring.len()
        );
    }

    #[test]
    fn analog_demod_plays_out_of_jr_band_even_when_jr_plugin_and_priority_enabled() {
        let handle = EngineHandle::new();
        let fs = 240_000.0;
        handle.shared.jr_audio_priority.store(true, Ordering::Relaxed);
        handle.shared.audio_gain_bits.store(1.0f32.to_bits(), Ordering::Relaxed);
        {
            let mut c = handle.shared.core.lock().unwrap();
            c.demod_mode = DemodMode::Wfm;
            c.demod
                .configure(fs, 0.0, DemodMode::Wfm, 180_000.0, -120.0, 50, 1.0);
        }
        let has_in_band = {
            let mut jr = handle.shared.jr.lock().unwrap();
            jr.set_stream_params(fs, 82_500_000.0);
            jr.configure(true, "east", None, true, None);
            assert!(jr.is_running());
            jr.has_in_band_channels()
        };
        handle.shared.sync_jr_in_band_flag(has_in_band);
        assert!(!has_in_band);

        let n_samples = 48_000;
        let mut iq = Vec::with_capacity(n_samples);
        let mut phase = 0.0f64;
        for i in 0..n_samples {
            let t = i as f64 / fs;
            let inst_freq = 40_000.0 * (2.0 * std::f64::consts::PI * 1_000.0 * t).sin();
            phase += 2.0 * std::f64::consts::PI * inst_freq / fs;
            iq.push(Complex32 {
                real: 0.4 * phase.cos() as f32,
                imaginary: 0.4 * phase.sin() as f32,
            });
        }
        for chunk in iq.chunks(8192) {
            handle.feed_complex_block(chunk);
        }

        let ring = handle.shared.audio_out.lock().unwrap();
        assert!(!ring.is_empty(), "expected analog WFM audio in audio_out");
        let all: Vec<i16> = ring.iter().copied().collect();
        let tail = &all[all.len() / 2..];
        let rms = (tail.iter().map(|&s| (s as f64).powi(2)).sum::<f64>()
            / tail.len() as f64)
            .sqrt();
        assert!(rms > 1500.0, "expected clear out-of-band WFM audio, rms={rms}");
    }

    #[test]
    fn decoupled_audio_drain_works_while_core_mutex_is_held() {
        let handle = EngineHandle::new();
        let has_in_band = {
            let mut jr = handle.shared.jr.lock().unwrap();
            jr.set_stream_params(240_000.0, 352_603_125.0);
            jr.configure(true, "east", None, false, None);
            jr.has_in_band_channels()
        };
        handle.shared.sync_jr_in_band_flag(has_in_band);
        assert!(has_in_band);

        // Hold `core` lock as if FFT/demod is mid-processing: `audio_out` and `jr` drain must NOT block!
        let _core_guard = handle.shared.core.lock().unwrap();
        handle.shared.push_audio(&[1234i16; 480]);
        handle.shared.drain_jr_into_audio_ring();
        let snap = handle.shared.jr.lock().unwrap().snapshot_params().build();
        assert!(snap.running);
        assert_eq!(handle.shared.audio_out.lock().unwrap().len(), 480);
    }

    #[test]
    fn custom_arbitrary_frequency_takes_jr_audio_priority_at_150_mhz() {
        let handle = EngineHandle::new();
        handle.shared.jr_audio_priority.store(true, Ordering::Relaxed);
        set_stream_running(&handle.shared, 3, 240_000.0, 150_125_000.0);
        {
            let mut c = handle.shared.core.lock().unwrap();
            c.demod_mode = DemodMode::Nfm;
            c.demod
                .configure(240_000.0, 0.0, DemodMode::Nfm, 12_500.0, -120.0, 50, 1.0);
        }

        let has_in_band = {
            let mut jr = handle.shared.jr.lock().unwrap();
            jr.set_custom_channels_json(
                r#"[{"id":"custom-vfo","label":"VFO 追従","frequency_hz":150125000,"format":"slotted"}]"#,
            )
            .unwrap();
            jr.configure(true, jr_plugin::CUSTOM_PRESET_ID, None, true, None);
            jr.has_in_band_channels()
        };
        handle.shared.sync_jr_in_band_flag(has_in_band);
        assert!(has_in_band);

        let mut iq = Vec::with_capacity(8192);
        let mut state: u32 = 0x12345678;
        for _ in 0..8192 {
            state = state.wrapping_mul(1664525).wrapping_add(1013904223);
            let r = ((state >> 16) as i16) as f32 / 32768.0 * 0.25;
            state = state.wrapping_mul(1664525).wrapping_add(1013904223);
            let i = ((state >> 16) as i16) as f32 / 32768.0 * 0.25;
            iq.push(Complex32 { real: r, imaginary: i });
        }
        for _ in 0..3 {
            handle.feed_complex_block(&iq);
        }
        assert!(
            handle.shared.audio_out.lock().unwrap().is_empty(),
            "analog NFM must remain suppressed when custom digital channel is in-band"
        );

        let cleared_in_band = {
            let mut jr = handle.shared.jr.lock().unwrap();
            jr.set_custom_channels_json("[]").unwrap();
            jr.has_in_band_channels()
        };
        handle.shared.sync_jr_in_band_flag(cleared_in_band);
        assert!(!cleared_in_band);

        for _ in 0..3 {
            handle.feed_complex_block(&iq);
        }
        assert!(
            !handle.shared.audio_out.lock().unwrap().is_empty(),
            "analog demod should resume once custom digital channels are cleared"
        );
    }
}
