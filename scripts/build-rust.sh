#!/usr/bin/env bash
# Builds the zero-dependency Rust native lyrics core (`liblyricsync_core.so`)
# for Android ABIs (arm64-v8a, armeabi-v7a, x86_64) and optionally the host JVM
# (used by `./gradlew testDebugUnitTest`).
#
# Usage:
#   scripts/build-rust.sh            # builds Android ABIs + host test lib
#   scripts/build-rust.sh --host     # builds host test lib only
#   scripts/build-rust.sh --android  # builds Android ABIs only
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CRATE_DIR="${ROOT_DIR}/rust-core"
ANDROID_OUT="${ROOT_DIR}/app/build/rustJniLibs"
HOST_OUT="${ROOT_DIR}/app/build/rustHostLib"

BUILD_HOST=1
BUILD_ANDROID=1
for arg in "$@"; do
  case "$arg" in
    --host) BUILD_ANDROID=0 ;;
    --android) BUILD_HOST=0 ;;
  esac
done

if ! command -v cargo >/dev/null 2>&1; then
  echo "ERROR: cargo not found on PATH" >&2
  exit 1
fi

find_ndk() {
  if [[ -n "${ANDROID_NDK_HOME:-}" && -d "${ANDROID_NDK_HOME}/toolchains/llvm/prebuilt" ]]; then
    echo "${ANDROID_NDK_HOME}"
    return 0
  fi
  if [[ -n "${ANDROID_NDK_ROOT:-}" && -d "${ANDROID_NDK_ROOT}/toolchains/llvm/prebuilt" ]]; then
    echo "${ANDROID_NDK_ROOT}"
    return 0
  fi
  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}"
  if [[ -d "${sdk}/ndk" ]]; then
    local latest
    latest="$(ls -1 "${sdk}/ndk" | sort -V | tail -n 1)"
    if [[ -n "${latest}" && -d "${sdk}/ndk/${latest}/toolchains/llvm/prebuilt" ]]; then
      echo "${sdk}/ndk/${latest}"
      return 0
    fi
  fi
  return 1
}

if [[ "${BUILD_HOST}" -eq 1 ]]; then
  echo "==> Building Rust host native library for JVM unit tests..."
  cargo build --manifest-path "${CRATE_DIR}/Cargo.toml" --release
  mkdir -p "${HOST_OUT}"
  if [[ -f "${CRATE_DIR}/target/release/liblyricsync_core.so" ]]; then
    cp "${CRATE_DIR}/target/release/liblyricsync_core.so" "${HOST_OUT}/liblyricsync_core.so"
  elif [[ -f "${CRATE_DIR}/target/release/liblyricsync_core.dylib" ]]; then
    cp "${CRATE_DIR}/target/release/liblyricsync_core.dylib" "${HOST_OUT}/liblyricsync_core.dylib"
  elif [[ -f "${CRATE_DIR}/target/release/lyricsync_core.dll" ]]; then
    cp "${CRATE_DIR}/target/release/lyricsync_core.dll" "${HOST_OUT}/lyricsync_core.dll"
  fi
  ls -lh "${HOST_OUT}/"
fi

if [[ "${BUILD_ANDROID}" -eq 1 ]]; then
  NDK_DIR="$(find_ndk)" || {
    echo "ERROR: Android NDK not found. Set ANDROID_NDK_HOME or install NDK under \$ANDROID_HOME/ndk." >&2
    exit 1
  }
  HOST_TAG="$(ls -1 "${NDK_DIR}/toolchains/llvm/prebuilt" | head -n 1)"
  LLVM_BIN="${NDK_DIR}/toolchains/llvm/prebuilt/${HOST_TAG}/bin"
  echo "==> Using Android NDK: ${NDK_DIR} (${HOST_TAG})"

  build_abi() {
    local target="$1"
    local abi="$2"
    local linker="$3"
    local env_var="$4"

    echo "==> Building ${abi} (${target})..."
    # Pass -Wl,-z,max-page-size=16384 for Android 15+ 16KB page-size alignment compliance,
    # --gc-sections and --version-script so only JNI Java_* entrypoints are exported.
    env \
      "${env_var}=${LLVM_BIN}/${linker}" \
      "RUSTFLAGS=-C link-arg=-Wl,--gc-sections -C link-arg=-Wl,--version-script=${CRATE_DIR}/exports.map -C link-arg=-Wl,-z,max-page-size=16384" \
      cargo build --manifest-path "${CRATE_DIR}/Cargo.toml" --release --target "${target}"

    mkdir -p "${ANDROID_OUT}/${abi}"
    cp "${CRATE_DIR}/target/${target}/release/liblyricsync_core.so" "${ANDROID_OUT}/${abi}/liblyricsync_core.so"
    if [[ -x "${LLVM_BIN}/llvm-strip" ]]; then
      "${LLVM_BIN}/llvm-strip" --strip-all "${ANDROID_OUT}/${abi}/liblyricsync_core.so"
    fi
  }

  build_abi "aarch64-linux-android" "arm64-v8a" "aarch64-linux-android26-clang" "CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"
  build_abi "armv7-linux-androideabi" "armeabi-v7a" "armv7a-linux-androideabi26-clang" "CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER"
  build_abi "x86_64-linux-android" "x86_64" "x86_64-linux-android26-clang" "CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER"

  echo "==> Android Rust .so sizes:"
  ls -lh "${ANDROID_OUT}"/*/liblyricsync_core.so
fi
