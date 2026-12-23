# Third-Party Licenses & Attributions

VfoDroid is distributed under the GNU General Public License v3.0 or later (`LICENSE`), which is compatible with all bundled and linked third-party components listed below.

---

## 1. JR Conventional-line Radio Receiver (`native/third_party/jr-conventional`)
- **Source**: https://github.com/soltia48/jr-conventional-line-radio-receiver
- **License**: MIT License
- **Copyright**: Copyright (c) 2026 KIRISHIKI Yudai <yudai.kirishiki@protonmail.com>
- **Scope**:
  - `crates/jr-conventional-dsp` (DSP demodulator & channel equalizer)
  - `crates/jr-voice` (Modified RL-CELP speech synthesizer & embedded fixed model weights under `src/models/*.bin`)
  - `crates/receiver-core` (frame synchronization, RS/FEC error correction, protocol/operation decoder, pipeline)
  - `ui/radio-presets.json` (channel frequency presets)
  - `RtlSdrAutoGain.kt` (software CU8 AGC algorithm ported from `receiver-core`)

```text
Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

---

## 2. Modified RL-CELP Integer DSP Core (`native/third_party/jr-conventional/crates/jr-voice/src/celp`)
- **Source**: https://github.com/soltia48/mcelp-codec
- **License**: MIT License (retained in `native/third_party/jr-conventional/crates/jr-voice/src/celp/LICENSE`)
- **Copyright**: Copyright (c) 2026 KIRISHIKI Yudai

---

## 3. Osmocom RTL-SDR (`app/src/main/java/com/bandscope/sdr/usb/`)
- **Source**: https://osmocom.org/projects/rtl-sdr / https://github.com/osmocom/rtl-sdr
- **License**: GNU General Public License v2.0 or later (`GPL-2.0-or-later`)
- **Scope**:
  - `R82xxTuner.kt` ports the R820T / R820T2 / R828D I2C register initialization tables, IF filter calibration sequence, PLL math, and gain tables matching `tuner_r82xx.c`.
  - `RtlSdrUsbDriver.kt` uses USB vendor/product IDs, RTL2832U register addresses, default IF FIR coefficients, and sample-rate/IF frequency register calculations matching `librtlsdr.c`.

---

## 4. UI Design Direction & Token System (`unslop`)
- **Source**: https://github.com/heydamir/unslop
- **Author**: Damir Sokolovsky (@heydamir, https://heydamir.design/unslop)
- **License**: Creative Commons Attribution 4.0 International (CC BY 4.0)
- **Scope**: VfoDroid Android Compose UI neutral surface ramp tokens, typography hierarchy, 4dp spacing grid, nested corner radius rules, and motion timings.

---

## 5. Icons (`BandscopeIcons.kt` & Launcher Icons)
- `app/src/main/java/com/bandscope/sdr/ui/icons/BandscopeIcons.kt`: Hand-authored Jetpack Compose `ImageVector` paths following 24×24 / 1.5dp Lucide-style line conventions (Lucide itself is ISC-licensed; no external SVG/PNG icon binaries are bundled).
- `app/src/main/res/mipmap-*` & `drawable/`: Original procedural vector/bitmap assets created for VfoDroid.

---

## 6. Android / Kotlin Dependencies & Gradle Wrapper
- **Gradle Wrapper** (`gradlew`, `gradlew.bat`, `gradle/wrapper/*`): Apache License 2.0
- **AndroidX (`compose`, `core-ktx`, `lifecycle`, `activity-compose`)**: Apache License 2.0
- **Kotlin Standard Library, `kotlinx-coroutines-android`, `kotlinx-serialization-json`**: Apache License 2.0
- **Compose Multiplatform (`org.jetbrains.compose`), Skiko, `kotlinx-coroutines-swing`** (Windows build): Apache License 2.0
- **Skia** (bundled with Skiko, Windows build): BSD-3-Clause
- **OpenJDK 17 runtime** (bundled in the Windows distribution by `jpackage`): GPL-2.0 with Classpath Exception (license texts are included under `runtime/legal`)
- **JUnit 4** (`testImplementation` only): Eclipse Public License 1.0 (EPL-1.0)

---

## 7. Rust Crates (`native/Cargo.lock`)
All Rust workspace dependencies (direct and transitive) use OSI-approved permissive licenses verified via `cargo metadata`:
- **MIT / Apache-2.0**: `atomic-waker`, `autocfg`, `bytes`, `cesu8`, `cfg-if`, `chrono`, `combine`, `core_detect`, `futures-core`, `itoa`, `jni`, `jni-sys`, `jni-sys-macros`, `log`, `num-complex`, `num-integer`, `num-traits`, `nusb`, `once_cell`, `pkg-config`, `primal-check`, `proc-macro2`, `quote`, `rustfft`, `rustversion`, `scopeguard`, `serde`, `serde_core`, `serde_derive`, `serde_json`, `simdutf8`, `slab`, `strength_reduce`, `syn`, `thiserror`, `thiserror-impl`, `transpose`, `windows-*`, `zmij`
- **(Apache-2.0 OR MIT) AND BSD-3-Clause**: `encoding_rs`
- **(MIT OR Apache-2.0) AND Unicode-3.0**: `unicode-ident`
- **Unlicense OR MIT**: `memchr`, `same-file`, `walkdir`, `winapi-util`
