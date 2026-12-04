use rustfft::{num_complex::Complex, Fft, FftPlanner};
use std::f32::consts::PI;
use std::sync::Arc;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum WindowKind {
    Hann = 0,
    BlackmanHarris = 1,
    FlatTop = 2,
}

impl WindowKind {
    pub fn from_i32(v: i32) -> Self {
        match v {
            1 => Self::BlackmanHarris,
            2 => Self::FlatTop,
            _ => Self::Hann,
        }
    }
}

pub struct SpectrumAnalyzer {
    fft_size: usize,
    sample_rate: f64,
    window_kind: WindowKind,
    averaging: f32,
    peak_hold_enabled: bool,
    dc_remove: bool,
    fft: Arc<dyn Fft<f32>>,
    window: Vec<f32>,
    coherent_gain: f32,
    ring: Vec<Complex<f32>>,
    ring_pos: usize,
    samples_since_fft: usize,
    hop_size: usize,
    scratch: Vec<Complex<f32>>,
    fft_buf: Vec<Complex<f32>>,
    smoothed_db: Vec<f32>,
    peak_db: Vec<f32>,
    initialized: bool,
    dc_i: f32,
    dc_q: f32,
}

impl SpectrumAnalyzer {
    pub fn new(fft_size: usize) -> Self {
        let size = sanitize_fft_size(fft_size);
        let mut planner = FftPlanner::<f32>::new();
        let fft = planner.plan_fft_forward(size);
        let (window, coherent_gain) = build_window(size, WindowKind::BlackmanHarris);
        Self {
            fft_size: size,
            sample_rate: 0.0,
            window_kind: WindowKind::BlackmanHarris,
            averaging: 0.35,
            peak_hold_enabled: true,
            dc_remove: true,
            fft,
            window,
            coherent_gain,
            ring: vec![Complex::new(0.0, 0.0); size],
            ring_pos: 0,
            samples_since_fft: 0,
            hop_size: (size / 2).max(256),
            scratch: vec![Complex::new(0.0, 0.0); size],
            fft_buf: vec![Complex::new(0.0, 0.0); size],
            smoothed_db: vec![-120.0; size],
            peak_db: vec![-120.0; size],
            initialized: false,
            dc_i: 0.0,
            dc_q: 0.0,
        }
    }

    pub fn set_sample_rate(&mut self, sample_rate: f64) {
        self.sample_rate = if sample_rate.is_finite() && sample_rate > 0.0 {
            sample_rate
        } else {
            0.0
        };
        self.recompute_hop();
    }

    fn recompute_hop(&mut self) {
        self.hop_size = if self.sample_rate > 0.0 {
            ((self.sample_rate / 45.0).round() as usize).max(self.fft_size / 2)
        } else {
            (self.fft_size / 2).max(256)
        };
    }

    pub fn configure(
        &mut self,
        fft_size: usize,
        window_kind: WindowKind,
        averaging: f32,
        peak_hold_enabled: bool,
        dc_remove: bool,
    ) {
        let size = sanitize_fft_size(fft_size);
        let size_changed = size != self.fft_size;
        if size_changed {
            let mut planner = FftPlanner::<f32>::new();
            self.fft = planner.plan_fft_forward(size);
            self.fft_size = size;
            self.ring = vec![Complex::new(0.0, 0.0); size];
            self.ring_pos = 0;
            self.samples_since_fft = 0;
            self.scratch = vec![Complex::new(0.0, 0.0); size];
            self.fft_buf = vec![Complex::new(0.0, 0.0); size];
            self.smoothed_db = vec![-120.0; size];
            self.peak_db = vec![-120.0; size];
            self.initialized = false;
        }
        self.recompute_hop();
        if size_changed || window_kind != self.window_kind {
            self.window_kind = window_kind;
            let (win, cg) = build_window(size, window_kind);
            self.window = win;
            self.coherent_gain = cg;
        }
        self.averaging = averaging.clamp(0.05, 1.0);
        if !peak_hold_enabled && self.peak_hold_enabled {
            self.peak_db.copy_from_slice(&self.smoothed_db);
        }
        self.peak_hold_enabled = peak_hold_enabled;
        self.dc_remove = dc_remove;
    }

    pub fn reset_peak_hold(&mut self) {
        self.peak_db.copy_from_slice(&self.smoothed_db);
    }

    pub fn push_iq(&mut self, samples: &[jr_conventional_dsp::Complex32]) {
        const DC_ALPHA: f32 = 0.002;
        for &s in samples {
            let (mut re, mut im) = (s.real, s.imaginary);
            if self.dc_remove {
                self.dc_i += DC_ALPHA * (re - self.dc_i);
                self.dc_q += DC_ALPHA * (im - self.dc_q);
                re -= self.dc_i;
                im -= self.dc_q;
            }
            self.ring[self.ring_pos] = Complex::new(re, im);
            self.ring_pos = (self.ring_pos + 1) % self.fft_size;
            self.samples_since_fft += 1;
            if self.samples_since_fft >= self.hop_size {
                self.samples_since_fft = 0;
                self.compute_fft_frame();
            }
        }
    }

    fn compute_fft_frame(&mut self) {
        let n = self.fft_size;
        for i in 0..n {
            let idx = (self.ring_pos + i) % n;
            let s = self.ring[idx];
            let w = self.window[i];
            self.fft_buf[i] = Complex::new(s.re * w, s.im * w);
        }
        self.fft.process_with_scratch(&mut self.fft_buf, &mut self.scratch);

        let scale = 1.0 / (n as f32 * self.coherent_gain.max(1e-6));
        let half = n / 2;
        let alpha = if self.initialized { self.averaging } else { 1.0 };

        for i in 0..n {
            // FFT shift: [N/2..N] followed by [0..N/2]
            let src_idx = (i + half) % n;
            let c = self.fft_buf[src_idx];
            let mag = (c.re * c.re + c.im * c.im).sqrt() * scale;
            let db = (20.0 * mag.max(1e-6).log10()).clamp(-130.0, 10.0);
            let prev = self.smoothed_db[i];
            let next = prev + alpha * (db - prev);
            self.smoothed_db[i] = next;
            if self.peak_hold_enabled {
                if !self.initialized || next > self.peak_db[i] {
                    self.peak_db[i] = next;
                }
            } else {
                self.peak_db[i] = next;
            }
        }
        self.initialized = true;
    }

    pub fn read_resampled(
        &self,
        out_live: &mut [f32],
        out_peak: &mut [f32],
        view_start: f32,
        view_end: f32,
    ) {
        let count = out_live.len().min(out_peak.len());
        if count == 0 {
            return;
        }
        let n = self.fft_size;
        let vs = view_start.clamp(0.0, 0.99);
        let ve = view_end.clamp(vs + 0.005, 1.0);
        let start_bin = vs * (n as f32);
        let end_bin = ve * (n as f32);
        let span = (end_bin - start_bin).max(1.0);

        for x in 0..count {
            let f0 = start_bin + (x as f32 / count as f32) * span;
            let f1 = start_bin + ((x + 1) as f32 / count as f32) * span;
            if f1 - f0 >= 1.0 {
                let b0 = (f0.floor() as usize).min(n - 1);
                let b1 = (f1.ceil() as usize).clamp(b0 + 1, n);
                let mut max_live = -130.0f32;
                let mut max_peak = -130.0f32;
                for b in b0..b1 {
                    if self.smoothed_db[b] > max_live {
                        max_live = self.smoothed_db[b];
                    }
                    if self.peak_db[b] > max_peak {
                        max_peak = self.peak_db[b];
                    }
                }
                out_live[x] = max_live;
                out_peak[x] = max_peak;
            } else {
                let mid = (0.5 * (f0 + f1)).clamp(0.0, (n - 1) as f32);
                let i0 = mid.floor() as usize;
                let i1 = (i0 + 1).min(n - 1);
                let frac = mid - i0 as f32;
                out_live[x] = self.smoothed_db[i0] * (1.0 - frac) + self.smoothed_db[i1] * frac;
                out_peak[x] = self.peak_db[i0] * (1.0 - frac) + self.peak_db[i1] * frac;
            }
        }
    }
}

fn sanitize_fft_size(size: usize) -> usize {
    match size {
        512 | 1024 | 2048 | 4096 | 8192 => size,
        _ if size < 768 => 512,
        _ if size < 1536 => 1024,
        _ if size < 3072 => 2048,
        _ if size < 6144 => 4096,
        _ => 8192,
    }
}

fn build_window(n: usize, kind: WindowKind) -> (Vec<f32>, f32) {
    let mut win = Vec::with_capacity(n);
    let denom = (n.max(2) - 1) as f32;
    let mut sum = 0.0f32;
    for i in 0..n {
        let p = 2.0 * PI * i as f32 / denom;
        let w = match kind {
            WindowKind::Hann => 0.5 * (1.0 - p.cos()),
            WindowKind::BlackmanHarris => {
                0.35875 - 0.48829 * p.cos() + 0.14128 * (2.0 * p).cos() - 0.01168 * (3.0 * p).cos()
            }
            WindowKind::FlatTop => {
                0.21557895
                    - 0.41663158 * p.cos()
                    + 0.277263158 * (2.0 * p).cos()
                    - 0.083578947 * (3.0 * p).cos()
                    + 0.006947368 * (4.0 * p).cos()
            }
        };
        sum += w;
        win.push(w);
    }
    let cg = (sum / n as f32).max(1e-6);
    (win, cg)
}

#[cfg(test)]
mod tests {
    use super::*;
    use jr_conventional_dsp::Complex32;

    #[test]
    fn fft_locates_complex_tone_at_expected_offset_bin() {
        let mut analyzer = SpectrumAnalyzer::new(1024);
        analyzer.configure(1024, WindowKind::BlackmanHarris, 1.0, false, false);
        let fs = 240_000.0f32;
        let f_tone = 30_000.0f32; // +Fs/8 => shifted bin 512 + 128 = 640
        let mut iq = Vec::with_capacity(2048);
        for n in 0..2048 {
            let phase = 2.0 * std::f32::consts::PI * f_tone * (n as f32) / fs;
            iq.push(Complex32 {
                real: phase.cos(),
                imaginary: phase.sin(),
            });
        }
        analyzer.push_iq(&iq);
        let mut live = vec![0.0f32; 1024];
        let mut peak = vec![0.0f32; 1024];
        analyzer.read_resampled(&mut live, &mut peak, 0.0, 1.0);
        let (max_idx, &max_db) = live
            .iter()
            .enumerate()
            .max_by(|a, b| a.1.total_cmp(b.1))
            .unwrap();
        assert!((max_idx as isize - 640).abs() <= 1, "peak at bin {max_idx}");
        assert!(max_db > -2.0, "expected near 0 dBFS, got {max_db}");
    }
}
