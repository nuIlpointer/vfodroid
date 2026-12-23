#!/data/data/com.termux/files/usr/bin/bash
# 初回だけ実行: ビルド環境一式を Termux に入れる (root 不要)。
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/env.sh"

if [ "$(uname -m)" != aarch64 ]; then
  echo "64bit (aarch64) の Termux が必要です: $(uname -m)" >&2
  exit 1
fi

case "${TERMUX_VERSION:-}" in
  googleplay*)
    echo "Google Play 版の Termux は aapt2 が古く openjdk-17 もないため使えません。" >&2
    echo "GitHub 版か F-Droid 版の Termux を入れてください。" >&2
    exit 1 ;;
esac

# 初期状態の libc++ などは古く、新しい aapt2 が起動しない。必ず全体を更新してから追加する。
pkg upgrade -y -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold
pkg install -y git rust clang binutils openjdk-17 aapt2 curl unzip proot-distro

aapt2 version  # 起動できなければここで止まる

SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
if [ ! -f "$SDKMANAGER" ]; then
  work="$(mktemp -d)"
  curl -fL -o "$work/tools.zip" \
    https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
  unzip -q "$work/tools.zip" -d "$work"
  mkdir -p "$ANDROID_HOME/cmdline-tools"
  mv "$work/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
  rm -rf "$work"
fi

echo "== Android SDK のライセンスを確認し、同意する場合は y を入力してください =="
bash "$SDKMANAGER" --sdk_root="$ANDROID_HOME" "platforms;android-35" "build-tools;34.0.0"

echo "完了。次: bash scripts/termux/build.sh"
