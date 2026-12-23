# 共通設定。Termux本体と、その中のproot-distro (Claude Code) の両方から読み込む。
export TERMUX_PREFIX=/data/data/com.termux/files/usr
if [ ! -d "$TERMUX_PREFIX" ]; then
  echo "Termux が見つかりません。スマホの Termux で実行してください。" >&2
  exit 1
fi
TERMUX_HOME=/data/data/com.termux/files/home
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
export ANDROID_HOME="$TERMUX_HOME/android-sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export JAVA_HOME="$TERMUX_PREFIX/lib/jvm/java-17-openjdk"
export PATH="$JAVA_HOME/bin:$TERMUX_PREFIX/bin:$PATH"
# proot 内の root ホームと混ざらないよう、キャッシュと署名鍵は Termux 側に固定する。
export CARGO_HOME="$TERMUX_HOME/.cargo"
export GRADLE_USER_HOME="$TERMUX_HOME/.gradle"
export ANDROID_USER_HOME="$TERMUX_HOME/.android"
export TMPDIR="$TERMUX_PREFIX/tmp"
# ビルドが最後まで通ったときだけ更新される印。install.sh --watch が見る。
READY="$ROOT_DIR/app/build/termux-ready"
APK="$ROOT_DIR/app/build/outputs/apk/debug/VfoDroid-v1.0.0-debug.apk"
