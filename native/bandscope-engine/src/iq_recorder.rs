use jr_conventional_dsp::Complex32;
use serde::Serialize;
use std::{
    fs::{self, File},
    io::{BufWriter, Seek, SeekFrom, Write},
    path::PathBuf,
    sync::{
        atomic::{AtomicBool, AtomicU64, Ordering},
        mpsc::{self, SyncSender, TrySendError},
        Arc, Mutex,
    },
    thread::{self, JoinHandle},
    time::SystemTime,
};

const MAX_WAV_DATA_BYTES: u64 = (u32::MAX as u64) - 64;

#[derive(Clone, Debug, Default, Serialize)]
pub struct IqRecordingStatus {
    pub recording: bool,
    pub directory: Option<String>,
    pub file: Option<String>,
    pub samples: u64,
    pub bytes: u64,
    pub duration_sec: f64,
    pub clipped_samples: u64,
    pub dropped_blocks: u64,
    pub error: Option<String>,
}

#[derive(Serialize)]
struct IqMetadata {
    format: &'static str,
    channels: u16,
    bits_per_sample: u16,
    center_hz: f64,
    sample_rate: f64,
    wav_sample_rate_hz: u32,
    file: String,
    samples: u64,
    bytes: u64,
    duration_sec: f64,
    clipped_samples: u64,
    dropped_blocks: u64,
    started_at_utc: String,
}

pub struct IqRecorder {
    active: Arc<AtomicBool>,
    samples: Arc<AtomicU64>,
    bytes: Arc<AtomicU64>,
    clipped_samples: Arc<AtomicU64>,
    dropped_blocks: Arc<AtomicU64>,
    error: Arc<Mutex<Option<String>>>,
    tx: Option<SyncSender<Vec<i16>>>,
    handle: Option<JoinHandle<()>>,
    directory: Option<PathBuf>,
    file: Option<PathBuf>,
    center_hz: f64,
    sample_rate: f64,
}

impl IqRecorder {
    pub fn new() -> Self {
        Self {
            active: Arc::new(AtomicBool::new(false)),
            samples: Arc::new(AtomicU64::new(0)),
            bytes: Arc::new(AtomicU64::new(0)),
            clipped_samples: Arc::new(AtomicU64::new(0)),
            dropped_blocks: Arc::new(AtomicU64::new(0)),
            error: Arc::new(Mutex::new(None)),
            tx: None,
            handle: None,
            directory: None,
            file: None,
            center_hz: 0.0,
            sample_rate: 240_000.0,
        }
    }

    pub fn is_recording(&self) -> bool {
        self.active.load(Ordering::Relaxed)
    }

    pub fn start(
        &mut self,
        base_dir: PathBuf,
        center_hz: f64,
        sample_rate: f64,
    ) -> Result<IqRecordingStatus, String> {
        if self.tx.is_some() {
            self.stop();
        }
        fs::create_dir_all(&base_dir).map_err(|e| format!("IQ 録音ディレクトリ作成失敗: {e}"))?;

        let now = chrono::DateTime::<chrono::Utc>::from(SystemTime::now());
        let stem = now.format("iq-%Y%m%dT%H%M%SZ").to_string();
        let mut session_dir = base_dir.join(&stem);
        let mut suffix = 1u32;
        while session_dir.exists() {
            session_dir = base_dir.join(format!("{stem}-{suffix:02}"));
            suffix += 1;
        }
        fs::create_dir_all(&session_dir)
            .map_err(|e| format!("IQ セッションディレクトリ作成失敗: {e}"))?;

        let wav_rate = sample_rate.round().clamp(9_600.0, 20_000_000.0) as u32;
        let center_rounded = center_hz.round().max(0.0) as u64;
        let wav_name = format!("iq_{center_rounded}Hz_{wav_rate}Hz.wav");
        let wav_path = session_dir.join(&wav_name);

        let mut file = File::create(&wav_path)
            .map_err(|e| format!("IQ WAV ファイル作成失敗 ({wav_name}): {e}"))?;
        let header = build_wav_header(wav_rate, 0);
        file.write_all(&header)
            .map_err(|e| format!("IQ WAV ヘッダー書込失敗: {e}"))?;

        self.active.store(true, Ordering::Release);
        self.samples.store(0, Ordering::Relaxed);
        self.bytes.store(0, Ordering::Relaxed);
        self.clipped_samples.store(0, Ordering::Relaxed);
        self.dropped_blocks.store(0, Ordering::Relaxed);
        *self.error.lock().unwrap() = None;
        self.directory = Some(session_dir.clone());
        self.file = Some(wav_path.clone());
        self.center_hz = center_hz;
        self.sample_rate = sample_rate.max(1.0);

        let (tx, rx) = mpsc::sync_channel::<Vec<i16>>(64);
        let active_flag = self.active.clone();
        let samples_cnt = self.samples.clone();
        let bytes_cnt = self.bytes.clone();
        let clipped_cnt = self.clipped_samples.clone();
        let dropped_cnt = self.dropped_blocks.clone();
        let err_slot = self.error.clone();
        let dir_clone = session_dir.clone();
        let wav_name_clone = wav_name.clone();
        let meta_rate = self.sample_rate;
        let started_iso = now.to_rfc3339();

        let handle = thread::Builder::new()
            .name("bs-iq-rec".into())
            .spawn(move || {
                let mut writer = BufWriter::with_capacity(256 * 1024, file);
                let mut data_bytes: u64 = 0;
                let mut raw_buf = Vec::<u8>::with_capacity(65_536);

                while let Ok(chunk) = rx.recv() {
                    if chunk.is_empty() {
                        continue;
                    }
                    let remain_bytes = MAX_WAV_DATA_BYTES.saturating_sub(data_bytes);
                    let max_i16 = (remain_bytes / 4) as usize * 2;
                    let take_len = chunk.len().min(max_i16);
                    if take_len == 0 {
                        *err_slot.lock().unwrap() =
                            Some("WAV ファイル上限 (4 GiB) に達したため録音を終了します".into());
                        break;
                    }
                    raw_buf.clear();
                    raw_buf.reserve(take_len * 2);
                    for &v in &chunk[..take_len] {
                        raw_buf.extend_from_slice(&v.to_le_bytes());
                    }
                    if let Err(e) = writer.write_all(&raw_buf) {
                        *err_slot.lock().unwrap() = Some(format!("IQ WAV 書込エラー: {e}"));
                        break;
                    }
                    let wrote_bytes = raw_buf.len() as u64;
                    data_bytes += wrote_bytes;
                    let wrote_samples = (take_len / 2) as u64;
                    samples_cnt.fetch_add(wrote_samples, Ordering::Relaxed);
                    bytes_cnt.fetch_add(wrote_bytes, Ordering::Relaxed);
                }

                active_flag.store(false, Ordering::Release);

                if let Err(e) = writer.flush() {
                    *err_slot.lock().unwrap() = Some(format!("IQ WAV フラッシュ失敗: {e}"));
                }
                if let Ok(mut f) = writer.into_inner() {
                    let size_u32 = data_bytes.min(MAX_WAV_DATA_BYTES) as u32;
                    let riff_u32 = 36u32.saturating_add(size_u32);
                    if f.seek(SeekFrom::Start(4)).is_ok() {
                        let _ = f.write_all(&riff_u32.to_le_bytes());
                    }
                    if f.seek(SeekFrom::Start(40)).is_ok() {
                        let _ = f.write_all(&size_u32.to_le_bytes());
                    }
                    let _ = f.flush();
                }

                let final_samples = samples_cnt.load(Ordering::Relaxed);
                let final_bytes = bytes_cnt.load(Ordering::Relaxed);
                let meta = IqMetadata {
                    format: "pcm16_iq_wav",
                    channels: 2,
                    bits_per_sample: 16,
                    center_hz,
                    sample_rate: meta_rate,
                    wav_sample_rate_hz: wav_rate,
                    file: wav_name_clone,
                    samples: final_samples,
                    bytes: final_bytes,
                    duration_sec: final_samples as f64 / meta_rate.max(1.0),
                    clipped_samples: clipped_cnt.load(Ordering::Relaxed),
                    dropped_blocks: dropped_cnt.load(Ordering::Relaxed),
                    started_at_utc: started_iso,
                };
                if let Ok(json) = serde_json::to_string_pretty(&meta) {
                    let _ = fs::write(dir_clone.join("metadata.json"), json);
                }
            })
            .map_err(|e| format!("IQ 録音スレッド起動失敗: {e}"))?;

        self.tx = Some(tx);
        self.handle = Some(handle);
        Ok(self.status())
    }

    pub fn push_iq(&self, iq: &[Complex32]) {
        if !self.is_recording() || iq.is_empty() {
            return;
        }
        let Some(tx) = &self.tx else {
            return;
        };
        let mut pcm = Vec::with_capacity(iq.len() * 2);
        let mut clipped = 0u64;
        for s in iq {
            if s.real.abs() >= 0.992 || s.imaginary.abs() >= 0.992 {
                clipped += 1;
            }
            pcm.push((s.real * 32_768.0).round().clamp(-32_768.0, 32_767.0) as i16);
            pcm.push(
                (s.imaginary * 32_768.0)
                    .round()
                    .clamp(-32_768.0, 32_767.0) as i16,
            );
        }
        if clipped > 0 {
            self.clipped_samples.fetch_add(clipped, Ordering::Relaxed);
        }
        match tx.try_send(pcm) {
            Ok(()) => {}
            Err(TrySendError::Full(_)) | Err(TrySendError::Disconnected(_)) => {
                self.dropped_blocks.fetch_add(1, Ordering::Relaxed);
            }
        }
    }

    pub fn stop(&mut self) -> IqRecordingStatus {
        self.active.store(false, Ordering::Release);
        self.tx.take();
        if let Some(h) = self.handle.take() {
            let _ = h.join();
        }
        self.status()
    }

    pub fn status(&self) -> IqRecordingStatus {
        let samples = self.samples.load(Ordering::Relaxed);
        IqRecordingStatus {
            recording: self.is_recording(),
            directory: self.directory.as_ref().map(|p| p.display().to_string()),
            file: self.file.as_ref().map(|p| p.display().to_string()),
            samples,
            bytes: self.bytes.load(Ordering::Relaxed),
            duration_sec: samples as f64 / self.sample_rate.max(1.0),
            clipped_samples: self.clipped_samples.load(Ordering::Relaxed),
            dropped_blocks: self.dropped_blocks.load(Ordering::Relaxed),
            error: self.error.lock().unwrap().clone(),
        }
    }
}

impl Drop for IqRecorder {
    fn drop(&mut self) {
        self.stop();
    }
}

fn build_wav_header(sample_rate_hz: u32, data_bytes: u32) -> [u8; 44] {
    let channels: u16 = 2;
    let bits_per_sample: u16 = 16;
    let block_align: u16 = channels * (bits_per_sample / 8);
    let byte_rate: u32 = sample_rate_hz.saturating_mul(block_align as u32);
    let riff_size: u32 = 36u32.saturating_add(data_bytes);

    let mut hdr = [0u8; 44];
    hdr[0..4].copy_from_slice(b"RIFF");
    hdr[4..8].copy_from_slice(&riff_size.to_le_bytes());
    hdr[8..12].copy_from_slice(b"WAVE");
    hdr[12..16].copy_from_slice(b"fmt ");
    hdr[16..20].copy_from_slice(&16u32.to_le_bytes());
    hdr[20..22].copy_from_slice(&1u16.to_le_bytes()); // PCM
    hdr[22..24].copy_from_slice(&channels.to_le_bytes());
    hdr[24..28].copy_from_slice(&sample_rate_hz.to_le_bytes());
    hdr[28..32].copy_from_slice(&byte_rate.to_le_bytes());
    hdr[32..34].copy_from_slice(&block_align.to_le_bytes());
    hdr[34..36].copy_from_slice(&bits_per_sample.to_le_bytes());
    hdr[36..40].copy_from_slice(b"data");
    hdr[40..44].copy_from_slice(&data_bytes.to_le_bytes());
    hdr
}

#[cfg(test)]
mod tests {
    use super::*;
    use receiver_core::wave::IqWave;
    use std::f64::consts::PI;

    #[test]
    fn iq_recorder_writes_valid_iq_wav_readable_by_upstream_iqwave() {
        let base_dir = std::env::temp_dir().join(format!(
            "vfodroid_iq_rec_test_{}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&base_dir);

        let mut rec = IqRecorder::new();
        let rate = 240_000.0;
        let center = 352_603_125.0;
        let start_status = rec.start(base_dir.clone(), center, rate).unwrap();
        assert!(start_status.recording);

        let total = 16_384;
        let expected: Vec<Complex32> = (0..total)
            .map(|i| {
                let ph = 2.0 * PI * 7_500.0 * i as f64 / rate;
                Complex32 {
                    real: 0.45 * ph.cos() as f32,
                    imaginary: 0.45 * ph.sin() as f32,
                }
            })
            .collect();
        for chunk in expected.chunks(4096) {
            rec.push_iq(chunk);
        }

        let final_status = rec.stop();
        assert!(!final_status.recording);
        assert_eq!(final_status.samples, total as u64);
        assert_eq!(final_status.bytes, (total * 4) as u64);
        assert_eq!(final_status.dropped_blocks, 0);
        assert!(final_status.error.is_none());

        let wav_path = PathBuf::from(final_status.file.as_ref().unwrap());
        let mut wave = IqWave::open(&wav_path).expect("upstream IqWave must open recorded WAV");
        assert!((wave.sample_rate - rate).abs() < 1.0);
        assert_eq!(wave.samples, total as u64);

        let mut read_back = vec![Complex32::default(); total];
        let got = wave.read(&mut read_back).unwrap();
        assert_eq!(got, total);
        let max_err = expected
            .iter()
            .zip(&read_back)
            .map(|(a, b)| (a.real - b.real).abs().max((a.imaginary - b.imaginary).abs()))
            .fold(0.0f32, f32::max);
        assert!(max_err < 1e-3, "unexpected quantization error: {max_err}");

        let meta_path = PathBuf::from(final_status.directory.as_ref().unwrap()).join("metadata.json");
        let meta_text = fs::read_to_string(&meta_path).unwrap();
        let meta_val: serde_json::Value = serde_json::from_str(&meta_text).unwrap();
        assert_eq!(meta_val["format"], "pcm16_iq_wav");
        assert_eq!(meta_val["samples"], total as u64);

        let _ = fs::remove_dir_all(&base_dir);
    }
}
