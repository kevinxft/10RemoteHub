#!/usr/bin/env bash
# Cross-compile `remotehub-ffi` (JNI) and `remotehub-rootd` (optional Root evdev/uinput daemon)
# into Android jniLibs (.so) for arm64-v8a.

set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
V1_DIR="$(cd "${SCRIPT_DIR}/../../.." && pwd)"
JNI_OUT="${V1_DIR}/apps/android/app/src/main/jniLibs/arm64-v8a"
mkdir -p "${JNI_OUT}"

unset RUSTFLAGS
export CARGO_ENCODED_RUSTFLAGS="--remap-path-prefix=${HOME}=/home"$'\x1f'"--remap-path-prefix=${V1_DIR}=/src"

cd "${V1_DIR}"
if command -v cargo-ndk >/dev/null 2>&1; then
  cargo ndk -t arm64-v8a -o "${V1_DIR}/apps/android/app/src/main/jniLibs" build --release -p remotehub-ffi --lib
  cargo ndk -t arm64-v8a build --release -p remotehub-hal-linux --bin remotehub-rootd
  cp target/aarch64-linux-android/release/remotehub-rootd "${JNI_OUT}/libremotehub_rootd.so"
else
  : "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME or install cargo-ndk}"
  HOST_TAG="$(uname -s | tr '[:upper:]' '[:lower:]')-$(uname -m)"
  NDK_BIN="${ANDROID_NDK_HOME}/toolchains/llvm/prebuilt/${HOST_TAG}/bin"
  [ -d "${NDK_BIN}" ] || NDK_BIN="$(find "${ANDROID_NDK_HOME}/toolchains/llvm/prebuilt" -maxdepth 2 -name bin -type d | head -n 1)"
  CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="${NDK_BIN}/aarch64-linux-android26-clang" \
  CARGO_TARGET_AARCH64_LINUX_ANDROID_AR="${NDK_BIN}/llvm-ar" \
  cargo build --release --target aarch64-linux-android -p remotehub-ffi --lib
  CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="${NDK_BIN}/aarch64-linux-android26-clang" \
  CARGO_TARGET_AARCH64_LINUX_ANDROID_AR="${NDK_BIN}/llvm-ar" \
  cargo build --release --target aarch64-linux-android -p remotehub-hal-linux --bin remotehub-rootd
  cp target/aarch64-linux-android/release/libremotehub_ffi.so "${JNI_OUT}/libremotehub_ffi.so"
  cp target/aarch64-linux-android/release/remotehub-rootd "${JNI_OUT}/libremotehub_rootd.so"
  if [ -x "${NDK_BIN}/llvm-strip" ]; then
    "${NDK_BIN}/llvm-strip" --strip-unneeded "${JNI_OUT}/libremotehub_ffi.so" "${JNI_OUT}/libremotehub_rootd.so"
  fi
fi

for so in "${JNI_OUT}/libremotehub_ffi.so" "${JNI_OUT}/libremotehub_rootd.so"; do
  if strings -a "${so}" | grep -qE "${HOME}|${V1_DIR}"; then
    echo "ERROR: ${so} still contains a local build-machine path" >&2
    exit 1
  fi
done
ls -lh "${JNI_OUT}"
