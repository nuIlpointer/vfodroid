# VfoDroid

Android / Windows 向けの RTL-SDR（RTL2832U）スペクトラムアナライザ＆受信アプリです。USB 接続・`rtl_tcp` ネットワーク接続・録音 IQ WAV 再生に加え、JR 在来線デジタル列車無線（π/4-DQPSK + Modified RL-CELP）および任意周波数の受信・復調プラグインを内蔵しています。

*(An Android / Windows RTL-SDR spectrum analyzer and multi-mode receiver with native Rust DSP engine, supporting USB OTG RTL2832U dongles, rtl_tcp, IQ WAV playback/recording, and JR conventional-line digital train radio monitoring.)*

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
  - **自動捕捉モード** — JR プリセットでは全波を監視し、同期できた系統（D5 など）の音声を優先。任意周波数モードでは受信帯域内をスキャンし、同方式で復調できる波だけを自動で追加（私鉄 SR 帯など）
  - **自動録音** — 音声を復号できた通話だけを、1 通話（無音 2〜30 秒で区切り）= 1 フォルダで保存
  - 複数チャネル同時復調、コンスタレーション＆EVM 表示、運行情報（遅延・種別・行先等）デコード、音声・フレーム JSONL 録音、**IQ 生録音（PCM16 WAV）**

---

### 私鉄など JR 以外の帯域で使う

1. 「自動捕捉」をオンにし、プリセットから私鉄の広帯域監視（142–144 / 146–148 / 149–151 / 151.5–153.5 MHz）を選びます。
2. JR 在来線と同じ方式（6.25 kHz・π/4-DQPSK・9.6 kbps、同一フレーム・コーデック）の波が見つかると「自動検出」として一覧に加わります。「登録」を押すと次回以降も復調対象に残ります。
3. デジタル波を捕捉していない間は、従来どおりアナログ（NFM など）の音声が聞こえます。

方式が異なる無線、暗号化・秘話化された通信は復調できません。アナログ音声は自動録音の対象外です。未登録の波は、検出にかかる 1〜2 秒程度、最初の通話の冒頭が欠けます。

---

## Windows 版

Windows 10 / 11（64bit）で動きます。画面・コントローラ・チューナー制御・Rust DSP エンジンは Android 版と同じソースを使っているため、上記の機能はすべて利用できます。

### 初回だけ必要なドライバー設定

USB 接続の RTL-SDR を使うには WinUSB ドライバーが必要です（RTL-TCP・IQ ファイル・シミュレータだけなら不要）。

1. [Zadig](https://zadig.akeo.ie/) を起動し、`Options` → `List All Devices` をオンにします。
2. `Bulk-In, Interface (Interface 0)` を選び、`WinUSB` をインストールします。
3. 設定タブの表示が「WinUSB 適用済」になれば完了です。SDR# など他の SDR アプリと同時には使えません。

### ビルド

JDK 17、Rust（`x86_64-pc-windows-msvc`）、Visual Studio Build Tools（C++）が必要です。Android SDK / NDK は不要です。

```powershell
.\scripts\build-windows.ps1          # desktop\build\compose\binaries\main\app\VfoDroid\VfoDroid.exe
.\scripts\build-windows.ps1 -Msi     # MSI インストーラーも作る
.\scripts\build-windows.ps1 -Test    # Rust / Kotlin のテストも実行する
```

`VfoDroid` フォルダごとコピーすれば、Java を入れていない PC でも動きます。

### Android 版との操作の違い

| Android | Windows |
| --- | --- |
| ピンチズーム | マウスホイール（カーソル位置が中心）。`Shift` + ホイールで表示範囲を移動 |
| VFO ドラッグ・タップ同調・ダブルタップ | ドラッグ・クリック・ダブルクリック |
| バックグラウンド受信（通知） | 受信中にウィンドウを閉じるとタスクトレイで受信を継続。停止・終了はトレイアイコンの右クリックから |
| 画面向きの固定 | 縦 1 ペイン / 横 2 ペインのレイアウト固定（自動ではウィンドウの縦横比で切替） |
| 画面消灯の抑止 | 画面消灯の抑止に加え、受信中はスリープも抑止 |
| USB アクセスの許可 | WinUSB ドライバーの有無 |
| ドングルを挿すとアプリが起動 | 非対応。起動中に挿せば自動で認識 |

設定と録音は `%LOCALAPPDATA%\VfoDroid` に保存されます。録音の保存先は設定タブで変更できます。

---

## ビルド要件（Android 版）

- **JDK 17**
- **Android SDK**（`compileSdk = 35`, `minSdk = 27`, `targetSdk = 27`）
- **Android NDK**（例: NDK r27 / `27.2.12479018` 以降）
- **Rust toolchain**（`aarch64-linux-android`, `armv7-linux-androideabi` ターゲット追加済み）

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi
```

---

## ビルド手順（Android 版）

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

## スマホだけでビルドする（Termux）

64bit の Android 端末なら、PC も NDK も使わずに編集・ビルドできます。Termux は F-Droid 版か GitHub 版を使ってください。APK は arm64 専用になります。

```bash
bash scripts/termux/setup.sh     # 初回のみ。SDK ライセンスへの同意が必要
bash scripts/termux/build.sh     # APK をビルド（--test でテストも実行）
bash scripts/termux/install.sh   # root で上書きインストールして起動（--watch でビルドのたびに自動）
```

`install.sh` は Termux 本体で実行します（proot の中では `su` を使えません）。PC でビルドしたアプリに上書きするには、同じ `debug.keystore` を Termux の `~/.android/` に置いてからビルドします。

Claude Code で直しながら使う場合は、Termux のセッションを 2 つ開きます（画面左端から右へスワイプ → NEW SESSION）。

```bash
bash scripts/termux/install.sh --watch   # セッション 1: ビルドのたびに自動で再インストール
bash scripts/termux/claude.sh            # セッション 2: Claude Code を起動（初回は Debian ごと導入）
```

---

## 法令上の注意（日本国内）

電波法第 59 条により、特定の相手方に対して行われる無線通信を傍受してその存在や内容を第三者に漏らし、または窃用することは法律で禁じられています。技術検証および関連法規を遵守した範囲でご利用ください。

---

## ライセンス

本プロジェクトは **GNU General Public License v3.0 or later (GPL-3.0-or-later)** の下で公開されています。詳細は [`LICENSE`](LICENSE) をご覧ください。

同梱・利用しているサードパーティ製ソフトウェアおよびデザインシステム（`soltia48/jr-conventional-line-radio-receiver` [MIT], `soltia48/mcelp-codec` [MIT], `osmocom/rtl-sdr` [GPL-2.0-or-later], `unslop` [CC BY 4.0] 等）の著作権表記とライセンス全文は [`THIRD_PARTY_LICENSES.md`](THIRD_PARTY_LICENSES.md) に記載しています。
