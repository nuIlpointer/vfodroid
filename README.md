# VfoDroid

Android 向けの RTL-SDR（RTL2832U）スペクトラムアナライザ＆受信アプリです。USB OTG 接続・`rtl_tcp` ネットワーク接続・録音 IQ WAV 再生に加え、JR 在来線デジタル列車無線（π/4-DQPSK + Modified RL-CELP）および任意周波数の受信・復調プラグインを内蔵しています。

*(An Android RTL-SDR spectrum analyzer and multi-mode receiver with native Rust DSP engine, supporting USB OTG RTL2832U dongles, rtl_tcp, IQ WAV playback/recording, and JR conventional-line digital train radio monitoring.)*

---

## 主な機能

- **入力ソース対応**:
  - **USB OTG (RTL2832U + R820T / R820T2 / R828D / Blog V3・V4)** — ソフトウェア AGC、マニュアルゲイン、PPM 補正、バイアスティー制御対応
  - **RTL-TCP** — ネットワーク経由のライブストリーム受信
  - **IQ WAV 再生 / 内蔵シミュレータ** — 現場録音データのオフライン解析・検証
- **リアルタイム可視化**:
  - ライブ FFT スペクトラム、ピークホールド、ウォーターフォール表示、ピンチズーム＆VFO ドラッグ操作
- **汎用アナログ復調**:
  - `NFM` / `WFM` / `AM` / `USB` / `LSB` / `RAW`
- **JR 在来線デジタル列車無線モジュール**:
  - JR 東日本（22 波）/ JR 東海（3 波）/ JR 西日本（19 波）プリセット＆路線別区間フィルタ
  - **任意周波数モード**（私鉄デジタル無線など任意の周波数・複数チャネル登録 / VFO 追従）
  - 複数チャネル同時復調、コンスタレーション＆EVM 表示、運行情報（遅延・種別・行先等）デコード、音声・フレーム JSONL 録音、**IQ 生録音（PCM16 WAV）**

---

## ビルド要件

- **JDK 17**
- **Android SDK**（`compileSdk = 35`, `minSdk = 27`, `targetSdk = 27`）
- **Android NDK**（例: NDK r27 / `27.2.12479018` 以降）
- **Rust toolchain**（`aarch64-linux-android`, `armv7-linux-androideabi` ターゲット追加済み）

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi
```

---

## ビルド手順

1. **環境変数の確認**
   `ANDROID_HOME`（または `ANDROID_SDK_ROOT`）および必要に応じて `ANDROID_NDK_HOME` を設定します。

2. **Rust ネイティブライブラリ（`libbandscope_engine.so`）のビルド**

   - **Windows (PowerShell)**:
     ```powershell
     .\scripts\build-native.ps1
     ```
   - **Linux / macOS (Bash)**:
     ```bash
     ./scripts/build-native.sh
     ```

   スクリプトが `app/src/main/jniLibs/arm64-v8a/libbandscope_engine.so` および `app/src/main/jniLibs/armeabi-v7a/libbandscope_engine.so` を生成します。

3. **Android APK のビルド＆ユニットテスト**

   - **Windows**:
     ```powershell
     .\gradlew.bat testDebugUnitTest assembleDebug
     ```
   - **Linux / macOS**:
     ```bash
     ./gradlew testDebugUnitTest assembleDebug
     ```

   出力 APK: `app/build/outputs/apk/debug/app-debug.apk`

4. **Rust 単体テストの実行**
   ```sh
   cd native
   cargo test -p bandscope-engine
   cargo test -p jr_conventional_dsp
   cargo test -p receiver-core --no-default-features
   ```

---

## 法令上の注意（日本国内）

電波法第 59 条により、特定の相手方に対して行われる無線通信を傍受してその存在や内容を第三者に漏らし、または窃用することは法律で禁じられています。技術検証および関連法規を遵守した範囲でご利用ください。

---

## ライセンス

本プロジェクトは **GNU General Public License v3.0 or later (GPL-3.0-or-later)** の下で公開されています。詳細は [`LICENSE`](LICENSE) をご覧ください。

同梱・利用しているサードパーティ製ソフトウェアおよびデザインシステム（`soltia48/jr-conventional-line-radio-receiver` [MIT], `soltia48/mcelp-codec` [MIT], `osmocom/rtl-sdr` [GPL-2.0-or-later], `unslop` [CC BY 4.0] 等）の著作権表記とライセンス全文は [`THIRD_PARTY_LICENSES.md`](THIRD_PARTY_LICENSES.md) に記載しています。
