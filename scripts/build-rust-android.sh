#!/usr/bin/env bash
# Builds liblody_mobile_uniffi.so from Lody/apps/cli-rs/crates/lody-mobile-uniffi
# for arm64-v8a, armeabi-v7a, and x86_64 and generates + validates UniFFI 0.32.2 Kotlin bindings.
# Native .so outputs go to app/src/main/jniLibs/<abi>/ and Kotlin bindings go to
# app/build/generated/uniffi/kotlin/ (both gitignored; never committed to git).
set -euo pipefail

ANDROID_API="${ANDROID_API:-26}"
PROFILE="${CARGO_PROFILE:-release}"
LODY_REPO="${LODY_REPO_DIR:-${LODY_REPO_ROOT:-}}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ANDROID_REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
JNILIBS_OUT="${JNILIBS_OUT:-$ANDROID_REPO_ROOT/app/src/main/jniLibs}"
BINDINGS_OUT="${BINDINGS_OUT:-$ANDROID_REPO_ROOT/app/build/generated/uniffi/kotlin}"
ABIS_RAW="${ANDROID_ABIS:-arm64-v8a,armeabi-v7a,x86_64}"
BINDINGS_ONLY=0
SKIP_BINDINGS=0
DRY_RUN=0
BINDGEN_LIBRARY=""
VERIFY_BINDINGS_FILE=""

usage() {
  cat <<'EOF'
Usage: build-rust-android.sh [options]

Options:
  --lody-repo <path>        Path to Lody monorepo root containing apps/cli-rs/crates/lody-mobile-uniffi
                            (or set LODY_REPO_DIR env var)
  --jnilbs-out <path>       Output directory for Android ABI .so libraries
  --jniLibs-out <path>      (default: app/src/main/jniLibs)
  --bindings-out <path>     Output directory for UniFFI 0.32.2 Kotlin bindings
                            (default: app/build/generated/uniffi/kotlin)
  --abis <comma-list>       Android ABIs to compile (default: arm64-v8a,armeabi-v7a,x86_64)
  --library <path>          Explicit cdylib (.so/.dylib) path for --bindings-only
  --bindings-only           Skip cargo ndk build; generate & verify Kotlin bindings only
  --skip-bindings           Build .so libraries only; skip Kotlin binding generation
  --verify-bindings <path>  Verify an existing UniFFI Kotlin bindings file and exit
  --debug                   Build debug profile instead of release
  --dry-run                 Print resolved paths and commands without executing
  -h, --help                Show this help message
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --lody-repo)
      LODY_REPO="$2"
      shift 2
      ;;
    --jnilbs-out|--jniLibs-out)
      JNILIBS_OUT="$2"
      shift 2
      ;;
    --bindings-out)
      BINDINGS_OUT="$2"
      shift 2
      ;;
    --abis)
      ABIS_RAW="$2"
      shift 2
      ;;
    --library)
      BINDGEN_LIBRARY="$2"
      shift 2
      ;;
    --bindings-only)
      BINDINGS_ONLY=1
      shift
      ;;
    --skip-bindings)
      SKIP_BINDINGS=1
      shift
      ;;
    --verify-bindings)
      if [[ $# -lt 2 || -z "${2:-}" ]]; then
        echo "ERROR: --verify-bindings requires a file path." >&2
        usage >&2
        exit 2
      fi
      VERIFY_BINDINGS_FILE="$2"
      shift 2
      ;;
    --debug)
      PROFILE="debug"
      shift
      ;;
    --dry-run)
      DRY_RUN=1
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

verify_generated_bindings() {
  local kt_file="$1"
  if [[ ! -s "$kt_file" ]]; then
    echo "ERROR: Expected UniFFI Kotlin file missing: $kt_file" >&2
    exit 1
  fi
  local required_symbols=(
    'class MobileLodyClient'
    'class MobileProductionConfig'
    'fun `openMobileLodyClientProduction`'
    'sealed class MobileE2eeState'
    'sealed class MobileClientEventKind'
    'class MobileClientException'
    'interface MobileAuthBridge'
    'interface MobileKekCustodyBridge'
    'interface MobilePasskeyBridge'
    'interface MobileEventListener'
    'interface MobileTodayEventListener'
    'sealed class MobileTodayCommand'
    'sealed class MobileTodayEvent'
    'fun `start`'
    'fun `suspend`'
    'fun `resume`'
    'fun `trimMemory`'
    'fun `stop`'
    'fun `executeJson`'
    'fun `verifyPlaintextWorkspace`'
    'fun `setTodayEventListener`'
    'fun `todayListDates`'
    'fun `todayOpenPage`'
    'fun `todayClosePage`'
    'fun `todayCloseAll`'
    'fun `todayGetSubtree`'
    'enum class MobileTodayNodeKind'
    'class MobileTodayImage'
    'fun `todayResolveImage`'
    'fun `todayImageDisplayBoxFor`'
    'fun `todayNodeLink`'
    'fun `todayCommand`'
    'fun `todayExtract`'
    'fun `todayAppendSession`'
  )
  local missing=0
  for sym in "${required_symbols[@]}"; do
    if ! grep -qF "$sym" "$kt_file"; then
      echo "ERROR: Missing expected UniFFI Kotlin symbol: $sym" >&2
      missing=1
    fi
  done
  if [[ "$missing" -ne 0 ]]; then
    exit 1
  fi
  echo "==> Verified all ${#required_symbols[@]} UniFFI 0.32.2 Kotlin symbols in $kt_file"
}

if [[ -n "$VERIFY_BINDINGS_FILE" ]]; then
  verify_generated_bindings "$VERIFY_BINDINGS_FILE"
  exit 0
fi

if [[ -z "$LODY_REPO" ]]; then
  for candidate in \
    "$ANDROID_REPO_ROOT/../Lody" \
    "$ANDROID_REPO_ROOT/../../Lody" \
    "$(dirname "$ANDROID_REPO_ROOT")/Lody"; do
    if [[ -d "$candidate/apps/cli-rs/crates/lody-mobile-uniffi" ]]; then
      LODY_REPO="$(cd "$candidate" && pwd)"
      break
    fi
  done
fi

if [[ -z "$LODY_REPO" || ! -d "$LODY_REPO/apps/cli-rs/crates/lody-mobile-uniffi" ]]; then
  echo "ERROR: Could not locate Lody/apps/cli-rs/crates/lody-mobile-uniffi." >&2
  echo "Pass --lody-repo <path-to-Lody> or set LODY_REPO_DIR." >&2
  exit 1
fi

CLI_RS_DIR="$LODY_REPO/apps/cli-rs"
CRATE_DIR="$CLI_RS_DIR/crates/lody-mobile-uniffi"
CRATE_TARGET_DIR="${CARGO_TARGET_DIR:-$CLI_RS_DIR/target}"

IFS=',' read -r -a REQUESTED_ABIS <<<"$ABIS_RAW"

abi_to_triple() {
  case "$1" in
    arm64-v8a) echo "aarch64-linux-android" ;;
    armeabi-v7a) echo "armv7-linux-androideabi" ;;
    x86_64) echo "x86_64-linux-android" ;;
    x86) echo "i686-linux-android" ;;
    *)
      echo "ERROR: Unsupported Android ABI '$1' (expected arm64-v8a, armeabi-v7a, x86_64)." >&2
      exit 2
      ;;
  esac
}

echo "==> Lody repo:      $LODY_REPO"
echo "==> Crate dir:      $CRATE_DIR"
echo "==> Profile:        $PROFILE"
echo "==> Android API:    $ANDROID_API"
echo "==> ABIs:           ${REQUESTED_ABIS[*]}"
echo "==> jniLibs out:    $JNILIBS_OUT"
echo "==> Kotlin out:     $BINDINGS_OUT"

if [[ "$DRY_RUN" -eq 1 ]]; then
  echo "==> Dry run complete."
  exit 0
fi

command -v cargo >/dev/null 2>&1 || {
  echo "ERROR: cargo not found in PATH." >&2
  exit 1
}

TARGET_SUBDIR="debug"
CARGO_PROFILE_ARGS=()
if [[ "$PROFILE" == "release" ]]; then
  TARGET_SUBDIR="release"
  CARGO_PROFILE_ARGS+=(--release)
fi

HOST_EXT="so"
if [[ "$(uname -s)" == "Darwin" ]]; then
  HOST_EXT="dylib"
fi

if [[ "$BINDINGS_ONLY" -eq 0 ]]; then
  if ! cargo ndk --version >/dev/null 2>&1; then
    echo "ERROR: cargo-ndk is required to build Android .so targets. Install via 'cargo install cargo-ndk'." >&2
    exit 1
  fi
  command -v rustup >/dev/null 2>&1 || {
    echo "ERROR: rustup not found in PATH." >&2
    exit 1
  }
  INSTALLED_TARGETS="$(rustup target list --installed)"
  for abi in "${REQUESTED_ABIS[@]}"; do
    triple="$(abi_to_triple "$abi")"
    if ! grep -qx "$triple" <<<"$INSTALLED_TARGETS"; then
      echo "ERROR: Rust target '$triple' is not installed. Run: rustup target add $triple" >&2
      exit 1
    fi
  done

  NDK_ARGS=(ndk -P "$ANDROID_API" -o "$JNILIBS_OUT")
  for abi in "${REQUESTED_ABIS[@]}"; do
    NDK_ARGS+=(-t "$abi")
  done

  echo "==> Building liblody_mobile_uniffi.so for ${REQUESTED_ABIS[*]} ($PROFILE)..."
  (
    cd "$CLI_RS_DIR"
    cargo "${NDK_ARGS[@]}" build -p lody-mobile-uniffi ${CARGO_PROFILE_ARGS[@]+"${CARGO_PROFILE_ARGS[@]}"}
  )

  for abi in "${REQUESTED_ABIS[@]}"; do
    so_path="$JNILIBS_OUT/$abi/liblody_mobile_uniffi.so"
    if [[ ! -s "$so_path" ]]; then
      echo "ERROR: Expected shared library missing: $so_path" >&2
      exit 1
    fi
    if [[ -z "$BINDGEN_LIBRARY" ]]; then
      BINDGEN_LIBRARY="$so_path"
    fi
  done
fi

if [[ "$SKIP_BINDINGS" -eq 0 ]]; then
  if [[ -z "$BINDGEN_LIBRARY" ]]; then
    for candidate in \
      "$JNILIBS_OUT/arm64-v8a/liblody_mobile_uniffi.so" \
      "$CRATE_TARGET_DIR/$TARGET_SUBDIR/liblody_mobile_uniffi.$HOST_EXT" \
      "$CRATE_TARGET_DIR/debug/liblody_mobile_uniffi.$HOST_EXT" \
      "$CRATE_TARGET_DIR/release/liblody_mobile_uniffi.$HOST_EXT"; do
      if [[ -s "$candidate" ]]; then
        BINDGEN_LIBRARY="$candidate"
        break
      fi
    done
  fi

  if [[ -z "$BINDGEN_LIBRARY" || ! -s "$BINDGEN_LIBRARY" ]]; then
    echo "==> Building host cdylib for uniffi-bindgen inspection..."
    (
      cd "$CLI_RS_DIR"
      cargo build -p lody-mobile-uniffi
    )
    BINDGEN_LIBRARY="$CRATE_TARGET_DIR/debug/liblody_mobile_uniffi.$HOST_EXT"
  fi

  if [[ ! -s "$BINDGEN_LIBRARY" ]]; then
    echo "ERROR: Native library for UniFFI binding generation not found." >&2
    exit 1
  fi

  WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/lody-uniffi-android.XXXXXX")"
  trap 'rm -rf "$WORK_DIR"' EXIT

  # Rename Throwable.message collision in UniFFI 0.32.2 generated Kotlin exception subclass.
  cat >"$WORK_DIR/uniffi-android.toml" <<'EOF'
[crates.lody_mobile_uniffi.bindings.kotlin]
# Use the SDK-gated system cleaner and the JNA fallback on older Android devices.
android_cleaner = true
rename = { "MobileClientError.Failed.message" = "detail" }
EOF

  mkdir -p "$BINDINGS_OUT"
  echo "==> Generating UniFFI 0.32.2 Kotlin bindings from $BINDGEN_LIBRARY..."
  (
    cd "$CLI_RS_DIR"
    cargo run -p lody-mobile-uniffi --features bindgen-cli --bin uniffi-bindgen -- \
      generate \
      --library "$BINDGEN_LIBRARY" \
      --language kotlin \
      --config "$WORK_DIR/uniffi-android.toml" \
      --no-format \
      --out-dir "$BINDINGS_OUT"
  )

  KT_FILE="$BINDINGS_OUT/uniffi/lody_mobile_uniffi/lody_mobile_uniffi.kt"
  verify_generated_bindings "$KT_FILE"
  echo "==> UniFFI Kotlin bindings written to $KT_FILE"
fi

echo "==> Done."
