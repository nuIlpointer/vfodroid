use jr_conventional_dsp::Complex32;
use std::f64::consts::PI;

pub const AUDIO_SAMPLE_RATE: f64 = 48_000.0;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DemodMode {
    Wfm = 0,
    Nfm = 1,
    Am = 2,
    Usb = 3,
    Lsb = 4,
    Cw = 5,
    RawOff = 6,
}

impl DemodMode {
    pub fn from_i32(v: i32) -> Self {
        match v {
            0 => Self::Wfm,
            1 => Self::Nfm,
            2 => Self::Am,
            3 => Self::Usb,
            4 => Self::Lsb,
            5 => Self::Cw,
            _ => Self::RawOff,
        }
    }
}

struct ComplexFir {
    taps_re: Vec<f32>,
    taps_im: Vec<f32>,
    hist: Vec<[f32; 2]>,
    pos: usize,
}

impl ComplexFir {
    fn lowpass(num_taps: usize, cutoff_hz: f64, sample_rate: f64) -> Self {
        let n = num_taps | 1;
        let half = (n / 2) as isize;
        let fc = (cutoff_hz / sample_rate).clamp(0.001, 0.45);
        let mut taps = Vec::with_capacity(n);
        let mut sum = 0.0f64;
        for i in 0..n {
            let m = i as isize - half;
            let sinc = if m == 0 {
                2.0 * fc
            } else {
                let x = 2.0 * PI * fc * (m as f64);
                x.sin() / (PI * m as f64)
            };
            let w = 0.42 - 0.5 * (2.0 * PI * i as f64 / (n - 1) as f64).cos()
                + 0.08 * (4.0 * PI * i as f64 / (n - 1) as f64).cos();
            let v = sinc * w;
            sum += v;
            taps.push(v);
        }
        let taps_re: Vec<f32> = taps.into_iter().map(|v| (v / sum) as f32).collect();
        let taps_im = vec![0.0; n];
        Self {
            taps_re,
            taps_im,
            hist: vec![[0.0, 0.0]; n],
            pos: 0,
        }
    }

    fn bandpass_analytic(num_taps: usize, low_hz: f64, high_hz: f64, sample_rate: f64) -> Self {
        let n = num_taps | 1;
        let half = (n / 2) as isize;
        let center = 0.5 * (low_hz + high_hz);
        let half_bw = (0.5 * (high_hz - low_hz).abs()).max(100.0);
        let base = Self::lowpass(n, half_bw, sample_rate);
        let mut taps_re = Vec::with_capacity(n);
        let mut taps_im = Vec::with_capacity(n);
        for i in 0..n {
            let m = (i as isize - half) as f64;
            let phase = 2.0 * PI * center * m / sample_rate;
            let h = base.taps_re[i];
            taps_re.push(h * phase.cos() as f32);
            taps_im.push(h * phase.sin() as f32);
        }
        Self {
            taps_re,
            taps_im,
            hist: vec![[0.0, 0.0]; n],
            pos: 0,
        }
    }

    #[inline]
    fn push(&mut self, re: f32, im: f32) {
        self.hist[self.pos] = [re, im];
        self.pos += 1;
        if self.pos == self.hist.len() {
            self.pos = 0;
        }
    }

    fn eval(&self) -> [f32; 2] {
        let first_len = self.hist.len() - self.pos;
        let mut acc_re = 0.0f32;
        let mut acc_im = 0.0f32;
        for (s, (&tr, &ti)) in self.hist[self.pos..]
            .iter()
            .zip(self.taps_re[..first_len].iter().zip(&self.taps_im[..first_len]))
        {
            acc_re += s[0] * tr - s[1] * ti;
            acc_im += s[0] * ti + s[1] * tr;
        }
        for (s, (&tr, &ti)) in self.hist[..self.pos]
            .iter()
            .zip(self.taps_re[first_len..].iter().zip(&self.taps_im[first_len..]))
        {
            acc_re += s[0] * tr - s[1] * ti;
            acc_im += s[0] * ti + s[1] * tr;
        }
        [acc_re, acc_im]
    }
}

struct RealFir {
    taps: Vec<f32>,
    hist: Vec<f32>,
    pos: usize,
}

impl RealFir {
    fn lowpass(num_taps: usize, cutoff_hz: f64, sample_rate: f64) -> Self {
        let n = num_taps | 1;
        let half = (n / 2) as isize;
        let fc = (cutoff_hz / sample_rate).clamp(0.005, 0.45);
        let mut taps = Vec::with_capacity(n);
        let mut sum = 0.0f64;
        for i in 0..n {
            let m = i as isize - half;
            let sinc = if m == 0 {
                2.0 * fc
            } else {
                let x = 2.0 * PI * fc * (m as f64);
                x.sin() / (PI * m as f64)
            };
            let w = 0.42 - 0.5 * (2.0 * PI * i as f64 / (n - 1) as f64).cos()
                + 0.08 * (4.0 * PI * i as f64 / (n - 1) as f64).cos();
            let v = sinc * w;
            sum += v;
            taps.push(v);
        }
        let taps: Vec<f32> = taps.into_iter().map(|v| (v / sum) as f32).collect();
        Self {
            taps,
            hist: vec![0.0; n],
            pos: 0,
        }
    }

    #[inline]
    fn push_eval(&mut self, x: f32) -> f32 {
        let n = self.hist.len();
        self.hist[self.pos] = x;
        self.pos += 1;
        if self.pos == n {
            self.pos = 0;
        }
        let first_len = n - self.pos;
        let mut acc = 0.0f32;
        for (&s, &t) in self.hist[self.pos..].iter().zip(&self.taps[..first_len]) {
            acc += s * t;
        }
        for (&s, &t) in self.hist[..self.pos].iter().zip(&self.taps[first_len..]) {
            acc += s * t;
        }
        acc
    }
}

pub struct GeneralDemodulator {
    sample_rate: f64,
    offset_hz: f64,
    mode: DemodMode,
    bandwidth_hz: f64,
    squelch_db: f32,
    deemphasis_us: u32,
    audio_gain: f32,

    nco_re: f64,
    nco_im: f64,
    nco_step_re: f64,
    nco_step_im: f64,
    nco_renorm: usize,

    // Stage 1: integer decimator to IF rate
    decim1: usize,
    if_rate: f64,
    stage1_fir: ComplexFir,
    stage1_counter: usize,

    // Stage 2: channel filter at IF rate
    channel_fir: ComplexFir,

    // Stage 3: audio anti-aliasing filter at IF rate before 48 kHz resampling
    audio_lpf: RealFir,

    // Resampler from IF rate -> 48 kHz
    resamp_phase: f64,
    resamp_step: f64,
    prev_if: [f32; 2],

    // FM demod state
    prev_fm: [f32; 2],
    deemph_state: f32,
    deemph_alpha: f32,
    fm_dc_prev_in: f32,
    fm_dc_prev_out: f32,

    // AM / SSB / CW state
    am_dc: f32,
    agc_gain: f32,
    bfo_phase: f64,

    // Squelch & metering
    power_ema: f32,
    pub channel_dbfs: f32,
    pub squelch_open: bool,
    squelch_ramp: f32,
}

impl GeneralDemodulator {
    pub fn new(sample_rate: f64) -> Self {
        let mut d = Self {
            sample_rate: sample_rate.max(48_000.0),
            offset_hz: 0.0,
            mode: DemodMode::Nfm,
            bandwidth_hz: 12_500.0,
            squelch_db: -85.0,
            deemphasis_us: 50,
            audio_gain: 1.0,
            nco_re: 1.0,
            nco_im: 0.0,
            nco_step_re: 1.0,
            nco_step_im: 0.0,
            nco_renorm: 0,
            decim1: 1,
            if_rate: 48_000.0,
            stage1_fir: ComplexFir::lowpass(31, 20_000.0, 240_000.0),
            stage1_counter: 0,
            channel_fir: ComplexFir::lowpass(45, 6_250.0, 48_000.0),
            audio_lpf: RealFir::lowpass(45, 4_500.0, 48_000.0),
            resamp_phase: 0.0,
            resamp_step: 1.0,
            prev_if: [0.0, 0.0],
            prev_fm: [1.0, 0.0],
            deemph_state: 0.0,
            deemph_alpha: 0.3,
            fm_dc_prev_in: 0.0,
            fm_dc_prev_out: 0.0,
            am_dc: 0.0,
            agc_gain: 1.0,
            bfo_phase: 0.0,
            power_ema: 1e-8,
            channel_dbfs: -80.0,
            squelch_open: true,
            squelch_ramp: 1.0,
        };
        d.rebuild_filters();
        d
    }

    pub fn configure(
        &mut self,
        sample_rate: f64,
        offset_hz: f64,
        mode: DemodMode,
        bandwidth_hz: f64,
        squelch_db: f32,
        deemphasis_us: u32,
        audio_gain: f32,
    ) {
        let sr = sample_rate.clamp(48_000.0, 3_200_000.0);
        let rate_or_mode_changed = (sr - self.sample_rate).abs() > 1.0
            || mode != self.mode
            || (bandwidth_hz - self.bandwidth_hz).abs() > 10.0;

        self.sample_rate = sr;
        self.offset_hz = offset_hz;
        let (step_im, step_re) = (-2.0 * PI * offset_hz / sr).sin_cos();
        self.nco_step_re = step_re;
        self.nco_step_im = step_im;
        self.mode = mode;
        self.bandwidth_hz = bandwidth_hz.clamp(300.0, 220_000.0);
        self.squelch_db = squelch_db.clamp(-120.0, 0.0);
        self.deemphasis_us = deemphasis_us;
        self.audio_gain = audio_gain.clamp(0.0, 4.0);
        self.update_deemphasis();

        if rate_or_mode_changed {
            self.rebuild_filters();
        }
    }

    pub fn set_sample_rate(&mut self, sample_rate: f64) {
        let sr = sample_rate.clamp(48_000.0, 3_200_000.0);
        if (sr - self.sample_rate).abs() > 1.0 {
            self.sample_rate = sr;
            let (step_im, step_re) = (-2.0 * PI * self.offset_hz / sr).sin_cos();
            self.nco_step_re = step_re;
            self.nco_step_im = step_im;
            self.rebuild_filters();
        }
    }

    fn update_deemphasis(&mut self) {
        if self.deemphasis_us == 0 {
            self.deemph_alpha = 1.0;
        } else {
            let tau = (self.deemphasis_us as f64) * 1e-6;
            let dt = 1.0 / AUDIO_SAMPLE_RATE;
            self.deemph_alpha = (dt / (tau + dt)) as f32;
        }
    }

    fn rebuild_filters(&mut self) {
        let target_if = match self.mode {
            DemodMode::Wfm => 192_000.0,
            _ => 48_000.0,
        };
        self.decim1 = (self.sample_rate / target_if).floor().max(1.0) as usize;
        self.if_rate = self.sample_rate / (self.decim1 as f64);
        self.resamp_step = self.if_rate / AUDIO_SAMPLE_RATE;

        let stage1_cutoff = (self.if_rate * 0.42).min(self.sample_rate * 0.42);
        let taps1 = if self.decim1 <= 1 {
            15
        } else {
            (self.decim1 * 4 + 1).min(95)
        };
        self.stage1_fir = ComplexFir::lowpass(taps1, stage1_cutoff, self.sample_rate);
        self.stage1_counter = 0;

        let bw = self.bandwidth_hz;
        self.channel_fir = match self.mode {
            DemodMode::Wfm => ComplexFir::lowpass(45, (bw * 0.5).min(self.if_rate * 0.42), self.if_rate),
            DemodMode::Nfm | DemodMode::Am => {
                ComplexFir::lowpass(55, (bw * 0.5).min(self.if_rate * 0.42), self.if_rate)
            }
            DemodMode::Usb => {
                ComplexFir::bandpass_analytic(63, 150.0, bw.min(self.if_rate * 0.42), self.if_rate)
            }
            DemodMode::Lsb => {
                ComplexFir::bandpass_analytic(63, -bw.min(self.if_rate * 0.42), -150.0, self.if_rate)
            }
            DemodMode::Cw => ComplexFir::lowpass(63, (bw * 0.5).clamp(150.0, 2_000.0), self.if_rate),
            DemodMode::RawOff => ComplexFir::lowpass(15, 12_000.0, self.if_rate),
        };
        let audio_cutoff = match self.mode {
            DemodMode::Wfm => 15_000.0,
            _ => (bw * 0.55).clamp(2_000.0, 15_000.0),
        };
        let audio_taps = if self.mode == DemodMode::Wfm { 63 } else { 45 };
        self.audio_lpf = RealFir::lowpass(audio_taps, audio_cutoff.min(self.if_rate * 0.42), self.if_rate);
        self.update_deemphasis();
    }

    pub fn process(&mut self, iq: &[Complex32], audio_out: &mut Vec<i16>) {
        if self.mode == DemodMode::RawOff || iq.is_empty() {
            return;
        }
        let max_dev_norm = match self.mode {
            DemodMode::Wfm => (2.0 * PI * 75_000.0 / self.if_rate) as f32,
            DemodMode::Nfm => (2.0 * PI * 5_000.0 / self.if_rate) as f32,
            _ => 1.0,
        };

        for &s in iq {
            // Frequency translate to DC via complex phase rotator
            let c = self.nco_re as f32;
            let sn = self.nco_im as f32;
            let mix_re = s.real * c - s.imaginary * sn;
            let mix_im = s.real * sn + s.imaginary * c;
            let next_re = self.nco_re * self.nco_step_re - self.nco_im * self.nco_step_im;
            let next_im = self.nco_re * self.nco_step_im + self.nco_im * self.nco_step_re;
            self.nco_re = next_re;
            self.nco_im = next_im;
            self.nco_renorm += 1;
            if self.nco_renorm == 4096 {
                let inv = 1.0 / self.nco_re.hypot(self.nco_im).max(1e-12);
                self.nco_re *= inv;
                self.nco_im *= inv;
                self.nco_renorm = 0;
            }

            self.stage1_fir.push(mix_re, mix_im);
            self.stage1_counter += 1;
            if self.stage1_counter < self.decim1 {
                continue;
            }
            self.stage1_counter = 0;
            let s1 = self.stage1_fir.eval();

            self.channel_fir.push(s1[0], s1[1]);
            let ch = self.channel_fir.eval();

            // Channel power & hysteresis squelch (squelch <= -115 dB disables squelch)
            let pwr = ch[0] * ch[0] + ch[1] * ch[1];
            self.power_ema = self.power_ema + 0.002 * (pwr - self.power_ema);
            self.channel_dbfs = 10.0 * self.power_ema.max(1e-12).log10();
            if self.squelch_db <= -115.0 {
                self.squelch_open = true;
            } else if self.squelch_open {
                if self.channel_dbfs < self.squelch_db - 2.5 {
                    self.squelch_open = false;
                }
            } else if self.channel_dbfs >= self.squelch_db {
                self.squelch_open = true;
            }

            let raw_demod = match self.mode {
                DemodMode::Wfm | DemodMode::Nfm => {
                    let re = ch[0] * self.prev_fm[0] + ch[1] * self.prev_fm[1];
                    let im = ch[1] * self.prev_fm[0] - ch[0] * self.prev_fm[1];
                    self.prev_fm = ch;
                    (im.atan2(re) / max_dev_norm.max(1e-4)).clamp(-1.8, 1.8)
                }
                DemodMode::Am => {
                    let env = pwr.sqrt();
                    self.am_dc += 0.0015 * (env - self.am_dc);
                    let ac = env - self.am_dc;
                    self.apply_agc(ac)
                }
                DemodMode::Usb | DemodMode::Lsb => self.apply_agc(ch[0]),
                DemodMode::Cw => {
                    let (bs, bc) = self.bfo_phase.sin_cos();
                    self.bfo_phase += 2.0 * PI * 700.0 / self.if_rate;
                    if self.bfo_phase > 2.0 * PI {
                        self.bfo_phase -= 2.0 * PI;
                    }
                    let tone = ch[0] * bc as f32 - ch[1] * bs as f32;
                    self.apply_agc(tone)
                }
                DemodMode::RawOff => 0.0,
            };

            let base_sample = self.audio_lpf.push_eval(raw_demod);

            // Resample from IF rate to 48 kHz audio rate
            let cur_if = [base_sample, 0.0];
            while self.resamp_phase < 1.0 {
                let frac = self.resamp_phase as f32;
                let mut interp = self.prev_if[0] * (1.0 - frac) + cur_if[0] * frac;
                if self.mode == DemodMode::Wfm || self.mode == DemodMode::Nfm {
                    let hp = interp - self.fm_dc_prev_in + 0.996 * self.fm_dc_prev_out;
                    self.fm_dc_prev_in = interp;
                    self.fm_dc_prev_out = hp;
                    self.deemph_state += self.deemph_alpha * (hp - self.deemph_state);
                    interp = self.deemph_state;
                }
                let target_ramp = if self.squelch_open { 1.0 } else { 0.0 };
                self.squelch_ramp += 0.004 * (target_ramp - self.squelch_ramp);
                let out = (interp * self.squelch_ramp * self.audio_gain * 0.70).clamp(-0.98, 0.98);
                audio_out.push((out * 32767.0) as i16);
                self.resamp_phase += self.resamp_step;
            }
            self.resamp_phase -= 1.0;
            self.prev_if = cur_if;
        }
    }

    #[inline]
    fn apply_agc(&mut self, sample: f32) -> f32 {
        let abs = sample.abs();
        let desired = 0.25 / abs.max(1e-4);
        let rate = if desired < self.agc_gain { 0.02 } else { 0.0005 };
        self.agc_gain = (self.agc_gain + rate * (desired - self.agc_gain)).clamp(0.1, 80.0);
        (sample * self.agc_gain).clamp(-1.0, 1.0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nfm_demodulator_recovers_1khz_audio_tone() {
        let fs = 240_000.0;
        let f_mod = 1_000.0;
        let f_dev = 3_500.0;
        let offset = 25_000.0;
        let mut demod = GeneralDemodulator::new(fs);
        demod.configure(fs, offset, DemodMode::Nfm, 12_500.0, -100.0, 0, 1.0);

        let n_samples = 48_000; // 200 ms
        let mut iq = Vec::with_capacity(n_samples);
        let mut fm_phase = 0.0f64;
        for i in 0..n_samples {
            let t = i as f64 / fs;
            let inst_freq = offset + f_dev * (2.0 * PI * f_mod * t).sin();
            fm_phase += 2.0 * PI * inst_freq / fs;
            iq.push(Complex32 {
                real: 0.5 * fm_phase.cos() as f32,
                imaginary: 0.5 * fm_phase.sin() as f32,
            });
        }
        let mut pcm = Vec::new();
        demod.process(&iq, &mut pcm);
        assert!(pcm.len() > 8000);
        assert!(demod.channel_dbfs > -20.0);
        // Check RMS energy on second half after filter settling
        let tail = &pcm[pcm.len() / 2..];
        let rms = (tail.iter().map(|&s| (s as f64).powi(2)).sum::<f64>() / tail.len() as f64).sqrt();
        assert!(rms > 1500.0, "expected strong recovered tone, rms={rms}");
    }

    #[test]
    fn wfm_demodulator_recovers_clear_audio_with_stereo_pilot_present() {
        let fs = 1_024_000.0;
        let offset = 250_000.0;
        let mut demod = GeneralDemodulator::new(fs);
        demod.configure(fs, offset, DemodMode::Wfm, 180_000.0, -120.0, 50, 1.0);

        let n_samples = 204_800; // 200 ms at 1.024 MS/s
        let mut iq = Vec::with_capacity(n_samples);
        let mut fm_phase = 0.0f64;
        for i in 0..n_samples {
            let t = i as f64 / fs;
            // MPX: 1 kHz audio (45 kHz dev) + 19 kHz pilot (7 kHz dev) + 38 kHz subcarrier (15 kHz dev)
            let mpx_dev = 45_000.0 * (2.0 * PI * 1_000.0 * t).sin()
                + 7_000.0 * (2.0 * PI * 19_000.0 * t).sin()
                + 15_000.0 * (2.0 * PI * 38_000.0 * t).sin();
            fm_phase += 2.0 * PI * (offset + mpx_dev) / fs;
            iq.push(Complex32 {
                real: 0.4 * fm_phase.cos() as f32,
                imaginary: 0.4 * fm_phase.sin() as f32,
            });
        }

        let mut pcm = Vec::new();
        demod.process(&iq, &mut pcm);
        assert!(pcm.len() > 8000);

        // Correlate tail with 1 kHz vs 19 kHz-aliased energy (19 kHz in 48 kHz fs aliases to 19 kHz)
        let tail = &pcm[pcm.len() / 2..];
        let mut sig_1k_re = 0.0f64;
        let mut sig_1k_im = 0.0f64;
        let mut pilot_19k_re = 0.0f64;
        let mut pilot_19k_im = 0.0f64;
        for (idx, &s) in tail.iter().enumerate() {
            let t = idx as f64 / 48_000.0;
            let v = s as f64;
            sig_1k_re += v * (2.0 * PI * 1_000.0 * t).cos();
            sig_1k_im += v * (2.0 * PI * 1_000.0 * t).sin();
            pilot_19k_re += v * (2.0 * PI * 19_000.0 * t).cos();
            pilot_19k_im += v * (2.0 * PI * 19_000.0 * t).sin();
        }
        let amp_1k = (sig_1k_re.hypot(sig_1k_im)) / tail.len() as f64;
        let amp_19k = (pilot_19k_re.hypot(pilot_19k_im)) / tail.len() as f64;
        assert!(amp_1k > 2500.0, "expected clear 1 kHz WFM audio, amp_1k={amp_1k}");
        assert!(
            amp_1k > amp_19k * 8.0,
            "expected stereo pilot suppressed by audio LPF: amp_1k={amp_1k}, amp_19k={amp_19k}"
        );
    }
}
