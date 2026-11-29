#!/usr/bin/env bash
set -uo pipefail

# Release gate. The debug-lineage device stage runs suites/release-gate.list:
#   deploy-debug-candidate     build and install this checkout's debug APK
#   foundation-device-facts
#   user-layer-smoke           drives the real UI the way a user does: delete the dual
#                              space, create it through the system wizard, clone through
#                              the system package installer, open, freeze and reopen,
#                              pause and resume, delete; ends with NO dual space
#   owned-profile-lifecycle    creates a space through the production root path when none
#                              exists, then deletes and recreates it
#   system-ui-entry-smoke, healthy-debug-core, healthy-debug-core-repeat
# The user-layer smoke alone (before merging a behaviour change; about six minutes):
#   tools/device-test/run.sh --serial SERIAL --suite user-smoke --allow-destructive \
#     --expected-fingerprint FINGERPRINT --action-timeout-seconds 900

readonly DEVICE_TEST_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly REPOSITORY_ROOT="$(cd "$DEVICE_TEST_ROOT/../.." && pwd)"
readonly RELEASE_CERT_FILE="$DEVICE_TEST_ROOT/release-cert.sha256"
readonly LOCK_ROOT="${PRISM_DEVICE_TEST_LOCK_ROOT:-${TMPDIR:-/tmp}/prismspace-device-test-locks}"

source "$DEVICE_TEST_ROOT/lib/release-attestation.sh"

SERIAL=""
ADB_EXECUTABLE="adb"
ADB_SERVER_PORT=""
EXPECTED_FINGERPRINT=""
ALLOW_DESTRUCTIVE=0
AUTOMATED_ONLY=0
ATTESTATION=""
PUBLISHED_APK=""
PREVIOUS_APK=""
APKSIGNER=""
CONFIRM_BY_FILE=0
ARTIFACTS_PATH=""
ADB_TIMEOUT_SECONDS=180
ACTION_TIMEOUT_SECONDS=900
OPERATOR_TIMEOUT_SECONDS=7200

RUN_DIR=""
REVISION=""
CANDIDATE_HASH=""
LINEAGE_SWITCHED=""
PINNED_CERT=""
PUBLISHED_HASH=""
PUBLISHED_CERT=""
PREVIOUS_HASH=""
PUBLISHED_DEVICE_PATH=""
PREVIOUS_VERSION_NAME=""
PREVIOUS_VERSION_CODE=""
PUBLISHED_VERSION_NAME=""
PUBLISHED_VERSION_CODE=""
PUBLISHED_INSTALLER=""
FINAL_STATUS="FAIL"
FINAL_REASON="not_started"
INPUTS_STATUS="NOT_RUN"
LOCAL_STATUS="NOT_RUN"
DEVICE_STATUS="NOT_RUN"
PUBLISHED_STATUS="NOT_RUN"
ATTESTATION_STATUS="NOT_RUN"
STARTED_AT=""
STARTED_NS=0
FINALIZED=0
ACTIVE_CHILD_PID=""
GATE_LOCK_FD=""

usage() {
  cat <<'USAGE'
Usage: tools/device-test/release-gate.sh --serial SERIAL --expected-fingerprint TEXT --allow-destructive [options]

Required:
  --serial SERIAL
  --expected-fingerprint TEXT
  --allow-destructive          Authorizes uninstalling/reinstalling PrismSpace (lineage
                               switch) and deleting/recreating the dual space

Readiness mode (default; the only mode that can report RELEASE_READY):
  --published-apk PATH         The exact APK file that will be published (the draft asset)
  --previous-apk PATH          The APK of the previous published release
  --attestation PATH           Format-2 human attestation, filled in during the operator pauses
  --confirm-by-file            Do not read the terminal at operator pauses; resume when the
                               confirmation file named in the instructions exists (for an
                               operator or UI-driving agent working outside this terminal)
  --apksigner PATH             Default: apksigner on PATH, else newest under the SDK build-tools
  --operator-timeout-seconds N Bound for each operator pause. Default: 7200

Development mode:
  --automated-only             Debug-lineage stages only; reports AUTOMATED_PASS, never RELEASE_READY

Other options:
  --adb PATH
  --adb-server-port N
  --artifacts PATH
  --adb-timeout-seconds N      Default: 180
  --action-timeout-seconds N   Default: 900
  -h, --help
USAGE
}

fail_usage() {
  echo "release-gate: $*" >&2
  usage >&2
  exit 2
}

require_value() {
  [[ -n "${2:-}" && "${2:-}" != --* ]] || fail_usage "$1 requires a value"
}

parse_arguments() {
  while (($# > 0)); do
    case "$1" in
      --serial) require_value "$1" "${2:-}"; SERIAL="$2"; shift 2 ;;
      --adb) require_value "$1" "${2:-}"; ADB_EXECUTABLE="$2"; shift 2 ;;
      --adb-server-port) require_value "$1" "${2:-}"; ADB_SERVER_PORT="$2"; shift 2 ;;
      --expected-fingerprint) require_value "$1" "${2:-}"; EXPECTED_FINGERPRINT="$2"; shift 2 ;;
      --allow-destructive) ALLOW_DESTRUCTIVE=1; shift ;;
      --automated-only) AUTOMATED_ONLY=1; shift ;;
      --attestation) require_value "$1" "${2:-}"; ATTESTATION="$2"; shift 2 ;;
      --published-apk) require_value "$1" "${2:-}"; PUBLISHED_APK="$2"; shift 2 ;;
      --previous-apk) require_value "$1" "${2:-}"; PREVIOUS_APK="$2"; shift 2 ;;
      --apksigner) require_value "$1" "${2:-}"; APKSIGNER="$2"; shift 2 ;;
      --confirm-by-file) CONFIRM_BY_FILE=1; shift ;;
      --operator-timeout-seconds) require_value "$1" "${2:-}"; OPERATOR_TIMEOUT_SECONDS="$2"; shift 2 ;;
      --artifacts) require_value "$1" "${2:-}"; ARTIFACTS_PATH="$2"; shift 2 ;;
      --adb-timeout-seconds) require_value "$1" "${2:-}"; ADB_TIMEOUT_SECONDS="$2"; shift 2 ;;
      --action-timeout-seconds) require_value "$1" "${2:-}"; ACTION_TIMEOUT_SECONDS="$2"; shift 2 ;;
      -h|--help) usage; exit 0 ;;
      *) fail_usage "unknown argument: $1" ;;
    esac
  done

  [[ "$SERIAL" =~ ^[A-Za-z0-9._:-]+$ ]] || fail_usage "valid --serial is required"
  [[ "$EXPECTED_FINGERPRINT" =~ ^[A-Za-z0-9._/:+=,@-]+$ ]] || fail_usage "valid --expected-fingerprint is required"
  ((ALLOW_DESTRUCTIVE == 1)) || fail_usage "--allow-destructive is required"
  [[ "$ADB_TIMEOUT_SECONDS" =~ ^[1-9][0-9]*$ ]] || fail_usage "invalid ADB timeout"
  [[ "$ACTION_TIMEOUT_SECONDS" =~ ^[1-9][0-9]*$ ]] || fail_usage "invalid action timeout"
  [[ "$OPERATOR_TIMEOUT_SECONDS" =~ ^[1-9][0-9]*$ ]] || fail_usage "invalid operator timeout"
  if [[ -n "$ADB_SERVER_PORT" ]] &&
     { [[ ! "$ADB_SERVER_PORT" =~ ^[1-9][0-9]{0,4}$ ]] || ((10#$ADB_SERVER_PORT > 65535)); }; then
    fail_usage "invalid ADB server port"
  fi
  if ((AUTOMATED_ONLY == 1)); then
    if [[ -n "$ATTESTATION$PUBLISHED_APK$PREVIOUS_APK$APKSIGNER" ]] || ((CONFIRM_BY_FILE == 1)); then
      fail_usage "--automated-only excludes the readiness-mode options"
    fi
  elif [[ -z "$ATTESTATION" || -z "$PUBLISHED_APK" || -z "$PREVIOUS_APK" ]]; then
    fail_usage "release-ready mode requires --published-apk, --previous-apk and --attestation (or use --automated-only)"
  fi
}

now_ns() { date +%s%N; }

escape_xml() {
  local value="$1"
  value="${value//&/\&amp;}"
  value="${value//</\&lt;}"
  value="${value//>/\&gt;}"
  value="${value//\"/\&quot;}"
  printf '%s' "$value"
}

property_value() {
  [[ -f "$1" ]] || return 0
  sed -n "s/^$2=//p" "$1" | sed -n '1p'
}

create_run_dir() {
  local root
  if [[ -n "$ARTIFACTS_PATH" ]]; then
    [[ ! -e "$ARTIFACTS_PATH" ]] || { echo "Evidence destination exists: $ARTIFACTS_PATH" >&2; return 1; }
    mkdir -p "$(dirname "$ARTIFACTS_PATH")" && mkdir "$ARTIFACTS_PATH" || return
    RUN_DIR="$(cd "$ARTIFACTS_PATH" && pwd)"
  else
    root="$REPOSITORY_ROOT/build/device-release-gate"
    mkdir -p "$root" || return
    RUN_DIR="$(mktemp -d "$root/$(date -u +%Y%m%d-%H%M%S)-${SERIAL//:/_}-XXXXXX")" || return
  fi
  STARTED_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  STARTED_NS="$(now_ns)"
  printf 'Evidence: %s\n' "$RUN_DIR"
}

write_summary() {
  local finished duration ready=false
  finished="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  duration=$((( $(now_ns) - STARTED_NS ) / 1000000))
  [[ "$FINAL_STATUS" == "RELEASE_READY" ]] && ready=true
  local tmp="$RUN_DIR/.summary.properties.tmp"
  {
    printf 'format.version=2\n'
    printf 'status=%s\n' "$FINAL_STATUS"
    printf 'reason=%s\n' "$FINAL_REASON"
    printf 'release.ready=%s\n' "$ready"
    printf 'repository.revision=%s\n' "$REVISION"
    printf 'published.sha256=%s\n' "$PUBLISHED_HASH"
    printf 'published.certificate.sha256=%s\n' "$PUBLISHED_CERT"
    printf 'published.version_name=%s\n' "$PUBLISHED_VERSION_NAME"
    printf 'published.version_code=%s\n' "$PUBLISHED_VERSION_CODE"
    printf 'published.installer_package=%s\n' "$PUBLISHED_INSTALLER"
    printf 'previous.sha256=%s\n' "$PREVIOUS_HASH"
    printf 'previous.version_name=%s\n' "$PREVIOUS_VERSION_NAME"
    printf 'previous.version_code=%s\n' "$PREVIOUS_VERSION_CODE"
    printf 'release_certificate.pinned.sha256=%s\n' "$PINNED_CERT"
    printf 'candidate.sha256=%s\n' "$CANDIDATE_HASH"
    printf 'candidate.lineage_switched=%s\n' "$LINEAGE_SWITCHED"
    printf 'device.serial=%s\n' "$SERIAL"
    printf 'device.fingerprint=%s\n' "$EXPECTED_FINGERPRINT"
    printf 'started.at.utc=%s\n' "$STARTED_AT"
    printf 'finished.at.utc=%s\n' "$finished"
    printf 'duration.ms=%s\n' "$duration"
    printf 'published_inputs.status=%s\n' "$INPUTS_STATUS"
    printf 'local.status=%s\n' "$LOCAL_STATUS"
    printf 'device.status=%s\n' "$DEVICE_STATUS"
    printf 'published.status=%s\n' "$PUBLISHED_STATUS"
    printf 'attestation.status=%s\n' "$ATTESTATION_STATUS"
    printf 'device.evidence=%s\n' "$RUN_DIR/device"
    printf 'published_prepare.evidence=%s\n' "$RUN_DIR/published-prepare"
    printf 'published.evidence=%s\n' "$RUN_DIR/published"
  } > "$tmp" || return
  mv "$tmp" "$RUN_DIR/summary.properties"
}

write_junit_case() {
  local name="$1" status="$2"
  printf '  <testcase name="%s">' "$name"
  [[ "$status" == "PASS" ]] || printf '<failure message="%s" />' "$(escape_xml "$status")"
  printf '</testcase>\n'
}

write_junit() {
  local -a names=(local-gate device-gate) statuses=("$LOCAL_STATUS" "$DEVICE_STATUS")
  if ((AUTOMATED_ONLY == 0)); then
    names=(published-inputs local-gate device-gate published-artifact human-attestation)
    statuses=("$INPUTS_STATUS" "$LOCAL_STATUS" "$DEVICE_STATUS" "$PUBLISHED_STATUS" "$ATTESTATION_STATUS")
  fi
  local failures=0 index
  for index in "${!statuses[@]}"; do
    [[ "${statuses[index]}" == "PASS" ]] || failures=$((failures + 1))
  done
  local tmp="$RUN_DIR/.junit.xml.tmp"
  {
    printf '<?xml version="1.0" encoding="UTF-8"?>\n'
    printf '<testsuite name="device-release-gate" tests="%s" failures="%s">\n' "${#names[@]}" "$failures"
    for index in "${!names[@]}"; do
      write_junit_case "${names[index]}" "${statuses[index]}"
    done
    printf '</testsuite>\n'
  } > "$tmp" || return
  mv "$tmp" "$RUN_DIR/junit.xml"
}

finalize() {
  local code="$1"
  ((FINALIZED == 0)) || return "$code"
  FINALIZED=1
  write_junit || code=1
  write_summary || code=1
  printf 'Result: %s\n' "$FINAL_STATUS"
  return "$code"
}

fail_run() {
  FINAL_STATUS="FAIL"
  FINAL_REASON="$1"
  finalize 1
  exit 1
}

handle_signal() {
  trap - INT TERM
  if [[ "$ACTIVE_CHILD_PID" =~ ^[1-9][0-9]*$ ]]; then
    kill -TERM "$ACTIVE_CHILD_PID" 2>/dev/null || true
    wait "$ACTIVE_CHILD_PID" 2>/dev/null || true
    ACTIVE_CHILD_PID=""
  fi
  FINAL_STATUS="FAIL"
  FINAL_REASON="interrupted"
  finalize 130
  exit 130
}

# --- Published inputs: host-only, before anything touches the device -------------------

resolve_apksigner() {
  if [[ -n "$APKSIGNER" ]]; then
    [[ -x "$APKSIGNER" ]] || { echo "apksigner is not executable: $APKSIGNER" >&2; return 1; }
    return 0
  fi
  if command -v apksigner >/dev/null 2>&1; then
    APKSIGNER="$(command -v apksigner)"
    return 0
  fi
  local sdk
  sdk="$(sed -n 's/^sdk\.dir=//p' "$REPOSITORY_ROOT/local.properties" 2>/dev/null | sed -n '1p')"
  [[ -n "$sdk" ]] || sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  [[ -n "$sdk" && -d "$sdk/build-tools" ]] || { echo "No Android SDK build-tools found for apksigner" >&2; return 1; }
  APKSIGNER="$(find "$sdk/build-tools" -type f -name apksigner | sort -V | tail -1)"
  [[ -x "$APKSIGNER" ]] || { echo "apksigner not found under $sdk/build-tools" >&2; return 1; }
}

# Prints the single signer's certificate SHA-256 digest; fails on zero or several signers.
certificate_digest() {
  local apk="$1" output="$2"
  "$APKSIGNER" verify --print-certs "$apk" > "$output" 2>&1 || {
    echo "apksigner rejected $apk" >&2
    return 1
  }
  local -a digests=()
  local digest
  while IFS= read -r digest; do digests+=("$digest"); done < <(
    sed -n 's/^Signer #[0-9][0-9]* certificate SHA-256 digest: \([0-9a-fA-F]\{64\}\)$/\1/p' "$output" | tr 'A-F' 'a-f'
  )
  ((${#digests[@]} == 1)) || { echo "Expected one signer in $apk, found ${#digests[@]}" >&2; return 1; }
  printf '%s\n' "${digests[0]}"
}

validate_published_inputs() {
  local dir="$RUN_DIR/published-inputs"
  mkdir "$dir" || { FINAL_REASON="evidence_creation_failed"; return 1; }
  FINAL_REASON="published_input_unreadable"
  [[ -f "$PUBLISHED_APK" && -r "$PUBLISHED_APK" ]] || { echo "Unreadable --published-apk" >&2; return 1; }
  [[ -f "$PREVIOUS_APK" && -r "$PREVIOUS_APK" ]] || { echo "Unreadable --previous-apk" >&2; return 1; }
  local name
  name="$(basename "$PUBLISHED_APK")"
  [[ "$name" =~ ^[A-Za-z0-9._-]+\.apk$ ]] || { echo "Published APK file name is unsafe: $name" >&2; return 1; }
  PUBLISHED_DEVICE_PATH="/sdcard/Download/$name"

  PINNED_CERT="$(sed -e 's/#.*//' -e 's/[[:space:]]//g' "$RELEASE_CERT_FILE" | sed -n '/./{p;q}')"
  [[ "$PINNED_CERT" =~ ^[0-9a-f]{64}$ ]] || {
    FINAL_REASON="release_certificate_pin_invalid"
    echo "Pinned release certificate digest is missing or malformed: $RELEASE_CERT_FILE" >&2
    return 1
  }
  PUBLISHED_HASH="$(sha256sum "$PUBLISHED_APK" | awk '{print $1}')"
  PREVIOUS_HASH="$(sha256sum "$PREVIOUS_APK" | awk '{print $1}')"
  [[ "$PUBLISHED_HASH" != "$PREVIOUS_HASH" ]] || {
    FINAL_REASON="published_equals_previous"
    echo "--published-apk and --previous-apk are the same file content" >&2
    return 1
  }

  FINAL_REASON="apksigner_unavailable"
  resolve_apksigner || return 1
  local previous_cert
  FINAL_REASON="published_certificate_mismatch"
  PUBLISHED_CERT="$(certificate_digest "$PUBLISHED_APK" "$dir/published-apksigner.txt")" || return 1
  [[ "$PUBLISHED_CERT" == "$PINNED_CERT" ]] || {
    echo "Published APK certificate $PUBLISHED_CERT is not the pinned release certificate" >&2
    return 1
  }
  FINAL_REASON="previous_certificate_mismatch"
  previous_cert="$(certificate_digest "$PREVIOUS_APK" "$dir/previous-apksigner.txt")" || return 1
  [[ "$previous_cert" == "$PINNED_CERT" ]] || {
    echo "Previous APK certificate $previous_cert is not the pinned release certificate" >&2
    return 1
  }
  {
    printf 'published_apk=%s\n' "$(cd "$(dirname "$PUBLISHED_APK")" && pwd)/$name"
    printf 'published_sha256=%s\n' "$PUBLISHED_HASH"
    printf 'published_certificate_sha256=%s\n' "$PUBLISHED_CERT"
    printf 'published_device_path=%s\n' "$PUBLISHED_DEVICE_PATH"
    printf 'previous_apk=%s\n' "$(cd "$(dirname "$PREVIOUS_APK")" && pwd)/$(basename "$PREVIOUS_APK")"
    printf 'previous_sha256=%s\n' "$PREVIOUS_HASH"
    printf 'previous_certificate_sha256=%s\n' "$previous_cert"
    printf 'pinned_certificate_sha256=%s\n' "$PINNED_CERT"
    printf 'apksigner=%s\n' "$APKSIGNER"
  } > "$dir/published-inputs.properties" || { FINAL_REASON="evidence_creation_failed"; return 1; }
}

# --- Local and device stages -------------------------------------------------------------

build_inputs_clean() {
  git -C "$REPOSITORY_ROOT" diff --quiet -- . ':(exclude).gitignore' &&
    git -C "$REPOSITORY_ROOT" diff --cached --quiet -- . ':(exclude).gitignore' &&
    [[ -z "$(git -C "$REPOSITORY_ROOT" ls-files --others --exclude-standard)" ]]
}

run_local_gate() {
  (
    echo "revision=$REVISION"
    git -C "$REPOSITORY_ROOT" status --short
    build_inputs_clean || { echo "Build-affecting tracked or untracked changes are present" >&2; return 1; }
    timeout --kill-after=10s 300s "$DEVICE_TEST_ROOT/tests/run-tests.sh" || return
    timeout --kill-after=30s 1800s "$REPOSITORY_ROOT/gradlew" \
      -p "$REPOSITORY_ROOT" \
      --console=plain \
      prismCheck \
      :assembly:assembleDebugAndroidTest
  ) > "$RUN_DIR/local.stdout" 2> "$RUN_DIR/local.stderr" &
  ACTIVE_CHILD_PID=$!
  wait "$ACTIVE_CHILD_PID"
  local code=$?
  ACTIVE_CHILD_PID=""
  return "$code"
}

# Runs one device suite through the harness runner into "$RUN_DIR/<name>".
run_device_suite() {
  local suite="$1" name="$2"
  local -a command=(
    "$DEVICE_TEST_ROOT/run.sh"
    --serial "$SERIAL"
    --adb "$ADB_EXECUTABLE"
    --suite "$suite"
    --artifacts "$RUN_DIR/$name"
    --adb-timeout-seconds "$ADB_TIMEOUT_SECONDS"
    --action-timeout-seconds "$ACTION_TIMEOUT_SECONDS"
    --allow-destructive
    --expected-fingerprint "$EXPECTED_FINGERPRINT"
  )
  [[ -n "$ADB_SERVER_PORT" ]] && command+=(--adb-server-port "$ADB_SERVER_PORT")
  "${command[@]}" > "$RUN_DIR/$name-runner.stdout" 2> "$RUN_DIR/$name-runner.stderr" &
  ACTIVE_CHILD_PID=$!
  wait "$ACTIVE_CHILD_PID"
  local code=$?
  ACTIVE_CHILD_PID=""
  return "$code"
}

record_child_hashes() {
  local output="$RUN_DIR/device-files.sha256"
  local -a roots=()
  local name
  for name in published-inputs device published-prepare published; do
    [[ -d "$RUN_DIR/$name" ]] && roots+=("$RUN_DIR/$name")
  done
  : > "$output" || return
  while IFS= read -r -d '' path; do
    sha256sum "$path" >> "$output" || return
  done < <(find "${roots[@]}" -type f -print0 | sort -z)
}

# --- Operator pauses ---------------------------------------------------------------------

hold_device_lock() {
  mkdir -p "$LOCK_ROOT" || return
  exec {GATE_LOCK_FD}>"$LOCK_ROOT/${SERIAL//:/_}.lock" || return
  flock -n "$GATE_LOCK_FD" || { echo "Device is in use by another test run: $SERIAL" >&2; return 1; }
}

release_device_lock() {
  [[ -n "$GATE_LOCK_FD" ]] || return 0
  flock -u "$GATE_LOCK_FD"
  exec {GATE_LOCK_FD}>&-
  GATE_LOCK_FD=""
}

# Prints the instructions, then waits (bounded) for the operator's confirmation: Enter on
# the terminal, or with --confirm-by-file the confirmation file. Holds the device lock so
# no other test run can use the device while a person works on it.
await_operator() {
  local step="$1" instructions="$2"
  local confirm_file="$RUN_DIR/operator-$step.confirm"
  local record="$RUN_DIR/operator-$step.properties"
  local mode=terminal
  ((CONFIRM_BY_FILE == 1)) && mode=file
  {
    printf '%s\n' "$instructions"
    if [[ "$mode" == file ]]; then
      printf '\nWhen done, create this file to continue: %s\n' "$confirm_file"
    else
      printf '\nWhen done, press Enter here to continue.\n'
    fi
    printf 'The gate waits at most %s seconds.\n' "$OPERATOR_TIMEOUT_SECONDS"
  } > "$RUN_DIR/operator-$step.instructions.txt" || return
  printf 'step=%s\nmode=%s\nrequested.at.utc=%s\n' "$step" "$mode" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" > "$record" || return

  hold_device_lock || { printf 'status=DEVICE_LOCKED\n' >> "$record"; return 1; }
  printf '\n'
  cat "$RUN_DIR/operator-$step.instructions.txt"
  local confirmed=0
  if [[ "$mode" == file ]]; then
    local deadline=$(( $(date +%s) + OPERATOR_TIMEOUT_SECONDS ))
    while (( $(date +%s) < deadline )); do
      [[ -e "$confirm_file" ]] && { confirmed=1; break; }
      sleep 1
    done
  elif { : < /dev/tty; } 2>/dev/null; then
    local answer
    read -r -t "$OPERATOR_TIMEOUT_SECONDS" answer < /dev/tty && confirmed=1
  else
    echo "No terminal for the operator confirmation; use --confirm-by-file" >&2
    printf 'status=NO_TERMINAL\n' >> "$record"
    release_device_lock
    return 1
  fi
  release_device_lock
  if ((confirmed == 1)); then
    printf 'status=CONFIRMED\nconfirmed.at.utc=%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" >> "$record"
    return 0
  fi
  printf 'status=TIMEOUT\n' >> "$record"
  return 1
}

update_instructions() {
  cat <<EOF
==== OPERATOR ACTION 1 of 2: update PrismSpace through the system package installer ====
Device $SERIAL. The gate removed the debug build and its dual space and installed the
previous published PrismSpace ($PREVIOUS_VERSION_NAME, sha256 $PREVIOUS_HASH).
The file to be published was copied to:
  $PUBLISHED_DEVICE_PATH
  sha256 $PUBLISHED_HASH
On the device, by hand:
  1. Open PrismSpace in the main space and create the dual space through the normal
     setup flow. Wait until PrismSpace shows the dual space as ready.
  2. Open the system file manager, go to Download, tap $(basename "$PUBLISHED_DEVICE_PATH"),
     and confirm the update in the Android package installer. If Android asks to allow
     installs from that app, allow it in Settings and return to the installer.
  3. Open PrismSpace in the main space again; it must show the new version and the
     dual space as ready. Do not install, uninstall or delete anything else.
Record the outcome as normal.self_update_system_installer in: $ATTESTATION
EOF
}

attestation_instructions() {
  cat <<EOF
==== OPERATOR ACTION 2 of 2: perform the attested flows on the published file ====
The gate proved that the main user and the dual space run sha256 $PUBLISHED_HASH and
recorded the UI-entry evidence. On the device, by hand, through the system UI, perform:
  normal.managed_provisioning       delete the dual space in PrismSpace, then create it
                                    again through the normal setup flow
  normal.clone_package_installer    clone an app; confirm the install in the Android
                                    package installer inside the dual space
  normal.storage_access_framework   move a file between spaces through the system file
                                    picker / file manager
  normal.unknown_sources_guidance   follow PrismSpace's unknown-source guidance in Settings
  normal.pause_unlock_recovery      pause the dual space, then recover it from PrismSpace
Then complete $ATTESTATION:
  format.version=2
  repository.revision=$REVISION
  device.serial=$SERIAL
  device.fingerprint=$EXPECTED_FINGERPRINT
  published.sha256=$PUBLISHED_HASH
  each item PASS only if it was performed and behaved correctly; operator; completed.at.utc
EOF
}

run_published_stage() {
  [[ "$(sha256sum "$PUBLISHED_APK" | awk '{print $1}')" == "$PUBLISHED_HASH" &&
     "$(sha256sum "$PREVIOUS_APK" | awk '{print $1}')" == "$PREVIOUS_HASH" ]] || {
    FINAL_REASON="published_input_changed"
    return 1
  }
  export PRISM_RELEASE_PUBLISHED_APK="$PUBLISHED_APK"
  export PRISM_RELEASE_PUBLISHED_SHA256="$PUBLISHED_HASH"
  export PRISM_RELEASE_PUBLISHED_DEVICE_PATH="$PUBLISHED_DEVICE_PATH"
  export PRISM_RELEASE_PREVIOUS_APK="$PREVIOUS_APK"
  export PRISM_RELEASE_PREVIOUS_SHA256="$PREVIOUS_HASH"

  run_device_suite release-published-prepare published-prepare || {
    FINAL_REASON="published_prepare_failed"
    return 1
  }
  local previous="$RUN_DIR/published-prepare/scenarios/published-previous-install/previous-install.properties"
  PREVIOUS_VERSION_NAME="$(property_value "$previous" previous_version_name)"
  PREVIOUS_VERSION_CODE="$(property_value "$previous" previous_version_code)"

  await_operator update "$(update_instructions)" || {
    FINAL_REASON="operator_update_not_confirmed"
    return 1
  }
  run_device_suite release-published published || {
    FINAL_REASON="published_verification_failed"
    return 1
  }
  local proof="$RUN_DIR/published/scenarios/published-artifact/published-artifact.properties"
  PUBLISHED_VERSION_NAME="$(property_value "$proof" version_name)"
  PUBLISHED_VERSION_CODE="$(property_value "$proof" version_code)"
  PUBLISHED_INSTALLER="$(property_value "$proof" installer_package)"
  [[ "$(property_value "$proof" parent_sha256)" == "$PUBLISHED_HASH" &&
     "$(property_value "$proof" profile_sha256)" == "$PUBLISHED_HASH" ]] || {
    FINAL_REASON="published_hash_evidence_missing"
    return 1
  }

  await_operator attest "$(attestation_instructions)" || {
    FINAL_REASON="operator_attestation_not_confirmed"
    return 1
  }
}

main() {
  parse_arguments "$@"
  create_run_dir || exit 1
  trap handle_signal INT TERM
  REVISION="$(git -C "$REPOSITORY_ROOT" rev-parse HEAD)"

  if ((AUTOMATED_ONLY == 0)); then
    if ! validate_published_inputs 2> "$RUN_DIR/published-inputs.stderr"; then
      INPUTS_STATUS="FAIL"
      fail_run "$FINAL_REASON"
    fi
    INPUTS_STATUS="PASS"
  fi

  if ! run_local_gate; then
    LOCAL_STATUS="FAIL"
    fail_run local_gate_failed
  fi
  LOCAL_STATUS="PASS"

  if ! run_device_suite release-gate device; then
    DEVICE_STATUS="FAIL"
    fail_run device_gate_failed
  fi
  DEVICE_STATUS="PASS"

  local candidate_file="$RUN_DIR/device/scenarios/deploy-debug-candidate/candidate.properties"
  CANDIDATE_HASH="$(property_value "$candidate_file" candidate_sha256)"
  LINEAGE_SWITCHED="$(property_value "$candidate_file" lineage_switched)"
  [[ "$CANDIDATE_HASH" =~ ^[0-9a-f]{64}$ ]] || fail_run candidate_hash_missing

  if ((AUTOMATED_ONLY == 1)); then
    record_child_hashes || fail_run device_evidence_hash_failed
    ATTESTATION_STATUS="NOT_REQUIRED_AUTOMATED_ONLY"
    PUBLISHED_STATUS="NOT_REQUIRED_AUTOMATED_ONLY"
    FINAL_STATUS="AUTOMATED_PASS"
    FINAL_REASON="automated_checks_passed"
    finalize 0
    exit 0
  fi

  if ! run_published_stage; then
    PUBLISHED_STATUS="FAIL"
    fail_run "$FINAL_REASON"
  fi
  PUBLISHED_STATUS="PASS"
  record_child_hashes || fail_run device_evidence_hash_failed

  if ! validate_release_attestation \
      "$ATTESTATION" "$REVISION" "$SERIAL" "$EXPECTED_FINGERPRINT" "$PUBLISHED_HASH" \
      > "$RUN_DIR/attestation.stdout" 2> "$RUN_DIR/attestation.stderr"; then
    ATTESTATION_STATUS="FAIL"
    fail_run attestation_rejected
  fi
  cp "$ATTESTATION" "$RUN_DIR/release-attestation.properties" || {
    ATTESTATION_STATUS="FAIL"
    fail_run attestation_copy_failed
  }
  sha256sum "$RUN_DIR/release-attestation.properties" > "$RUN_DIR/release-attestation.sha256" || {
    ATTESTATION_STATUS="FAIL"
    fail_run attestation_hash_failed
  }
  ATTESTATION_STATUS="PASS"
  FINAL_STATUS="RELEASE_READY"
  FINAL_REASON="all_release_requirements_passed"
  finalize 0
}

main "$@"
