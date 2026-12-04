use jr_conventional_dsp::Complex32;
use receiver_core::wave::IqWave;
use std::{
    f64::consts::PI,
    fs::File,
    io::{BufReader, ErrorKind, Read, Seek, SeekFrom, Write},
    net::{TcpStream, ToSocketAddrs},
    path::PathBuf,
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc, Mutex,
    },
    time::{Duration, Instant},
};

#[derive(Clone)]
pub struct RtlTcpParams {
    pub host: String,
    pub port: u16,
    pub sample_rate: u32,
    pub center_hz: u32,
    pub gain_db: Option<f64>,
    pub ppm: i32,
    pub direct_sampling: u8,
    pub offset_tuning: bool,
    pub bias_tee: bool,
}

#[derive(Default)]
pub struct RtlTcpLiveCommands {
    pub pending_center_hz: Option<u32>,
    pub pending_sample_rate: Option<u32>,
    pub pending_gain_db: Option<Option<f64>>,
    pub pending_ppm: Option<i32>,
    pub pending_direct_sampling: Option<u8>,
    pub pending_offset_tuning: Option<bool>,
    pub pending_bias_tee: Option<bool>,
}

struct AutoGain {
    index: u32,
    holdoff: u64,
    settle: u64,
    window: u64,
    seen: u64,
    clipped: u64,
    strikes: u32,
}

impl AutoGain {
    fn new(gain_count: u32, sample_rate: u32) -> Option<Self> {
        let index = gain_count.checked_sub(1)?;
        let settle = 131072 + u64::from(sample_rate) / 5;
        Some(Self {
            index,
            holdoff: settle,
            settle,
            window: (u64::from(sample_rate) / 20).max(1),
            seen: 0,
            clipped: 0,
            strikes: 0,
        })
    }

    fn observe(&mut self, bytes: &[u8]) -> Option<u32> {
        let mut samples = (bytes.len() / 2) as u64;
        let mut start = 0usize;
        if self.holdoff > 0 {
            let skip = self.holdoff.min(samples);
            self.holdoff -= skip;
            samples -= skip;
            start = skip as usize * 2;
        }
        if samples == 0 || self.index == 0 {
            return None;
        }
        self.seen += samples;
        self.clipped += bytes[start..]
            .iter()
            .filter(|&&b| b == 0 || b == 255)
            .count() as u64;
        if self.seen < self.window {
            return None;
        }
        let rate = self.clipped * 1000 / self.seen;
        self.seen = 0;
        self.clipped = 0;
        let step = match rate {
            0 => {
                self.strikes = 0;
                return None;
            }
            1..=9 => {
                self.strikes += 1;
                if self.strikes < 10 {
                    return None;
                }
                1
            }
            10..=39 => 2,
            _ => 3,
        };
        self.strikes = 0;
        self.index = self.index.saturating_sub(step);
        self.holdoff = self.settle;
        Some(self.index)
    }
}

pub struct RtlTcpSource {
    stream: TcpStream,
    bytes: Vec<u8>,
    filled: usize,
    last_data: Instant,
    auto_gain: Option<AutoGain>,
    gain_count: u32,
    sample_rate: u32,
}

impl RtlTcpSource {
    pub fn open(params: &RtlTcpParams, stop: &AtomicBool) -> Result<Self, String> {
        let addr_str = format!("{}:{}", params.host.trim(), params.port);
        let addr = addr_str
            .to_socket_addrs()
            .map_err(|e| format!("RTL-TCP: ホスト解決失敗 ({e})"))?
            .next()
            .ok_or_else(|| "RTL-TCP: 有効なアドレスが見つかりません".to_string())?;
        let mut stream = TcpStream::connect_timeout(&addr, Duration::from_secs(4))
            .map_err(|e| format!("RTL-TCP: {addr} に接続できません ({e})"))?;
        stream
            .set_read_timeout(Some(Duration::from_millis(100)))
            .map_err(|e| e.to_string())?;
        stream
            .set_write_timeout(Some(Duration::from_secs(1)))
            .map_err(|e| e.to_string())?;
        stream.set_nodelay(true).map_err(|e| e.to_string())?;

        let mut header = [0u8; 12];
        let mut filled = 0;
        let deadline = Instant::now() + Duration::from_secs(4);
        while filled < header.len() {
            if stop.load(Ordering::Relaxed) {
                return Err("RTL-TCP: 接続を中止しました".into());
            }
            if Instant::now() >= deadline {
                return Err("RTL-TCP: ヘッダーがタイムアウトしました".into());
            }
            match stream.read(&mut header[filled..]) {
                Ok(0) => return Err("RTL-TCP: ヘッダー受信中に切断されました".into()),
                Ok(n) => filled += n,
                Err(e)
                    if matches!(
                        e.kind(),
                        ErrorKind::TimedOut | ErrorKind::WouldBlock | ErrorKind::Interrupted
                    ) => {}
                Err(e) => return Err(format!("RTL-TCP: ヘッダー受信失敗 ({e})")),
            }
        }
        if &header[..4] != b"RTL0" {
            return Err("RTL-TCP: RTL0 ヘッダーが一致しません".into());
        }
        let _tuner_type = u32::from_be_bytes(header[4..8].try_into().unwrap());
        let gain_count = u32::from_be_bytes(header[8..12].try_into().unwrap());
        let mut src = Self {
            stream,
            bytes: Vec::new(),
            filled: 0,
            last_data: Instant::now(),
            auto_gain: None,
            gain_count,
            sample_rate: params.sample_rate,
        };
        src.command(0x02, params.sample_rate)?;
        src.command(0x01, params.center_hz)?;
        src.command(0x05, params.ppm as u32)?;
        src.command(0x09, params.direct_sampling as u32)?;
        src.command(0x0a, u32::from(params.offset_tuning))?;
        src.command(0x0e, u32::from(params.bias_tee))?;
        src.apply_gain(params.gain_db)?;
        Ok(src)
    }

    fn command(&mut self, op: u8, val: u32) -> Result<(), String> {
        let mut pkt = [op, 0, 0, 0, 0];
        pkt[1..].copy_from_slice(&val.to_be_bytes());
        self.stream
            .write_all(&pkt)
            .map_err(|e| format!("RTL-TCP: コマンド送信失敗 ({e})"))
    }

    fn apply_gain(&mut self, gain_db: Option<f64>) -> Result<(), String> {
        match gain_db {
            Some(g) => {
                self.auto_gain = None;
                self.command(0x03, 1)?;
                self.command(0x04, (g * 10.0).round() as i32 as u32)?;
            }
            None => match AutoGain::new(self.gain_count, self.sample_rate) {
                Some(auto) => {
                    self.command(0x03, 1)?;
                    self.command(0x0d, auto.index)?;
                    self.auto_gain = Some(auto);
                }
                None => {
                    self.auto_gain = None;
                    self.command(0x03, 0)?;
                }
            },
        }
        Ok(())
    }

    #[allow(dead_code)]
    pub fn flush_live_commands(
        &mut self,
        cmds: &Arc<Mutex<RtlTcpLiveCommands>>,
    ) -> Result<(), String> {
        let taken = {
            let mut guard = cmds.lock().unwrap();
            std::mem::take(&mut *guard)
        };
        self.flush_taken_commands(taken)
    }

    pub fn flush_taken_commands(&mut self, taken: RtlTcpLiveCommands) -> Result<(), String> {
        if let Some(sr) = taken.pending_sample_rate {
            self.sample_rate = sr;
            self.command(0x02, sr)?;
        }
        if let Some(hz) = taken.pending_center_hz {
            self.command(0x01, hz)?;
        }
        if let Some(ppm) = taken.pending_ppm {
            self.command(0x05, ppm as u32)?;
        }
        if let Some(ds) = taken.pending_direct_sampling {
            self.command(0x09, ds as u32)?;
        }
        if let Some(ot) = taken.pending_offset_tuning {
            self.command(0x0a, u32::from(ot))?;
        }
        if let Some(bt) = taken.pending_bias_tee {
            self.command(0x0e, u32::from(bt))?;
        }
        if let Some(gain) = taken.pending_gain_db {
            self.apply_gain(gain)?;
        }
        Ok(())
    }

    pub fn read(&mut self, out: &mut [Complex32]) -> Result<Option<usize>, String> {
        let need = out.len() * 2;
        self.bytes.resize(need, 0);
        let started = Instant::now();
        while self.filled < need {
            if started.elapsed() >= Duration::from_millis(100) {
                return Ok(None);
            }
            match self.stream.read(&mut self.bytes[self.filled..]) {
                Ok(0) => return Err("RTL-TCP: サーバーが接続を閉じました".into()),
                Ok(n) => {
                    self.filled += n;
                    self.last_data = Instant::now();
                }
                Err(e)
                    if matches!(
                        e.kind(),
                        ErrorKind::TimedOut | ErrorKind::WouldBlock | ErrorKind::Interrupted
                    ) =>
                {
                    if self.last_data.elapsed() >= Duration::from_secs(5) {
                        return Err("RTL-TCP: IQ データが 5 秒間受信できません".into());
                    }
                    return Ok(None);
                }
                Err(e) => return Err(format!("RTL-TCP: IQ 受信エラー ({e})")),
            }
        }
        if let Some(idx) = self
            .auto_gain
            .as_mut()
            .and_then(|g| g.observe(&self.bytes[..need]))
        {
            self.command(0x0d, idx)?;
        }
        for (o, pair) in out.iter_mut().zip(self.bytes[..need].chunks_exact(2)) {
            *o = Complex32 {
                real: (pair[0] as f32 - 127.5) / 128.0,
                imaginary: (pair[1] as f32 - 127.5) / 128.0,
            };
        }
        self.filled = 0;
        Ok(Some(out.len()))
    }
}

pub enum IqFileSource {
    Wav {
        path: PathBuf,
        wave: IqWave,
        loop_file: bool,
        samples_read: u64,
    },
    RawCu8 {
        reader: BufReader<File>,
        total_samples: u64,
        samples_read: u64,
        loop_file: bool,
        raw_buf: Vec<u8>,
    },
}

impl IqFileSource {
    pub fn open(path: PathBuf, fallback_rate: f64, loop_file: bool) -> Result<(Self, f64), String> {
        let ext = path
            .extension()
            .and_then(|s| s.to_str())
            .unwrap_or("")
            .to_ascii_lowercase();
        if ext == "wav" {
            let wave = IqWave::open(&path).map_err(|e| format!("IQ WAV: {e}"))?;
            let rate = wave.sample_rate;
            return Ok((
                Self::Wav {
                    path,
                    wave,
                    loop_file,
                    samples_read: 0,
                },
                rate,
            ));
        }
        let file = File::open(&path).map_err(|e| format!("IQ File: {e}"))?;
        let len = file.metadata().map_err(|e| e.to_string())?.len();
        let rate = fallback_rate.clamp(48_000.0, 3_200_000.0);
        Ok((
            Self::RawCu8 {
                reader: BufReader::new(file),
                total_samples: len / 2,
                samples_read: 0,
                loop_file,
                raw_buf: Vec::new(),
            },
            rate,
        ))
    }

    pub fn read(&mut self, out: &mut [Complex32]) -> Result<(usize, f64), String> {
        match self {
            Self::Wav {
                path,
                wave,
                loop_file,
                samples_read,
            } => {
                let mut n = wave.read(out).map_err(|e| format!("IQ WAV: {e}"))?;
                if n == 0 && *loop_file {
                    *wave = IqWave::open(path).map_err(|e| format!("IQ WAV: {e}"))?;
                    *samples_read = 0;
                    n = wave.read(out).map_err(|e| format!("IQ WAV: {e}"))?;
                }
                *samples_read += n as u64;
                let progress = (*samples_read as f64 / wave.samples.max(1) as f64).clamp(0.0, 1.0);
                Ok((n, progress))
            }
            Self::RawCu8 {
                reader,
                total_samples,
                samples_read,
                loop_file,
                raw_buf,
            } => {
                raw_buf.resize(out.len() * 2, 0);
                let mut got = 0usize;
                while got < raw_buf.len() {
                    let n = reader
                        .read(&mut raw_buf[got..])
                        .map_err(|e| format!("IQ File: {e}"))?;
                    if n == 0 {
                        if *loop_file && *total_samples > 0 {
                            reader.seek(SeekFrom::Start(0)).map_err(|e| e.to_string())?;
                            *samples_read = 0;
                            if got == 0 {
                                continue;
                            }
                        }
                        break;
                    }
                    got += n;
                }
                let count = got / 2;
                for (o, pair) in out[..count]
                    .iter_mut()
                    .zip(raw_buf[..count * 2].chunks_exact(2))
                {
                    *o = Complex32 {
                        real: (pair[0] as f32 - 127.5) / 128.0,
                        imaginary: (pair[1] as f32 - 127.5) / 128.0,
                    };
                }
                *samples_read += count as u64;
                let progress = (*samples_read as f64 / (*total_samples).max(1) as f64).clamp(0.0, 1.0);
                Ok((count, progress))
            }
        }
    }
}

/// Realistic RF environment simulator for hardware-free verification & indoor testing.
/// Emulates:
/// - 76-108 MHz Japanese FM broadcast carriers (WFM tones)
/// - 118-136 MHz Airband AM carriers
/// - 352.5375-352.66875 MHz (and 336 MHz uplink) 22-channel 6.25 kHz JR-D carrier comb
/// - Generic modulated carrier at 145.0 / 351.2 / 433.0 MHz
pub struct SimulatorSource {
    prng: u64,
    sample_idx: u64,
    fm_phase: [f64; 4],
    jr_phases: [f64; 22],
    sym_acc: f64,
    jr_symbols: [u8; 22],
}

impl SimulatorSource {
    pub fn new() -> Self {
        Self {
            prng: 0x9e37_79b9_7f4a_7c15,
            sample_idx: 0,
            fm_phase: [0.0; 4],
            jr_phases: [0.0; 22],
            sym_acc: 0.0,
            jr_symbols: [0; 22],
        }
    }

    #[inline]
    fn next_rand_unit(&mut self) -> f32 {
        // xorshift64*
        let mut x = self.prng;
        x ^= x >> 12;
        x ^= x << 25;
        x ^= x >> 27;
        self.prng = x;
        let bits = (x.wrapping_mul(0x2545_f491_4f6c_dd1d) >> 40) as u32;
        (bits as f32 / 16_777_215.0) * 2.0 - 1.0
    }

    pub fn fill(&mut self, out: &mut [Complex32], sample_rate: f64, center_hz: f64) {
        const FM_STATIONS: [(f64, f64, f32); 4] = [
            (80_000_000.0, 440.0, 0.14),
            (81_300_000.0, 587.33, 0.12),
            (82_500_000.0, 659.25, 0.16),
            (90_500_000.0, 880.0, 0.11),
        ];
        const AIR_STATIONS: [(f64, f64, f32); 3] = [
            (118_100_000.0, 1000.0, 0.09),
            (119_100_000.0, 720.0, 0.07),
            (128_800_000.0, 520.0, 0.08),
        ];
        const JR_FREQS: [f64; 22] = [
            352_537_500.0, 352_543_750.0, 352_550_000.0, 352_556_250.0, 352_562_500.0,
            352_568_750.0, 352_575_000.0, 352_581_250.0, 352_587_500.0, 352_593_750.0,
            352_600_000.0, 352_606_250.0, 352_612_500.0, 352_618_750.0, 352_625_000.0,
            352_631_250.0, 352_637_500.0, 352_643_750.0, 352_650_000.0, 352_656_250.0,
            352_662_500.0, 352_668_750.0,
        ];

        let half_bw = sample_rate * 0.46;
        let sym_step = 4800.0 / sample_rate;
        let pi_4 = PI / 4.0;

        for s in out.iter_mut() {
            let t = self.sample_idx as f64 / sample_rate;
            // Noise floor (~ -82 dBFS)
            let mut re = (self.next_rand_unit() + self.next_rand_unit()) * 0.00018;
            let mut im = (self.next_rand_unit() + self.next_rand_unit()) * 0.00018;

            // Advance 4800 sym/s JR symbol clock
            self.sym_acc += sym_step;
            if self.sym_acc >= 1.0 {
                self.sym_acc -= 1.0;
                for idx in 0..self.jr_symbols.len() {
                    let r = ((self.next_rand_unit() + 1.0) * 2.0) as u8 & 3;
                    self.jr_symbols[idx] = (self.jr_symbols[idx] + 1 + r * 2) & 7;
                }
            }

            // FM broadcast band
            for (idx, &(freq, tone_hz, amp)) in FM_STATIONS.iter().enumerate() {
                let off = freq - center_hz;
                if off.abs() < half_bw {
                    let inst = off + 40_000.0 * (2.0 * PI * tone_hz * t).sin();
                    self.fm_phase[idx] = (self.fm_phase[idx] + 2.0 * PI * inst / sample_rate) % (2.0 * PI);
                    let (sn, cs) = self.fm_phase[idx].sin_cos();
                    re += amp * cs as f32;
                    im += amp * sn as f32;
                }
            }

            // Airband AM
            for &(freq, tone_hz, amp) in &AIR_STATIONS {
                let off = freq - center_hz;
                if off.abs() < half_bw {
                    let mod_env = 1.0 + 0.65 * (2.0 * PI * tone_hz * t).sin() as f32;
                    let phase = 2.0 * PI * off * t;
                    let (sn, cs) = phase.sin_cos();
                    re += amp * mod_env * cs as f32;
                    im += amp * mod_env * sn as f32;
                }
            }

            // JR East 22-channel 6.25 kHz carrier comb
            let slot_sec = (t / 3.5).floor() as usize;
            for (idx, &freq) in JR_FREQS.iter().enumerate() {
                let off = freq - center_hz;
                if off.abs() < half_bw {
                    // Common (idx 14) and data waves (idx >= 15) are continuous; voice waves burst in turns
                    let active = idx >= 14 || ((slot_sec + idx * 3) % 7 < 2);
                    if active {
                        let amp = if idx == 14 {
                            0.055f32
                        } else if idx >= 15 {
                            0.038f32
                        } else {
                            0.048f32
                        };
                        let sym_phase = self.jr_symbols[idx] as f64 * pi_4;
                        self.jr_phases[idx] =
                            (self.jr_phases[idx] + 2.0 * PI * off / sample_rate) % (2.0 * PI);
                        let (sn, cs) = (self.jr_phases[idx] + sym_phase).sin_cos();
                        re += amp * cs as f32;
                        im += amp * sn as f32;
                    }
                }
            }

            // Generic NFM beacon on 145.0 / 351.2 / 433.0 MHz
            for &freq in &[145_000_000.0, 351_200_000.0, 433_000_000.0] {
                let off = freq - center_hz;
                if off.abs() < half_bw {
                    let dev = 3_000.0 * (2.0 * PI * 800.0 * t).sin();
                    let ph = 2.0 * PI * (off * t + dev / (2.0 * PI * 800.0));
                    let (sn, cs) = ph.sin_cos();
                    re += 0.08 * cs as f32;
                    im += 0.08 * sn as f32;
                }
            }

            *s = Complex32 {
                real: re.clamp(-0.99, 0.99),
                imaginary: im.clamp(-0.99, 0.99),
            };
            self.sample_idx += 1;
        }
    }
}
