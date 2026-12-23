#!/data/data/com.termux/files/usr/bin/bash
# スマホ上で debug APK をビルドする。
#   build.sh          Rust と Kotlin をビルド
#   build.sh --test   Rust と Kotlin のテストも実行
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/env.sh"

run_tests=0
case "${1:-}" in
  "") ;;
  --test) run_tests=1 ;;
  *) echo "使い方: build.sh [--test]" >&2; exit 2 ;;
esac

TARGET=aarch64-linux-android
# Termux の clang は Android 向けなので NDK は不要。minSdk に合わせて API 27 を指定する。
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TERMUX_PREFIX/bin/clang"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=--target=aarch64-linux-android27 -C link-arg=-Wl,-z,max-page-size=16384"

cd "$ROOT_DIR/native"
if [ "$run_tests" = 1 ]; then
  CARGO_PROFILE_TEST_OPT_LEVEL=2 cargo test --target "$TARGET" -p bandscope-engine
fi
cargo build --release --target "$TARGET" -p bandscope-engine

SO="target/$TARGET/release/libbandscope_engine.so"
# Termux 専用ライブラリに依存した .so はアプリ内で読み込めないので、ここで止める。
needed="$(readelf -d "$SO" | sed -n 's/.*(NEEDED).*\[\(.*\)\].*/\1/p')"
for lib in $needed; do
  case "$lib" in
    libc.so|libm.so|libdl.so|liblog.so) ;;
    *) echo "アプリで使えない依存があります: $lib" >&2; exit 1 ;;
  esac
done

JNI="$ROOT_DIR/app/src/main/jniLibs"
mkdir -p "$JNI/arm64-v8a"
cp -f "$SO" "$JNI/arm64-v8a/"

cd "$ROOT_DIR"
tasks=(assembleDebug)
if [ "$run_tests" = 1 ]; then tasks=(testDebugUnitTest assembleDebug); fi
# SDK 同梱の aapt2 は x86_64 用なので Termux 版に差し替える。
bash ./gradlew "${tasks[@]}" --no-daemon \
  -Pandroid.aapt2FromMavenOverride="$TERMUX_PREFIX/bin/aapt2" \
  -Dorg.gradle.jvmargs="-Xmx2048m -Dfile.encoding=UTF-8" \
  -Dorg.gradle.vfs.watch=false \
  -Pkotlin.compiler.execution.strategy=in-process
ls -lh "$APK"
date +%s%N > "$READY"
echo "ビルド完了。install.sh --watch を動かしていれば自動で入ります。"
