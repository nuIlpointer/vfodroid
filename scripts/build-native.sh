#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
NATIVE_DIR="$ROOT_DIR/native"
JNI_DIR="$ROOT_DIR/app/src/main/jniLibs"

resolve_ndk() {
  if [[ -n "${ANDROID_NDK_HOME:-}" && -d "$ANDROID_NDK_HOME" ]]; then
    echo "$ANDROID_NDK_HOME"
    return
  fi
  if [[ -n "${ANDROID_NDK_ROOT:-}" && -d "$ANDROID_NDK_ROOT" ]]; then
    echo "$ANDROID_NDK_ROOT"
    return
  fi
  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
  if [[ -d "$sdk/ndk" ]]; then
    local latest
    latest="$(ls -1 "$sdk/ndk" | sort -V | tail -n 1 || true)"
    if [[ -n "$latest" && -d "$sdk/ndk/$latest" ]]; then
      echo "$sdk/ndk/$latest"
      return
    fi
  fi
  echo "Android NDK not found. Set ANDROID_NDK_HOME or install NDK via Android SDK Manager." >&2
  exit 1
}

NDK_DIR="$(resolve_ndk)"
case "$(uname -s)" in
  Darwin*) HOST_TAG="darwin-x86_64" ;;
  *)       HOST_TAG="linux-x86_64" ;;
esac
BIN_DIR="$NDK_DIR/toolchains/llvm/prebuilt/$HOST_TAG/bin"
if [[ ! -d "$BIN_DIR" && "$HOST_TAG" == "darwin-x86_64" && -d "$NDK_DIR/toolchains/llvm/prebuilt/darwin-arm64/bin" ]]; then
  BIN_DIR="$NDK_DIR/toolchains/llvm/prebuilt/darwin-arm64/bin"
fi

export CARGO_TARGET_AARCH64_LINUX_ANDROID_AR="$BIN_DIR/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$BIN_DIR/aarch64-linux-android27-clang"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_AR="$BIN_DIR/llvm-ar"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$BIN_DIR/armv7a-linux-androideabi27-clang"

cd "$NATIVE_DIR"
echo "Using Android NDK: $NDK_DIR"
cargo build --release --target aarch64-linux-android -p bandscope-engine
cargo build --release --target armv7-linux-androideabi -p bandscope-engine

mkdir -p "$JNI_DIR/arm64-v8a" "$JNI_DIR/armeabi-v7a"
cp -f "$NATIVE_DIR/target/aarch64-linux-android/release/libbandscope_engine.so" "$JNI_DIR/arm64-v8a/libbandscope_engine.so"
cp -f "$NATIVE_DIR/target/armv7-linux-androideabi/release/libbandscope_engine.so" "$JNI_DIR/armeabi-v7a/libbandscope_engine.so"
ls -lh "$JNI_DIR/arm64-v8a/libbandscope_engine.so" "$JNI_DIR/armeabi-v7a/libbandscope_engine.so"
