#!/usr/bin/env bash
set -euo pipefail

# Builds lody-mobile-uniffi for Android ABIs via cargo-ndk and regenerates
# UniFFI Kotlin bindings without committing large .so artifacts into git.
#
# Usage:
#   ./scripts/build-rust-uniffi.sh [--cli-rs-dir <path>] [--targets arm64-v8a,armeabi-v7a,x86_64] [--profile release|debug] [--bindings-only]

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ANDROID_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
CLI_RS_DIR="${LODY_CLI_RS_DIR:-}"
TARGETS="arm64-v8a,armeabi-v7a,x86_64"
PROFILE="release"
MIN_SDK="26"
BINDINGS_ONLY=0
BINDINGS_OUT="$ANDROID_ROOT/app/build/generated/uniffi/kotlin"

usage() {
  cat <<'EOF'
Usage: build-rust-uniffi.sh [options]

Options:
  --cli-rs-dir <path>   Path to Lody apps/cli-rs workspace (default: auto-detect)
  --targets <abis>      Comma-separated Android ABIs (default: arm64-v8a,armeabi-v7a,x86_64)
  --profile <mode>      Cargo profile: release or debug (default: release)
  --min-sdk <api>       Android minSdk passed to cargo-ndk (default: 26)
  --bindings-out <dir>  Output directory for generated UniFFI Kotlin bindings
  --bindings-only       Skip cargo-ndk .so build and only generate Kotlin bindings from host build
  -h, --help            Show this help message
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --cli-rs-dir)
      CLI_RS_DIR="$2"
      shift 2
      ;;
    --targets)
      TARGETS="$2"
      shift 2
      ;;
    --profile)
      PROFILE="$2"
      shift 2
      ;;
    --min-sdk)
      MIN_SDK="$2"
      shift 2
      ;;
    --bindings-out)
      BINDINGS_OUT="$2"
      shift 2
      ;;
    --bindings-only)
      BINDINGS_ONLY=1
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

if [[ -z "$CLI_RS_DIR" ]]; then
  for candidate in \
    "$ANDROID_ROOT/../../apps/cli-rs" \
    "$ANDROID_ROOT/../Lody/apps/cli-rs" \
    "$ANDROID_ROOT/../../../Lody/apps/cli-rs"; do
    if [[ -f "$candidate/crates/lody-mobile-uniffi/Cargo.toml" ]]; then
      CLI_RS_DIR="$(cd "$candidate" && pwd)"
      break
    fi
  done
fi

if [[ -z "$CLI_RS_DIR" || ! -f "$CLI_RS_DIR/crates/lody-mobile-uniffi/Cargo.toml" ]]; then
  echo "ERROR: Could not locate apps/cli-rs/crates/lody-mobile-uniffi. Pass --cli-rs-dir or set LODY_CLI_RS_DIR." >&2
  exit 1
fi

if ! command -v cargo >/dev/null 2>&1; then
  echo "ERROR: cargo is required on PATH." >&2
  exit 1
fi

JNILIBS_DIR="$ANDROID_ROOT/app/src/main/jniLibs"

cd "$CLI_RS_DIR"

if [[ "$BINDINGS_ONLY" -eq 0 ]]; then
  if ! command -v cargo-ndk >/dev/null 2>&1 && ! cargo ndk --version >/dev/null 2>&1; then
    echo "ERROR: cargo-ndk is required (cargo install cargo-ndk). Use --bindings-only to skip .so compilation." >&2
    exit 1
  fi

  mkdir -p "$JNILIBS_DIR"
  NDK_ARGS=()
  IFS=',' read -r -a ABI_LIST <<< "$TARGETS"
  for abi in "${ABI_LIST[@]}"; do
    abi_trimmed="$(echo "$abi" | xargs)"
    if [[ -n "$abi_trimmed" ]]; then
      NDK_ARGS+=(-t "$abi_trimmed")
    fi
  done

  CARGO_ARGS=(ndk "${NDK_ARGS[@]}" -P "$MIN_SDK" -o "$JNILIBS_DIR" build -p lody-mobile-uniffi)
  if [[ "$PROFILE" == "release" ]]; then
    CARGO_ARGS+=(--release)
  fi

  echo "==> Building lody-mobile-uniffi Android libraries ($TARGETS, $PROFILE)..."
  cargo "${CARGO_ARGS[@]}"
fi

echo "==> Building host lody-mobile-uniffi library for UniFFI bindgen..."
cargo build -p lody-mobile-uniffi

HOST_LIB=""
for candidate in \
  "$CLI_RS_DIR/target/debug/liblody_mobile_uniffi.dylib" \
  "$CLI_RS_DIR/target/debug/liblody_mobile_uniffi.so" \
  "$CLI_RS_DIR/target/debug/lody_mobile_uniffi.dll"; do
  if [[ -f "$candidate" ]]; then
    HOST_LIB="$candidate"
    break
  fi
done

if [[ -z "$HOST_LIB" ]]; then
  echo "ERROR: Could not locate host liblody_mobile_uniffi library in $CLI_RS_DIR/target/debug" >&2
  exit 1
fi

mkdir -p "$BINDINGS_OUT"
echo "==> Generating UniFFI Kotlin bindings into $BINDINGS_OUT..."
cargo run -p lody-mobile-uniffi --features bindgen-cli --bin uniffi-bindgen -- \
  generate \
  --library "$HOST_LIB" \
  --language kotlin \
  --out-dir "$BINDINGS_OUT" \
  --no-format

GENERATED_KT="$BINDINGS_OUT/uniffi/lody_mobile_uniffi/lody_mobile_uniffi.kt"
if [[ ! -s "$GENERATED_KT" ]]; then
  echo "ERROR: Expected generated Kotlin bindings missing or empty: $GENERATED_KT" >&2
  exit 1
fi

echo "==> UniFFI Kotlin bindings generated at: $GENERATED_KT"
if [[ "$BINDINGS_ONLY" -eq 0 ]]; then
  echo "==> Android JNI libraries staged under: $JNILIBS_DIR"
fi
