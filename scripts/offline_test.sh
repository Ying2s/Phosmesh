#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

# Export local offline toolchain environment without altering standard Cargo/Gradle caches.
export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-27-openjdk}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/.local/share/android-sdk}"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"
export PATH="$HOME/.cargo/bin:$ANDROID_HOME/platform-tools:$PATH"
export CARGO_NET_OFFLINE=true
export KOTLIN_CLI_NO_WELCOME_BANNER=1
export PYTHONUNBUFFERED=1

# Clear proxy variables so disconnecting VPN/network does not stall offline runs.
unset http_proxy https_proxy HTTP_PROXY HTTPS_PROXY all_proxy ALL_PROXY

REDROID_IMAGE_DIGEST="sha256:81889852444606824d33eb0232fa5813bce3f0993afe871785120af0d7c991ad"
QUALITY_CACHE_DIR="$HOME/.local/share/dian/quality"
SIGNING_DIR="$HOME/.local/share/phosmesh/signing"
BASELINE_APK="$ROOT/target/release-verification/baseline-v1-debug.apk"
TS="$(date +%Y%m%d-%H%M%S)"

usage() {
  cat <<'EOF'
Usage: ./scripts/offline_test.sh <command> [args...]

Offline test runner delegating cleanly to scripts/quality.py.
Standard ~/.cargo and ~/.gradle caches are preserved; proxy variables are unset.

Commands:
  preflight                     Read-only check of all offline tools, caches, SDK/NDK,
                                advisory DB, signing assets, baseline APK, and Redroid image.
  dev [args...]                 Run `git diff --check` then `python3 scripts/quality.py dev`.
  check [args...]               Run `git diff --check` then `python3 scripts/quality.py check`.
  ci [args...]                  Run `git diff --check` then `python3 scripts/quality.py ci`.
  release                       Build and verify the signed four-ABI Release APK.
  drag-release               Check drag release frames, persistence, undo and single-node momentum.
  device [quality args...]      Verify no mutation run active & ADB ready, then run `device`.
                                Supports e.g. `--phase media`.
  study                        Run study and related regressions with cached APKs on Redroid.
  release-upgrade [args...]     Verify local Redroid image, baseline APK, and signing key,
                                then run isolated `release-upgrade`.
  mutate <name> [--iterate]     Normalize `mutate-` prefix and run mutation gate.
                                Names: write, transactions, workspace, editor, resolution,
                                graph, geometry, canvas, recycle, backup, tags, draft,
                                publication, recycle-execution.
  all                           Serial full gate: `git diff --check` -> `ci` -> `device` ->
                                installed APK SHA-256 readback -> `release-upgrade`.
  gate <quality-gate> [args...] Direct pass-through to `python3 scripts/quality.py`.
  help, -h, --help              Show this help text.

Examples:
  ./scripts/offline_test.sh preflight
  ./scripts/offline_test.sh check
  ./scripts/offline_test.sh device --phase media
  ./scripts/offline_test.sh study
  ./scripts/offline_test.sh mutate tags --iterate
  ./scripts/offline_test.sh all
EOF
}

log_file_for() {
  mkdir -p "$ROOT/target/quality"
  printf '%s/target/quality/offline-test-%s-%s.log\n' "$ROOT" "$1" "$TS"
}

run_logged() {
  local label="$1"
  shift
  local logfile
  logfile="$(log_file_for "$label")"
  echo "[offline_test] log: $logfile"
  "$@" 2>&1 | tee "$logfile"
}

check_no_concurrent_mutants() {
  if pgrep -f '[c]argo-mutants' >/dev/null 2>&1; then
    echo "ERROR: cargo-mutants is currently running; wait for it to finish before running Android/device gates." >&2
    return 1
  fi
}

check_no_concurrent_device_or_release() {
  if pgrep -f 'scripts/quality\.py (device|drag-release|release-upgrade)' >/dev/null 2>&1; then
    echo "ERROR: device or release-upgrade gate is currently running; avoid launching concurrent Cargo workloads." >&2
    return 1
  fi
}

resolve_adb_serial() {
  if [[ -n "${ANDROID_SERIAL:-}" ]]; then
    if adb -s "$ANDROID_SERIAL" get-state 2>/dev/null | grep -qx 'device'; then
      printf '%s\n' "$ANDROID_SERIAL"
      return 0
    fi
    return 1
  fi
  if adb -s emulator-5554 get-state 2>/dev/null | grep -qx 'device'; then
    printf 'emulator-5554\n'
    return 0
  fi
  local first
  first="$(adb devices 2>/dev/null | awk 'NR>1 && $2=="device" {print $1; exit}')"
  if [[ -n "$first" ]]; then
    printf '%s\n' "$first"
    return 0
  fi
  return 1
}

ensure_adb_device() {
  local serial
  if ! serial="$(resolve_adb_serial)"; then
    echo "ERROR: No online Android 15 ADB device detected." >&2
    echo "Hint: docker start dian-android15 && adb connect 127.0.0.1:5555" >&2
    return 1
  fi
  echo "[offline_test] ADB device ready: $serial"
}

ensure_release_upgrade_prereqs() {
  if ! command -v docker >/dev/null 2>&1 || ! docker info >/dev/null 2>&1; then
    echo "ERROR: Docker CLI or daemon is unavailable for isolated release-upgrade." >&2
    return 1
  fi
  if ! docker images --digests --no-trunc --format '{{.Repository}} {{.Tag}} {{.Digest}} {{.ID}}' 2>/dev/null | grep -qF "$REDROID_IMAGE_DIGEST"; then
    echo "ERROR: Pinned Redroid image digest missing locally: $REDROID_IMAGE_DIGEST" >&2
    return 1
  fi
  if [[ ! -f "$BASELINE_APK" ]]; then
    echo "ERROR: Missing baseline APK: $BASELINE_APK" >&2
    return 1
  fi
  if [[ ! -f "$SIGNING_DIR/acceptance.p12" || ! -f "$SIGNING_DIR/acceptance.password" ]]; then
    echo "ERROR: Missing release acceptance signing assets under $SIGNING_DIR" >&2
    return 1
  fi
}

print_installed_apk_hashes() {
  local serial
  serial="$(resolve_adb_serial)"
  local app_path probe_path app_sha probe_sha
  app_path="$(adb -s "$serial" shell pm path com.dian.app | head -n1 | cut -d: -f2 | tr -d '\r')"
  probe_path="$(adb -s "$serial" shell pm path com.dian.devicecheck | head -n1 | cut -d: -f2 | tr -d '\r')"
  if [[ -z "$app_path" || -z "$probe_path" ]]; then
    echo "ERROR: Failed to resolve installed APK paths for com.dian.app / com.dian.devicecheck on $serial" >&2
    return 1
  fi
  app_sha="$(adb -s "$serial" exec-out cat "$app_path" | sha256sum | awk '{print $1}')"
  probe_sha="$(adb -s "$serial" exec-out cat "$probe_path" | sha256sum | awk '{print $1}')"
  echo "installed_app_path=$app_path"
  echo "installed_app_sha256=$app_sha"
  echo "installed_probe_path=$probe_path"
  echo "installed_probe_sha256=$probe_sha"
}

preflight_checks() {
  local missing=0
  local warnings=0

  ok() { printf 'OK       %s\n' "$1"; }
  warn() { printf 'WARN     %s\n' "$1"; warnings=$((warnings + 1)); }
  miss() { printf 'MISSING  %s\n' "$1"; missing=$((missing + 1)); }

  check_cmd() {
    local name="$1"
    if command -v "$name" >/dev/null 2>&1; then
      ok "cmd:$name ($(command -v "$name"))"
    else
      miss "cmd:$name"
    fi
  }

  check_file() {
    local label="$1"
    local path="$2"
    if [[ -f "$path" ]]; then
      ok "$label ($path)"
    else
      miss "$label ($path)"
    fi
  }

  check_dir() {
    local label="$1"
    local path="$2"
    if [[ -d "$path" ]]; then
      ok "$label ($path)"
    else
      miss "$label ($path)"
    fi
  }

  echo "=== Offline Test Preflight ==="
  ok "proxy env cleared (CARGO_NET_OFFLINE=$CARGO_NET_OFFLINE)"

  check_cmd python3
  check_cmd cargo
  check_cmd rustc
  check_cmd cargo-nextest
  check_cmd cargo-mutants
  check_cmd cargo-deny
  check_cmd cargo-llvm-cov
  check_cmd adb
  check_cmd docker

  if [[ -x "$JAVA_HOME/bin/java" ]]; then
    ok "java ($JAVA_HOME/bin/java)"
  else
    miss "java ($JAVA_HOME/bin/java)"
  fi

  check_file "ktfmt jar" "$QUALITY_CACHE_DIR/ktfmt-0.64.jar"
  check_file "detekt cli jar" "$QUALITY_CACHE_DIR/detekt-cli-2.0.0-alpha.6-all.jar"
  check_file "detekt coroutines jar" "$QUALITY_CACHE_DIR/detekt-rules-coroutines-2.0.0-alpha.6.jar"
  check_file "jacoco agent jar" "$QUALITY_CACHE_DIR/org.jacoco.agent-0.8.16-runtime.jar"
  check_file "jacoco cli jar" "$QUALITY_CACHE_DIR/org.jacoco.cli-0.8.16-nodeps.jar"
  check_file "kotlin-cli flag" "$HOME/.cache/JetBrains/Kotlin/cli/kotlin-cli-0.14.0-dev-4626/.flag"

  local shopt_nullglob_was_set=0
  shopt -q nullglob && shopt_nullglob_was_set=1
  shopt -s nullglob
  local gradle_bins=("$HOME/.cache/JetBrains/Kotlin/extract.cache"/*/bin/gradle)
  local advisory_dbs=("$HOME/.cargo/advisory-dbs"/advisory-db-*)
  if [[ "$shopt_nullglob_was_set" -eq 0 ]]; then
    shopt -u nullglob
  fi

  if [[ "${#gradle_bins[@]}" -eq 1 && -x "${gradle_bins[0]}" ]]; then
    ok "cached gradle binary (${gradle_bins[0]})"
  elif [[ "${#gradle_bins[@]}" -gt 1 ]]; then
    miss "cached gradle binary count=${#gradle_bins[@]} (expected exactly 1 under ~/.cache/JetBrains/Kotlin/extract.cache/*/bin/gradle)"
  else
    miss "cached gradle binary under ~/.cache/JetBrains/Kotlin/extract.cache/*/bin/gradle"
  fi

  if [[ "${#advisory_dbs[@]}" -ge 1 && -d "${advisory_dbs[0]}" ]]; then
    ok "cargo-deny advisory db (${advisory_dbs[0]})"
  else
    miss "cargo-deny advisory db under ~/.cargo/advisory-dbs/advisory-db-*"
  fi

  check_dir "Android platform android-37.2" "$ANDROID_HOME/platforms/android-37.2"
  check_dir "Android build-tools 37.0.0" "$ANDROID_HOME/build-tools/37.0.0"
  check_dir "Android NDK 29.0.14206865" "$ANDROID_HOME/ndk/29.0.14206865"

  check_file "acceptance signing keystore" "$SIGNING_DIR/acceptance.p12"
  check_file "acceptance signing password" "$SIGNING_DIR/acceptance.password"
  check_file "release-upgrade baseline APK" "$BASELINE_APK"

  if command -v docker >/dev/null 2>&1 && docker info >/dev/null 2>&1; then
    if docker images --digests --no-trunc --format '{{.Repository}} {{.Tag}} {{.Digest}} {{.ID}}' 2>/dev/null | grep -qF "$REDROID_IMAGE_DIGEST"; then
      ok "redroid image ($REDROID_IMAGE_DIGEST)"
    else
      miss "redroid image ($REDROID_IMAGE_DIGEST)"
    fi
  else
    miss "docker daemon unavailable to verify redroid image ($REDROID_IMAGE_DIGEST)"
  fi

  local serial
  if command -v adb >/dev/null 2>&1 && serial="$(resolve_adb_serial)"; then
    ok "adb device attached ($serial)"
  else
    warn "no online adb device right now (for device tests: docker start dian-android15 && adb connect 127.0.0.1:5555)"
  fi

  echo "=== Summary: missing=$missing warnings=$warnings ==="
  if [[ "$missing" -ne 0 ]]; then
    return 1
  fi
}

run_diff_and_gate() {
  local gate="$1"
  shift
  echo "[offline_test] checking git diff formatting..."
  git diff --check
  python3 "$ROOT/scripts/quality.py" "$gate" "$@"
}

run_all_serial() {
  check_no_concurrent_mutants
  ensure_adb_device
  ensure_release_upgrade_prereqs
  echo "[offline_test] 1/5 git diff --check"
  git diff --check
  echo "[offline_test] 2/5 ci"
  python3 "$ROOT/scripts/quality.py" ci
  echo "[offline_test] 3/5 device"
  python3 "$ROOT/scripts/quality.py" device
  echo "[offline_test] 4/5 installed APK SHA-256 readback"
  print_installed_apk_hashes
  echo "[offline_test] 5/5 release-upgrade"
  python3 "$ROOT/scripts/quality.py" release-upgrade
}

if [[ "$#" -eq 0 ]]; then
  usage
  exit 2
fi

CMD="$1"
shift

case "$CMD" in
  -h|--help|help)
    usage
    ;;
  preflight)
    preflight_checks
    ;;
  dev|check|ci|release)
    run_logged "$CMD" run_diff_and_gate "$CMD" "$@"
    ;;
  device|drag-release)
    check_no_concurrent_mutants
    ensure_adb_device
    run_logged "$CMD" python3 "$ROOT/scripts/quality.py" "$CMD" "$@"
    ;;
  study)
    check_no_concurrent_mutants
    ensure_adb_device
    export ANDROID_SERIAL="$(resolve_adb_serial)"
    run_logged "study" run_diff_and_gate study-device "$@"
    ;;
  release-upgrade)
    check_no_concurrent_mutants
    ensure_release_upgrade_prereqs
    run_logged "release-upgrade" python3 "$ROOT/scripts/quality.py" release-upgrade "$@"
    ;;
  mutate)
    if [[ "$#" -eq 0 ]]; then
      echo "ERROR: mutate requires a target name (e.g. tags, workspace, backup, transactions, canvas)." >&2
      usage
      exit 2
    fi
    check_no_concurrent_device_or_release
    TARGET="$1"
    shift
    if [[ "$TARGET" != mutate-* ]]; then
      TARGET="mutate-$TARGET"
    fi
    run_logged "$TARGET" python3 "$ROOT/scripts/quality.py" "$TARGET" "$@"
    ;;
  all)
    run_logged "all" run_all_serial "$@"
    ;;
  gate)
    if [[ "$#" -eq 0 ]]; then
      echo "ERROR: gate requires a scripts/quality.py subcommand." >&2
      usage
      exit 2
    fi
    GATE="$1"
    shift
    run_logged "gate-$GATE" python3 "$ROOT/scripts/quality.py" "$GATE" "$@"
    ;;
  *)
    echo "ERROR: Unknown command '$CMD'" >&2
    usage
    exit 2
    ;;
esac
