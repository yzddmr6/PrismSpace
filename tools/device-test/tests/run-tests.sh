#!/usr/bin/env bash
set -uo pipefail

readonly TESTS_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly SOURCE_HARNESS_ROOT="$(cd "$TESTS_ROOT/.." && pwd)"
readonly TEMP_ROOT="$(mktemp -d "${TMPDIR:-/tmp}/prism-device-test-contract-XXXXXX")"

source "$SOURCE_HARNESS_ROOT/lib/release-attestation.sh"

PASSED=0
FAILED=0

cleanup_temp_root() {
  if [[ -n "$TEMP_ROOT" && "$TEMP_ROOT" == "${TMPDIR:-/tmp}/prism-device-test-contract-"* ]]; then
    rm -rf -- "$TEMP_ROOT"
  fi
}
trap cleanup_temp_root EXIT

fail() {
  echo "  assertion failed: $*" >&2
  return 1
}

assert_eq() {
  local expected="$1"
  local actual="$2"
  local description="$3"
  [[ "$actual" == "$expected" ]] || fail "$description (expected '$expected', got '$actual')"
}

assert_contains() {
  local path="$1"
  local expected="$2"
  grep -F -- "$expected" "$path" >/dev/null 2>&1 || fail "$path does not contain '$expected'"
}

assert_not_contains() {
  local path="$1"
  local unexpected="$2"
  if [[ -f "$path" ]] && grep -F -- "$unexpected" "$path" >/dev/null 2>&1; then
    fail "$path unexpectedly contains '$unexpected'"
  fi
}

assert_file_exists() {
  [[ -f "$1" ]] || fail "missing file: $1"
}

assert_file_absent() {
  [[ ! -e "$1" ]] || fail "unexpected path: $1"
}

assert_recorded_process_stopped() {
  local marker_path="$1"
  local child_pid
  child_pid="$(<"$marker_path")"
  if [[ ! "$child_pid" =~ ^[1-9][0-9]*$ ]]; then
    fail "invalid recorded child pid: $child_pid"
    return
  fi
  local attempt
  for ((attempt = 0; attempt < 20; attempt++)); do
    if ! kill -0 "$child_pid" 2>/dev/null; then
      return 0
    fi
    sleep 0.05
  done
  fail "timed-out child process is still alive: $child_pid"
}

new_case() {
  local case_name="$1"
  local case_root="$TEMP_ROOT/$case_name"
  local harness_root="$case_root/tools/device-test"
  mkdir -p "$case_root/tools"
  cp -R "$SOURCE_HARNESS_ROOT" "$harness_root"
  cp "$TESTS_ROOT/fixtures/scenarios/"*.sh "$harness_root/scenarios/"
  cp "$TESTS_ROOT/fixtures/suites/"*.list "$harness_root/suites/"
  chmod +x "$harness_root/run.sh" "$harness_root/scenarios/"*.sh "$harness_root/tests/fake-adb.sh"
  printf '%s' "$case_root"
}

run_case_harness() {
  local case_root="$1"
  local suite="$2"
  local evidence="$3"
  shift 3
  local log="$case_root/fake-adb.log"
  : > "$log"
  FAKE_ADB_LOG="$log" \
  FAKE_ADB_SERIAL="fixture-device" \
  FAKE_ADB_EXPECTED_PORT="5038" \
  PRISM_DEVICE_TEST_LOCK_ROOT="$case_root/locks" \
    "$case_root/tools/device-test/run.sh" \
      --serial fixture-device \
      --adb "$case_root/tools/device-test/tests/fake-adb.sh" \
      --adb-server-port 5038 \
      --suite "$suite" \
      --artifacts "$evidence" \
      "$@"
}

test_success_and_configured_adb() {
  local case_root
  case_root="$(new_case success)"
  local evidence="$case_root/evidence"
  run_case_harness "$case_root" fixture-device-adb "$evidence" >/dev/null || return

  assert_contains "$evidence/summary.properties" "status=PASS" || return
  assert_contains "$evidence/summary.properties" "device.serial=fixture-device" || return
  assert_contains "$evidence/summary.properties" "adb.executable=$case_root/tools/device-test/tests/fake-adb.sh" || return
  assert_contains "$evidence/summary.properties" "adb.server_port=5038" || return
  assert_contains "$evidence/summary.properties" "device.sdk=35" || return
  assert_contains "$evidence/junit.xml" "tests=\"2\"" || return
  assert_contains "$evidence/junit.xml" "failures=\"0\"" || return
  assert_file_exists "$evidence/preflight/users.stdout" || return
  assert_contains "$case_root/fake-adb.log" "-P 5038 devices -l" || return
  assert_contains "$case_root/fake-adb.log" "-P 5038 -s fixture-device shell getprop" || return
  assert_contains "$evidence/scenarios/fixture-device-adb/execute.stdout" "repository_root=$case_root" || return
}

test_missing_and_malformed_serial_do_not_contact_adb() {
  local case_root
  case_root="$(new_case invalid-serial)"
  local fake_adb="$case_root/tools/device-test/tests/fake-adb.sh"
  local log="$case_root/fake-adb.log"
  : > "$log"

  FAKE_ADB_LOG="$log" "$case_root/tools/device-test/run.sh" --adb "$fake_adb" >/dev/null 2>&1
  assert_eq "2" "$?" "missing serial exit" || return
  assert_eq "" "$(<"$log")" "missing serial ADB log" || return

  FAKE_ADB_LOG="$log" "$case_root/tools/device-test/run.sh" --serial '../unsafe' --adb "$fake_adb" >/dev/null 2>&1
  assert_eq "2" "$?" "malformed serial exit" || return
  assert_eq "" "$(<"$log")" "malformed serial ADB log" || return

  local invalid_port
  for invalid_port in 0 65536 not-a-port 05038; do
    FAKE_ADB_LOG="$log" "$case_root/tools/device-test/run.sh" \
      --serial fixture-device --adb "$fake_adb" --adb-server-port "$invalid_port" >/dev/null 2>&1
    assert_eq "2" "$?" "invalid ADB port '$invalid_port' exit" || return
  done
  FAKE_ADB_LOG="$log" "$case_root/tools/device-test/run.sh" \
    --serial fixture-device \
    --adb "$fake_adb" \
    --allow-destructive \
    --expected-fingerprint 'bad fingerprint' >/dev/null 2>&1
  assert_eq "2" "$?" "malformed fingerprint exit" || return
  FAKE_ADB_LOG="$log" "$case_root/tools/device-test/run.sh" \
    --serial fixture-device --adb "$fake_adb" --allow-destructive=maybe >/dev/null 2>&1
  assert_eq "2" "$?" "malformed destructive acknowledgement exit" || return
  assert_eq "" "$(<"$log")" "invalid ADB port log" || return
}

test_destructive_authorization_is_exact() {
  local case_root
  case_root="$(new_case destructive-guard)"
  local expected="fixture/device/build:15/TEST/1:userdebug/test-keys"

  local missing_evidence="$case_root/missing-evidence"
  run_case_harness "$case_root" fixture-destructive-guard "$missing_evidence" \
    --expected-fingerprint "$expected" >/dev/null 2>&1
  assert_eq "1" "$?" "missing destructive acknowledgement exit" || return
  assert_file_absent "$missing_evidence/scenarios/fixture-destructive-guard/execute.stdout" || return
  assert_contains "$missing_evidence/summary.properties" "destructive.allowed=0" || return

  local mismatch_evidence="$case_root/mismatch-evidence"
  run_case_harness "$case_root" fixture-destructive-guard "$mismatch_evidence" \
    --allow-destructive \
    --expected-fingerprint "fixture/device/other:15/TEST/1:userdebug/test-keys" >/dev/null 2>&1
  assert_eq "1" "$?" "destructive fingerprint mismatch exit" || return
  assert_file_absent "$mismatch_evidence/scenarios/fixture-destructive-guard/execute.stdout" || return

  local pass_evidence="$case_root/pass-evidence"
  run_case_harness "$case_root" fixture-destructive-guard "$pass_evidence" \
    --allow-destructive \
    --expected-fingerprint "$expected" >/dev/null 2>&1 || return
  assert_contains "$pass_evidence/summary.properties" "status=PASS" || return
  assert_contains "$pass_evidence/summary.properties" "destructive.allowed=1" || return
  assert_contains "$pass_evidence/summary.properties" "destructive.expected_fingerprint=$expected" || return
  assert_contains "$pass_evidence/scenarios/fixture-destructive-guard/execute.stdout" "destructive-executed" || return
}

readonly FIXTURE_FINGERPRINT="fixture/device/build:15/TEST/1:userdebug/test-keys"

# Writes a format-2 attestation; "omit" as the self-update status leaves that item out.
write_attestation_fixture() {
  local path="$1"
  local revision="$2"
  local clone_status="$3"
  local self_update_status="${4:-PASS}"
  local version="${5:-2}"
  {
    printf 'format.version=%s\n' "$version"
    printf 'repository.revision=%s\n' "$revision"
    printf 'device.serial=fixture-device\n'
    printf 'device.fingerprint=%s\n' "$FIXTURE_FINGERPRINT"
    printf 'published.sha256=%064d\n' 0
    [[ "$self_update_status" == "omit" ]] ||
      printf 'normal.self_update_system_installer=%s\n' "$self_update_status"
    printf 'normal.managed_provisioning=PASS\n'
    printf 'normal.clone_package_installer=%s\n' "$clone_status"
    printf 'normal.storage_access_framework=PASS\n'
    printf 'normal.unknown_sources_guidance=PASS\n'
    printf 'normal.pause_unlock_recovery=PASS\n'
    printf 'operator=fixture\n'
    printf 'completed.at.utc=2026-08-02T00:00:00Z\n'
  } > "$path"
}

expect_attestation_rejected() {
  local description="$1"
  shift
  validate_release_attestation "$@" >/dev/null 2>&1
  assert_eq "1" "$?" "$description exit"
}

test_release_attestation_is_exact_and_complete() {
  local valid="$TEMP_ROOT/attestation-valid.properties"
  local expected_hash other_hash
  expected_hash="$(printf '%064d' 0)"
  other_hash="$(printf '%064d' 1)"
  write_attestation_fixture "$valid" revision-a PASS
  validate_release_attestation \
    "$valid" revision-a fixture-device "$FIXTURE_FINGERPRINT" "$expected_hash" || return

  expect_attestation_rejected "stale attestation revision" \
    "$valid" revision-b fixture-device "$FIXTURE_FINGERPRINT" "$expected_hash" || return
  expect_attestation_rejected "stale published-file hash" \
    "$valid" revision-a fixture-device "$FIXTURE_FINGERPRINT" "$other_hash" || return
  expect_attestation_rejected "missing published-file hash" \
    "$valid" revision-a fixture-device "$FIXTURE_FINGERPRINT" "" || return

  local incomplete="$TEMP_ROOT/attestation-incomplete.properties"
  write_attestation_fixture "$incomplete" revision-a NOT_RUN
  expect_attestation_rejected "incomplete attestation" \
    "$incomplete" revision-a fixture-device "$FIXTURE_FINGERPRINT" "$expected_hash" || return

  local no_self_update="$TEMP_ROOT/attestation-no-self-update.properties"
  write_attestation_fixture "$no_self_update" revision-a PASS omit
  expect_attestation_rejected "missing self-update item" \
    "$no_self_update" revision-a fixture-device "$FIXTURE_FINGERPRINT" "$expected_hash" || return

  local self_update_failed="$TEMP_ROOT/attestation-self-update-failed.properties"
  write_attestation_fixture "$self_update_failed" revision-a PASS FAIL
  expect_attestation_rejected "failed self-update item" \
    "$self_update_failed" revision-a fixture-device "$FIXTURE_FINGERPRINT" "$expected_hash" || return

  local format_one="$TEMP_ROOT/attestation-format-one.properties"
  write_attestation_fixture "$format_one" revision-a PASS PASS 1
  expect_attestation_rejected "format 1 attestation" \
    "$format_one" revision-a fixture-device "$FIXTURE_FINGERPRINT" "$expected_hash" || return

  printf 'repositoryXrevision=must-not-match-dotted-key\n' >> "$valid"
  validate_release_attestation \
    "$valid" revision-a fixture-device "$FIXTURE_FINGERPRINT" "$expected_hash" || return

  printf 'repository.revision=revision-a\n' >> "$valid"
  expect_attestation_rejected "duplicate attestation binding" \
    "$valid" revision-a fixture-device "$FIXTURE_FINGERPRINT" "$expected_hash" || return

  local template="$SOURCE_HARNESS_ROOT/release-attestation.properties.template"
  assert_contains "$template" "format.version=2" || return
  assert_contains "$template" "published.sha256=" || return
  assert_contains "$template" "normal.self_update_system_installer=NOT_RUN" || return
  assert_not_contains "$template" "candidate.sha256" || return
}

test_default_adb_port_is_omitted() {
  local case_root
  case_root="$(new_case default-port)"
  local evidence="$case_root/evidence"
  local log="$case_root/fake-adb.log"
  : > "$log"

  FAKE_ADB_LOG="$log" FAKE_ADB_SERIAL="fixture-device" \
  PRISM_DEVICE_TEST_LOCK_ROOT="$case_root/locks" \
    "$case_root/tools/device-test/run.sh" \
      --serial fixture-device \
      --adb "$case_root/tools/device-test/tests/fake-adb.sh" \
      --suite fixture-device-adb \
      --artifacts "$evidence" >/dev/null 2>&1
  assert_eq "0" "$?" "default ADB port exit" || return
  assert_contains "$evidence/summary.properties" "adb.server_port=" || return
  assert_not_contains "$log" "-P " || return
  assert_contains "$log" "-s fixture-device shell getprop" || return
}

test_unavailable_device_fails_preflight() {
  local case_root
  case_root="$(new_case unavailable)"
  local evidence="$case_root/evidence"
  local log="$case_root/fake-adb.log"
  : > "$log"

  FAKE_ADB_LOG="$log" FAKE_ADB_SERIAL="fixture-device" FAKE_ADB_STATE="offline" \
  PRISM_DEVICE_TEST_LOCK_ROOT="$case_root/locks" \
    "$case_root/tools/device-test/run.sh" \
      --serial fixture-device \
      --adb "$case_root/tools/device-test/tests/fake-adb.sh" \
      --suite fixture-pass \
      --artifacts "$evidence" >/dev/null 2>&1
  assert_eq "1" "$?" "offline device exit" || return
  assert_contains "$evidence/summary.properties" "status=FAIL" || return
  assert_contains "$evidence/summary.properties" "reason=preflight_failed" || return
  assert_not_contains "$log" "shell getprop" || return
  assert_file_absent "$evidence/scenarios/fixture-pass/execute.stdout" || return
}

test_unavailable_adb_leaves_failure_evidence() {
  local case_root
  case_root="$(new_case unavailable-adb)"
  local evidence="$case_root/evidence"

  PRISM_DEVICE_TEST_LOCK_ROOT="$case_root/locks" \
    "$case_root/tools/device-test/run.sh" \
      --serial fixture-device \
      --adb "$case_root/does-not-exist/adb" \
      --suite fixture-pass \
      --artifacts "$evidence" >/dev/null 2>&1
  assert_eq "1" "$?" "unavailable ADB exit" || return
  assert_contains "$evidence/summary.properties" "status=FAIL" || return
  assert_contains "$evidence/summary.properties" "reason=host_preflight_failed" || return
  assert_contains "$evidence/junit.xml" "name=\"host-preflight\"" || return
  assert_file_absent "$evidence/preflight/devices.stdout" || return
}

test_evidence_is_not_overwritten() {
  local case_root
  case_root="$(new_case no-overwrite)"
  local evidence="$case_root/evidence"
  mkdir "$evidence"
  printf 'sentinel\n' > "$evidence/sentinel"

  run_case_harness "$case_root" fixture-pass "$evidence" >/dev/null 2>&1
  assert_eq "1" "$?" "existing evidence exit" || return
  assert_contains "$evidence/sentinel" "sentinel" || return
  assert_file_absent "$evidence/summary.properties" || return
}

test_same_device_lock_blocks_before_adb() {
  local case_root
  case_root="$(new_case lock)"
  local evidence="$case_root/evidence"
  local lock_root="$case_root/locks"
  local log="$case_root/fake-adb.log"
  mkdir -p "$lock_root"
  : > "$log"
  exec {held_lock_fd}>"$lock_root/fixture-device.lock"
  flock -n "$held_lock_fd" || return

  FAKE_ADB_LOG="$log" FAKE_ADB_SERIAL="fixture-device" \
  PRISM_DEVICE_TEST_LOCK_ROOT="$lock_root" \
    "$case_root/tools/device-test/run.sh" \
      --serial fixture-device \
      --adb "$case_root/tools/device-test/tests/fake-adb.sh" \
      --suite fixture-pass \
      --artifacts "$evidence" >/dev/null 2>&1
  local code=$?
  flock -u "$held_lock_fd"
  exec {held_lock_fd}>&-

  assert_eq "1" "$code" "same-device lock exit" || return
  assert_eq "" "$(<"$log")" "locked run ADB log" || return
  assert_contains "$evidence/summary.properties" "reason=device_locked" || return
}

test_different_device_lock_does_not_block() {
  local case_root
  case_root="$(new_case different-lock)"
  local evidence="$case_root/evidence"
  local lock_root="$case_root/locks"
  local log="$case_root/fake-adb.log"
  mkdir -p "$lock_root"
  : > "$log"
  exec {held_lock_fd}>"$lock_root/fixture-device.lock"
  flock -n "$held_lock_fd" || return

  FAKE_ADB_LOG="$log" FAKE_ADB_SERIAL="other-device" \
  PRISM_DEVICE_TEST_LOCK_ROOT="$lock_root" \
    "$case_root/tools/device-test/run.sh" \
      --serial other-device \
      --adb "$case_root/tools/device-test/tests/fake-adb.sh" \
      --suite fixture-pass \
      --artifacts "$evidence" >/dev/null 2>&1
  local code=$?
  flock -u "$held_lock_fd"
  exec {held_lock_fd}>&-

  assert_eq "0" "$code" "different-device lock exit" || return
  assert_contains "$evidence/summary.properties" "status=PASS" || return
  assert_contains "$log" "-s other-device shell getprop" || return
}

test_adb_timeout_is_distinct_and_bounded() {
  local case_root
  case_root="$(new_case adb-timeout)"
  local evidence="$case_root/evidence"
  local log="$case_root/fake-adb.log"
  : > "$log"

  FAKE_ADB_LOG="$log" FAKE_ADB_SERIAL="fixture-device" \
  FAKE_ADB_SLEEP_MATCH=" devices -l " FAKE_ADB_SLEEP_SECONDS=5 \
  PRISM_DEVICE_TEST_LOCK_ROOT="$case_root/locks" \
    "$case_root/tools/device-test/run.sh" \
      --serial fixture-device \
      --adb "$case_root/tools/device-test/tests/fake-adb.sh" \
      --suite fixture-pass \
      --artifacts "$evidence" \
      --adb-timeout-seconds 1 >/dev/null 2>&1
  assert_eq "1" "$?" "ADB timeout exit" || return
  assert_contains "$evidence/events.tsv" $'preflight\tdevices\tTIMEOUT' || return
  assert_contains "$evidence/summary.properties" "reason=preflight_failed" || return
}

test_scenario_failure_runs_cleanup() {
  local case_root
  case_root="$(new_case scenario-failure)"
  local evidence="$case_root/evidence"
  local cleanup_marker="$case_root/cleanup.marker"

  FIXTURE_CLEANUP_MARKER="$cleanup_marker" \
    run_case_harness "$case_root" fixture-execute-fail "$evidence" >/dev/null 2>&1
  assert_eq "1" "$?" "scenario failure exit" || return
  assert_contains "$cleanup_marker" "cleanup" || return
  assert_contains "$evidence/events.tsv" $'scenario:fixture-execute-fail\texecute\tFAIL' || return
  assert_contains "$evidence/events.tsv" $'scenario:fixture-execute-fail\tcleanup\tPASS' || return
  assert_contains "$evidence/summary.properties" "status=FAIL" || return
}

test_action_timeout_runs_cleanup() {
  local case_root
  case_root="$(new_case action-timeout)"
  local evidence="$case_root/evidence"
  local cleanup_marker="$case_root/cleanup.marker"
  local active_marker="$case_root/active.marker"

  FIXTURE_SLEEP_SECONDS=5 FIXTURE_CLEANUP_MARKER="$cleanup_marker" FIXTURE_ACTIVE_MARKER="$active_marker" \
    run_case_harness "$case_root" fixture-sleep "$evidence" --action-timeout-seconds 1 >/dev/null 2>&1
  assert_eq "1" "$?" "scenario action timeout exit" || return
  assert_contains "$cleanup_marker" "cleanup" || return
  assert_recorded_process_stopped "$active_marker" || return
  assert_contains "$evidence/events.tsv" $'scenario:fixture-sleep\texecute\tTIMEOUT' || return
  assert_contains "$evidence/junit.xml" "execute TIMEOUT" || return
}

test_cleanup_failure_has_failure_precedence() {
  local case_root
  case_root="$(new_case cleanup-failure)"
  local evidence="$case_root/evidence"

  run_case_harness "$case_root" fixture-cleanup-fail "$evidence" >/dev/null 2>&1
  assert_eq "1" "$?" "cleanup failure exit" || return
  assert_contains "$evidence/events.tsv" $'scenario:fixture-cleanup-fail\tcleanup\tFAIL' || return
  assert_contains "$evidence/junit.xml" "cleanup FAIL" || return
  assert_contains "$evidence/summary.properties" "status=FAIL" || return
}

test_interruption_runs_cleanup() {
  local case_root
  case_root="$(new_case interruption)"
  local evidence="$case_root/evidence"
  local cleanup_marker="$case_root/cleanup.marker"
  local active_marker="$case_root/active.marker"
  local log="$case_root/fake-adb.log"
  : > "$log"

  FAKE_ADB_LOG="$log" FAKE_ADB_SERIAL="fixture-device" \
  FIXTURE_SLEEP_SECONDS=30 FIXTURE_CLEANUP_MARKER="$cleanup_marker" FIXTURE_ACTIVE_MARKER="$active_marker" \
  PRISM_DEVICE_TEST_LOCK_ROOT="$case_root/locks" \
    "$case_root/tools/device-test/run.sh" \
      --serial fixture-device \
      --adb "$case_root/tools/device-test/tests/fake-adb.sh" \
      --suite fixture-sleep \
      --artifacts "$evidence" \
      --action-timeout-seconds 60 >/dev/null 2>&1 &
  local runner_pid=$!

  local attempt
  for ((attempt = 0; attempt < 100; attempt++)); do
    [[ -f "$active_marker" ]] && break
    sleep 0.05
  done
  if [[ ! -f "$active_marker" ]]; then
    kill -TERM "$runner_pid" 2>/dev/null || true
    wait "$runner_pid" 2>/dev/null || true
    fail "interruption fixture never entered execute"
    return
  fi

  kill -TERM "$runner_pid"
  wait "$runner_pid"
  local code=$?
  assert_eq "130" "$code" "interrupted run exit" || return
  assert_contains "$cleanup_marker" "cleanup" || return
  assert_recorded_process_stopped "$active_marker" || return
  assert_contains "$evidence/summary.properties" "reason=interrupted_TERM" || return
  assert_contains "$evidence/summary.properties" "status=FAIL" || return
}

readonly PINNED_RELEASE_CERT="$(sed -n '1p' "$SOURCE_HARNESS_ROOT/release-cert.sha256")"
readonly OTHER_CERT="$(printf '%064d' 7)"

# Fixture "APK": the device model and the fake apksigner read these lines.
write_fixture_apk() {
  local path="$1" package="$2" cert="$3" version_code="$4" version_name="$5" digest="$6"
  mkdir -p "$(dirname "$path")"
  printf 'package=%s\ncert=%s\nversionCode=%s\nversionName=%s\ncertdigest=%s\n' \
    "$package" "$cert" "$version_code" "$version_name" "$digest" > "$path"
}

# A case with a no-op gradlew, debug candidate and test APKs, previous and published release
# APKs, and a device model holding PrismSpace of the given kind with owned profile 10:
#   debug      an older build of the debug lineage
#   previous   the previous published release
#   published  the file to be published
new_device_case() {
  local case_root
  case_root="$(new_case "$1")"
  local installed="$2"
  printf '#!/usr/bin/env bash\nexit 0\n' > "$case_root/gradlew"
  chmod +x "$case_root/gradlew" "$case_root/tools/device-test/release-gate.sh" \
    "$case_root/tools/device-test/tests/fake-apksigner.sh"
  local outputs="$case_root/assembly/build/outputs/apk"
  write_fixture_apk "$outputs/debug/assembly-debug.apk" com.yzddmr6.prismspace debug 30 0.3.0-debug "$OTHER_CERT"
  write_fixture_apk "$outputs/androidTest/debug/assembly-debug-androidTest.apk" \
    com.yzddmr6.prismspace.test debug 1 1 "$OTHER_CERT"
  write_fixture_apk "$case_root/probe/build/outputs/apk/debug/probe-debug.apk" \
    com.yzddmr6.prismprobe debug 1 1 "$OTHER_CERT"
  write_fixture_apk "$case_root/release/PrismSpace-v0.2.1.apk" com.yzddmr6.prismspace release 21 0.2.1 "$PINNED_RELEASE_CERT"
  write_fixture_apk "$case_root/release/PrismSpace-v0.3.0.apk" com.yzddmr6.prismspace release 30 0.3.0 "$PINNED_RELEASE_CERT"
  write_fixture_apk "$case_root/release/Unpinned-v0.3.0.apk" com.yzddmr6.prismspace other 30 0.3.0 "$OTHER_CERT"

  local device="$case_root/device" hash cert=release
  mkdir -p "$device/files"
  printf '0\n10\n' > "$device/users"
  printf '10\n' > "$device/owners"
  case "$installed" in
    debug) cert=debug; hash="$(printf '%064d' 3)" ;;
    previous) hash="$(sha256sum "$case_root/release/PrismSpace-v0.2.1.apk" | awk '{print $1}')" ;;
    published) hash="$(sha256sum "$case_root/release/PrismSpace-v0.3.0.apk" | awk '{print $1}')" ;;
  esac
  printf 'hash=%s\ncert=%s\nversionCode=30\nversionName=%s\ninstaller=com.android.packageinstaller\n' \
    "$hash" "$cert" "$installed" > "$device/pkg-prism"
  printf '%s' "$case_root"
}

write_suite() {
  local case_root="$1" name="$2"
  shift 2
  printf '%s\n' "$@" > "$case_root/tools/device-test/suites/$name.list"
}

run_device_case() {
  local case_root="$1" suite="$2" evidence="$3"
  shift 3
  FAKE_ADB_DEVICE_DIR="$case_root/device" \
    run_case_harness "$case_root" "$suite" "$evidence" "$@" >/dev/null 2>&1
}

property_of() {
  sed -n "s/^$2=//p" "$1" | sed -n '1p'
}

test_deploy_switches_lineage_only_with_authorization() {
  local case_root
  case_root="$(new_device_case lineage-switch previous)"
  write_suite "$case_root" fixture-deploy deploy-debug-candidate

  local refused="$case_root/refused-evidence"
  run_device_case "$case_root" fixture-deploy "$refused" --expected-fingerprint "$FIXTURE_FINGERPRINT"
  assert_eq "1" "$?" "unauthorized lineage switch exit" || return
  assert_not_contains "$case_root/fake-adb.log" "pm uninstall" || return
  assert_not_contains "$case_root/fake-adb.log" "pm remove-user" || return
  assert_contains "$case_root/device/pkg-prism" "cert=release" || return
  assert_eq "$(printf '0\n10')" "$(<"$case_root/device/users")" "unauthorized users" || return

  local evidence="$case_root/evidence"
  run_device_case "$case_root" fixture-deploy "$evidence" \
    --allow-destructive --expected-fingerprint "$FIXTURE_FINGERPRINT" || return
  local scenario="$evidence/scenarios/deploy-debug-candidate"
  local candidate_hash
  candidate_hash="$(sha256sum "$case_root/assembly/build/outputs/apk/debug/assembly-debug.apk" | awk '{print $1}')"
  assert_eq "true" "$(property_of "$scenario/candidate.properties" lineage_switched)" "lineage_switched" || return
  assert_eq "$candidate_hash" "$(property_of "$scenario/candidate.properties" installed_sha256)" "installed hash" || return
  assert_eq "11" "$(property_of "$scenario/candidate.properties" profile_id)" "recreated profile" || return
  assert_eq "10" "$(property_of "$scenario/lineage-switch.properties" removed_profile_ids)" "removed profile" || return
  assert_contains "$scenario/lineage-switch.properties" "uninstalled=true" || return
  assert_contains "$scenario/lineage-switch.properties" "INSTALL_FAILED_UPDATE_INCOMPATIBLE" || return
  assert_contains "$case_root/device/pkg-prism" "cert=debug" || return
  assert_eq "$(printf '0\n11')" "$(<"$case_root/device/users")" "users after switch" || return
  assert_file_absent "$case_root/device/pkg-test" || return
}

test_deploy_updates_compatible_lineage_in_place() {
  local case_root
  case_root="$(new_device_case in-place debug)"
  write_suite "$case_root" fixture-deploy deploy-debug-candidate
  local evidence="$case_root/evidence"
  run_device_case "$case_root" fixture-deploy "$evidence" \
    --allow-destructive --expected-fingerprint "$FIXTURE_FINGERPRINT" || return
  local scenario="$evidence/scenarios/deploy-debug-candidate"
  assert_eq "false" "$(property_of "$scenario/candidate.properties" lineage_switched)" "lineage_switched" || return
  assert_eq "10" "$(property_of "$scenario/candidate.properties" profile_id)" "kept profile" || return
  assert_file_absent "$scenario/lineage-switch.properties" || return
  assert_not_contains "$case_root/fake-adb.log" "pm uninstall com.yzddmr6.prismspace" || return
  assert_not_contains "$case_root/fake-adb.log" "pm remove-user" || return
  assert_eq "installed" "$(property_of "$scenario/candidate.properties" probe_fixture)" "probe fixture" || return
  assert_file_exists "$case_root/device/pkg-probe" || return

  local again="$case_root/evidence-again"
  run_device_case "$case_root" fixture-deploy "$again" \
    --allow-destructive --expected-fingerprint "$FIXTURE_FINGERPRINT" || return
  assert_eq "present" \
    "$(property_of "$again/scenarios/deploy-debug-candidate/candidate.properties" probe_fixture)" "probe fixture kept" || return
  assert_file_exists "$case_root/device/pkg-probe" || return
}

export_published_inputs() {
  local case_root="$1"
  export PRISM_RELEASE_PUBLISHED_APK="$case_root/release/PrismSpace-v0.3.0.apk"
  export PRISM_RELEASE_PREVIOUS_APK="$case_root/release/PrismSpace-v0.2.1.apk"
  PRISM_RELEASE_PUBLISHED_SHA256="$(sha256sum "$PRISM_RELEASE_PUBLISHED_APK" | awk '{print $1}')"
  PRISM_RELEASE_PREVIOUS_SHA256="$(sha256sum "$PRISM_RELEASE_PREVIOUS_APK" | awk '{print $1}')"
  export PRISM_RELEASE_PUBLISHED_SHA256 PRISM_RELEASE_PREVIOUS_SHA256
  export PRISM_RELEASE_PUBLISHED_DEVICE_PATH="/sdcard/Download/PrismSpace-v0.3.0.apk"
}

test_published_prepare_installs_previous_release() {
  local case_root
  case_root="$(new_device_case published-prepare debug)"
  write_suite "$case_root" fixture-prepare published-previous-install
  (
    export_published_inputs "$case_root"
    refused="$case_root/refused-evidence"
    run_device_case "$case_root" fixture-prepare "$refused" --expected-fingerprint "$FIXTURE_FINGERPRINT"
    assert_eq "1" "$?" "unauthorized prepare exit" || exit 1
    assert_not_contains "$case_root/fake-adb.log" "pm uninstall" || exit 1
    assert_contains "$case_root/device/pkg-prism" "cert=debug" || exit 1

    evidence="$case_root/evidence"
    run_device_case "$case_root" fixture-prepare "$evidence" \
      --allow-destructive --expected-fingerprint "$FIXTURE_FINGERPRINT" || exit 1
    result="$evidence/scenarios/published-previous-install/previous-install.properties"
    assert_eq "$PRISM_RELEASE_PREVIOUS_SHA256" "$(property_of "$result" previous_installed_sha256)" "previous hash" || exit 1
    assert_eq "0.2.1" "$(property_of "$result" previous_version_name)" "previous version" || exit 1
    assert_eq "10" "$(property_of "$result" removed_profile_ids)" "removed profile" || exit 1
    assert_eq "$PRISM_RELEASE_PUBLISHED_SHA256" "$(property_of "$result" published_device_sha256)" "Download copy" || exit 1
    assert_contains "$case_root/device/pkg-prism" "cert=release" || exit 1
    assert_eq "0" "$(<"$case_root/device/users")" "users after prepare" || exit 1
    assert_file_exists "$case_root/device/files/_sdcard_Download_PrismSpace-v0.3.0.apk" || exit 1
    assert_file_absent "$case_root/device/files/_data_local_tmp_prismspace-release-gate-previous.apk" || exit 1
    # The prepare stage never installs the file to be published.
    assert_not_contains "$case_root/fake-adb.log" "pm install /sdcard" || exit 1
  )
}

# A vendor clone profile (999, not managed) and another app's work profile (12, managed but
# not ours) are skipped by the removal helper: only PrismSpace's profile 10 is removed.
test_owned_profile_removal_skips_foreign_users() {
  local case_root
  case_root="$(new_device_case foreign-users debug)"
  write_suite "$case_root" fixture-prepare published-previous-install
  printf '0\n10\n12\n999\n' > "$case_root/device/users"
  printf '12 com.example.workapp\n' > "$case_root/device/foreign-owners"
  printf '999 profile.CLONE\n' > "$case_root/device/user-types"
  (
    export_published_inputs "$case_root"
    evidence="$case_root/evidence"
    run_device_case "$case_root" fixture-prepare "$evidence" \
      --allow-destructive --expected-fingerprint "$FIXTURE_FINGERPRINT" || { fail "prepare with foreign users failed"; exit 1; }
    result="$evidence/scenarios/published-previous-install/previous-install.properties"
    assert_eq "10" "$(property_of "$result" removed_profile_ids)" "removed profile" || exit 1
    assert_eq "$(printf '0\n12\n999')" "$(<"$case_root/device/users")" "foreign users kept" || exit 1
    assert_not_contains "$case_root/fake-adb.log" "remove-user 12" || exit 1
    assert_not_contains "$case_root/fake-adb.log" "remove-user 999" || exit 1
  )
}

# Device policy keeps PrismSpace's profile-owner record of a removed user for a while (and
# lists an older one, user 9, that was never cleaned up); uninstalling while any record is
# listed fails. The prepare stage waits for both facts, then uninstalls exactly once, after
# the last device-policy read.
test_uninstall_waits_for_owner_records_to_clear() {
  local case_root
  case_root="$(new_device_case owner-lag debug)"
  write_suite "$case_root" fixture-prepare published-previous-install
  printf '3\n' > "$case_root/device/owner-lag"
  printf '9 2\n' > "$case_root/device/stale-owners"
  (
    export_published_inputs "$case_root"
    evidence="$case_root/evidence"
    run_device_case "$case_root" fixture-prepare "$evidence" \
      --allow-destructive --expected-fingerprint "$FIXTURE_FINGERPRINT" || { fail "prepare with lagging owner records failed"; exit 1; }
    scenario="$evidence/scenarios/published-previous-install"
    assert_eq "true" "$(property_of "$scenario/owner-release.txt" users_gone)" "users_gone" || exit 1
    assert_eq "true" "$(property_of "$scenario/owner-release.txt" owner_records_gone)" "owner_records_gone" || exit 1
    assert_contains "$scenario/uninstall.txt" "Success" || exit 1
    assert_eq "0" "$(<"$scenario/uninstall.txt.exit-code")" "uninstall exit code" || exit 1
    assert_contains "$scenario/previous-install.properties" "uninstalled=true" || exit 1
    log="$case_root/fake-adb.log"
    uninstall_line="$(grep -nF "pm\\ uninstall\\ com.yzddmr6.prismspace\\'" "$log" | cut -d: -f1)"
    assert_eq "1" "$(printf '%s\n' "$uninstall_line" | grep -c .)" "PrismSpace uninstall attempts" || exit 1
    # Removal reads device policy once; the lagging record of user 10 is listed for 3 more.
    policy_reads_before="$(head -n "$uninstall_line" "$log" | grep -cF "dumpsys\\ device_policy")"
    ((policy_reads_before >= 4)) || { fail "uninstall after only $policy_reads_before device-policy reads"; exit 1; }
  )
}

# A driver that reports an explicit failure (here RootDenied after the lineage switch gave
# PrismSpace a new uid) fails the stage at once with the driver's own line, not after the
# bounded wait for a profile that cannot appear.
test_driver_failure_is_reported_at_once() {
  local case_root
  case_root="$(new_device_case root-denied previous)"
  write_suite "$case_root" fixture-deploy deploy-debug-candidate
  : > "$case_root/device/root-denied"
  local evidence="$case_root/evidence" started=$SECONDS
  run_device_case "$case_root" fixture-deploy "$evidence" \
    --allow-destructive --expected-fingerprint "$FIXTURE_FINGERPRINT"
  assert_eq "1" "$?" "root-denied deploy exit" || return
  ((SECONDS - started < 60)) || { fail "driver failure waited $((SECONDS - started))s"; return 1; }
  assert_contains "$evidence/scenarios/deploy-debug-candidate/execute.stderr" \
    "Root channel resolution returned Unavailable(reason=RootDenied)" || return
  assert_not_contains "$evidence/scenarios/deploy-debug-candidate/execute.stderr" "No structurally healthy" || return
}

# `pm path` exits 1 for an absent package: on a device without PrismSpace the prepare stage
# records the absence and installs the previous release instead of ending silently.
test_published_prepare_without_prismspace() {
  local case_root
  case_root="$(new_device_case no-prism debug)"
  write_suite "$case_root" fixture-prepare published-previous-install
  rm -f "$case_root/device/pkg-prism"
  printf '0\n' > "$case_root/device/users"
  : > "$case_root/device/owners"
  (
    export_published_inputs "$case_root"
    evidence="$case_root/evidence"
    run_device_case "$case_root" fixture-prepare "$evidence" \
      --allow-destructive --expected-fingerprint "$FIXTURE_FINGERPRINT" || { fail "prepare without PrismSpace failed"; exit 1; }
    result="$evidence/scenarios/published-previous-install/previous-install.properties"
    assert_contains "$result" "installed_path_before=" || exit 1
    assert_eq "" "$(property_of "$result" installed_path_before)" "installed path before" || exit 1
    assert_eq "$PRISM_RELEASE_PREVIOUS_SHA256" "$(property_of "$result" previous_installed_sha256)" "previous hash" || exit 1
    assert_not_contains "$result" "uninstalled=true" || exit 1
  )
}

# The wait is bounded and its failure names the fact that stayed false; nothing is uninstalled.
# With both facts true, a failing uninstall leaves pm's output and fails once (no retry).
test_uninstall_wait_and_failure_are_never_silent() {
  local case_root
  case_root="$(new_device_case owner-stuck debug)"
  write_suite "$case_root" fixture-prepare published-previous-install
  printf '1000000\n' > "$case_root/device/owner-lag"
  (
    export_published_inputs "$case_root"
    evidence="$case_root/evidence"
    PRISM_DEVICE_OWNER_RELEASE_TIMEOUT_SECONDS=2 run_device_case "$case_root" fixture-prepare "$evidence" \
      --allow-destructive --expected-fingerprint "$FIXTURE_FINGERPRINT"
    assert_eq "1" "$?" "stuck owner record exit" || exit 1
    scenario="$evidence/scenarios/published-previous-install"
    assert_contains "$scenario/execute.stderr" \
      "Device policy still lists com.yzddmr6.prismspace as profile owner after 2s: users 10" || exit 1
    assert_eq "true" "$(property_of "$scenario/owner-release.txt" users_gone)" "users_gone" || exit 1
    assert_contains "$scenario/owner-release.txt" "owner_records_gone=false (profile owner of users: 10)" || exit 1
    assert_not_contains "$case_root/fake-adb.log" "pm\\ uninstall\\ com.yzddmr6.prismspace\\'" || exit 1
    assert_file_absent "$scenario/uninstall.txt" || exit 1
  ) || return

  case_root="$(new_device_case uninstall-fails debug)"
  write_suite "$case_root" fixture-prepare published-previous-install
  : > "$case_root/device/uninstall-fails"
  (
    export_published_inputs "$case_root"
    evidence="$case_root/evidence"
    run_device_case "$case_root" fixture-prepare "$evidence" \
      --allow-destructive --expected-fingerprint "$FIXTURE_FINGERPRINT"
    assert_eq "1" "$?" "failing uninstall exit" || exit 1
    scenario="$evidence/scenarios/published-previous-install"
    assert_contains "$scenario/uninstall.txt" "Failure [DELETE_FAILED_INTERNAL_ERROR]" || exit 1
    assert_eq "1" "$(<"$scenario/uninstall.txt.exit-code")" "uninstall exit code" || exit 1
    assert_contains "$scenario/execute.stderr" "failed with no profile-owner record left" || exit 1
    assert_eq "1" "$(grep -cF "pm\\ uninstall\\ com.yzddmr6.prismspace\\'" "$case_root/fake-adb.log")" "uninstall attempts" || exit 1
  )
}

# A stage that creates a dual space says so: a managed profile of user 0 owned by another
# app fails its precondition before anything is changed; a vendor clone profile does not.
test_foreign_managed_profile_fails_slot_precondition() {
  local case_root
  case_root="$(new_device_case foreign-slot previous)"
  write_suite "$case_root" fixture-deploy deploy-debug-candidate
  printf '0\n12\n999\n' > "$case_root/device/users"
  : > "$case_root/device/owners"
  printf '12 com.example.workapp\n' > "$case_root/device/foreign-owners"
  printf '999 profile.CLONE\n' > "$case_root/device/user-types"
  run_device_case "$case_root" fixture-deploy "$case_root/evidence" \
    --allow-destructive --expected-fingerprint "$FIXTURE_FINGERPRINT"
  assert_eq "1" "$?" "occupied slot exit" || return
  assert_not_contains "$case_root/fake-adb.log" "pm remove-user" || return
  assert_not_contains "$case_root/fake-adb.log" "pm uninstall" || return

  rm -f "$case_root/device/foreign-owners"
  printf '0\n999\n' > "$case_root/device/users"
  run_device_case "$case_root" fixture-deploy "$case_root/evidence-clone-only" \
    --allow-destructive --expected-fingerprint "$FIXTURE_FINGERPRINT" || { fail "a clone profile blocked deployment"; return 1; }
  assert_eq "$(printf '0\n999\n11')" "$(<"$case_root/device/users")" "clone profile kept" || return
  assert_not_contains "$case_root/fake-adb.log" "remove-user 999" || return
}

test_published_artifact_requires_hash_in_both_users() {
  local case_root
  case_root="$(new_device_case published-proof published)"
  write_suite "$case_root" fixture-published published-artifact
  (
    export_published_inputs "$case_root"
    evidence="$case_root/evidence"
    run_device_case "$case_root" fixture-published "$evidence" || exit 1
    proof="$evidence/scenarios/published-artifact/published-artifact.properties"
    assert_eq "$PRISM_RELEASE_PUBLISHED_SHA256" "$(property_of "$proof" parent_sha256)" "parent hash" || exit 1
    assert_eq "$PRISM_RELEASE_PUBLISHED_SHA256" "$(property_of "$proof" profile_sha256)" "profile hash" || exit 1
    assert_eq "com.android.packageinstaller" "$(property_of "$proof" installer_package)" "installer" || exit 1
    assert_eq "com.yzddmr6.prismspace" "$(property_of "$proof" profile_owner)" "owner" || exit 1

    printf '%064d\n' 5 > "$case_root/device/profile-stale"
    stale="$case_root/stale-evidence"
    run_device_case "$case_root" fixture-published "$stale"
    assert_eq "1" "$?" "dual-space hash mismatch exit" || exit 1
    assert_contains "$stale/scenarios/published-artifact/execute.stderr" \
      "Dual-space base APK is not the published file" || exit 1
    rm -f "$case_root/device/profile-stale"

    sed -i "s/^hash=.*/hash=$(printf '%064d' 6)/" "$case_root/device/pkg-prism"
    other="$case_root/other-evidence"
    run_device_case "$case_root" fixture-published "$other"
    assert_eq "1" "$?" "main-user hash mismatch exit" || exit 1
    assert_contains "$other/scenarios/published-artifact/execute.stderr" \
      "Main-user base APK is not the published file" || exit 1
  )
}

run_gate_inputs_case() {
  local case_root="$1" published="$2" evidence="$3"
  local log="$case_root/fake-adb.log"
  : > "$log"
  write_attestation_fixture "$case_root/attestation.properties" revision-a PASS
  FAKE_ADB_LOG="$log" PRISM_DEVICE_TEST_LOCK_ROOT="$case_root/locks" \
    "$case_root/tools/device-test/release-gate.sh" \
      --serial fixture-device \
      --adb "$case_root/tools/device-test/tests/fake-adb.sh" \
      --expected-fingerprint "$FIXTURE_FINGERPRINT" \
      --allow-destructive \
      --published-apk "$published" \
      --previous-apk "$case_root/release/PrismSpace-v0.2.1.apk" \
      --attestation "$case_root/attestation.properties" \
      --apksigner "$case_root/tools/device-test/tests/fake-apksigner.sh" \
      --artifacts "$evidence" >/dev/null 2>&1
}

test_gate_rejects_unpinned_certificate_before_device() {
  local case_root
  case_root="$(new_device_case gate-certificate previous)"

  local evidence="$case_root/evidence"
  run_gate_inputs_case "$case_root" "$case_root/release/Unpinned-v0.3.0.apk" "$evidence"
  assert_eq "1" "$?" "unpinned certificate exit" || return
  assert_contains "$evidence/summary.properties" "status=FAIL" || return
  assert_contains "$evidence/summary.properties" "reason=published_certificate_mismatch" || return
  assert_contains "$evidence/summary.properties" "release.ready=false" || return
  assert_contains "$evidence/junit.xml" 'name="published-inputs"><failure' || return
  assert_file_absent "$evidence/local.stdout" || return
  assert_eq "" "$(<"$case_root/fake-adb.log")" "ADB contact before the certificate check" || return

  # With the pinned certificate the inputs pass; the fixture has no git checkout, so the
  # local gate is the stage that stops this run.
  local pinned="$case_root/pinned-evidence"
  run_gate_inputs_case "$case_root" "$case_root/release/PrismSpace-v0.3.0.apk" "$pinned"
  assert_eq "1" "$?" "pinned certificate run exit" || return
  assert_contains "$pinned/summary.properties" "published_inputs.status=PASS" || return
  assert_contains "$pinned/summary.properties" "published.certificate.sha256=$PINNED_RELEASE_CERT" || return
  assert_contains "$pinned/summary.properties" "reason=local_gate_failed" || return
  assert_contains "$pinned/published-inputs/published-inputs.properties" \
    "published_device_path=/sdcard/Download/PrismSpace-v0.3.0.apk" || return

  "$case_root/tools/device-test/release-gate.sh" --serial fixture-device \
    --expected-fingerprint "$FIXTURE_FINGERPRINT" --allow-destructive \
    --attestation "$case_root/attestation.properties" >/dev/null 2>&1
  assert_eq "2" "$?" "readiness mode without published APK exit" || return
  "$case_root/tools/device-test/release-gate.sh" --serial fixture-device \
    --expected-fingerprint "$FIXTURE_FINGERPRINT" --allow-destructive --automated-only \
    --published-apk "$case_root/release/PrismSpace-v0.3.0.apk" >/dev/null 2>&1
  assert_eq "2" "$?" "automated-only with published APK exit" || return
}

# --- UI library (pure parts against hierarchies captured on the real device) -------------

readonly UI_FIXTURES="$TESTS_ROOT/fixtures/ui"

# Runs a command with common.sh and ui.sh sourced against a fake adb whose screen is frozen
# on the given hierarchy fixture.
with_ui_lib() {
  local screen="$1" evidence="$2"
  shift 2
  mkdir -p "$evidence"
  (
    set -uo pipefail
    export FAKE_ADB_LOG="$evidence/fake-adb.log" FAKE_ADB_SERIAL=fixture-device FAKE_ADB_UI_XML="$screen"
    export PRISM_DEVICE_ADB="$TESTS_ROOT/fake-adb.sh" PRISM_DEVICE_SERIAL=fixture-device
    export PRISM_DEVICE_ADB_TIMEOUT_SECONDS=5 PRISM_DEVICE_RUN_DIR="$evidence"
    export PRISM_DEVICE_SCENARIO_DIR="$evidence" PRISM_DEVICE_REPOSITORY_ROOT="$evidence"
    export UI_SETTLE_SECONDS=0
    source "$SOURCE_HARNESS_ROOT/lib/common.sh"
    source "$SOURCE_HARNESS_ROOT/lib/ui.sh"
    "$@"
  )
}

test_ui_hierarchy_selectors() {
  local spaces="$UI_FIXTURES/spaces-dual-segment.xml"
  local settings="$UI_FIXTURES/settings-delete-row.xml"
  local risk="$UI_FIXTURES/unknown-sources-risk-dialog.xml"
  local evidence="$TEMP_ROOT/ui-selectors"
  assert_eq "236 348 354 400" "$(with_ui_lib "$spaces" "$evidence" ui_find_bounds "$spaces" 'text=主空间')" "segment by text" || return
  # "设置" is both an app row and the bottom navigation label; last: picks the navigation.
  assert_eq "245 897 336 956" "$(with_ui_lib "$spaces" "$evidence" ui_find_bounds "$spaces" 'text=设置')" "first 设置" || return
  assert_eq "918 2267 987 2312" "$(with_ui_lib "$spaces" "$evidence" ui_find_bounds "$spaces" 'last:text=设置')" "last 设置" || return
  assert_eq "187 524 496 576" "$(with_ui_lib "$spaces" "$evidence" ui_find_bounds "$spaces" 'text~=双开空间内')" "contained text" || return
  assert_eq "970 550" "$(with_ui_lib "$spaces" "$evidence" ui_find_center "$spaces" 'desc=列表视图')" "content-desc center" || return
  assert_eq "314 1968" "$(with_ui_lib "$settings" "$evidence" ui_find_center "$settings" 'text=删除双开空间')" "settings row center" || return
  with_ui_lib "$spaces" "$evidence" ui_find_bounds "$spaces" 'text=主' && { fail "exact text matched a prefix"; return; }
  with_ui_lib "$spaces" "$evidence" ui_find_bounds "$spaces" 'bogus=x' 2>/dev/null
  assert_eq "2" "$?" "invalid selector exit" || return
  # A match near the top of a large hierarchy must survive pipefail (no SIGPIPE false negative).
  local attempt
  for attempt in 1 2 3 4 5 6 7 8; do
    with_ui_lib "$spaces" "$evidence" ui_has "$spaces" 'text=主空间' || { fail "early match lost (attempt $attempt)"; return; }
  done
  assert_eq "app.yzddmr6" "$(with_ui_lib "$spaces" "$evidence" ui_find_bounds "$spaces" 'id=com.yzddmr6.prismspace:id/container' | awk '{print "app.yzddmr6"}')" "resource-id" || return
  # Checkable state: the HyperOS unknown-sources risk dialog checkbox (content-desc).
  local ack='我已知晓可能存在的风险，并自愿承担可能导致的后果'
  with_ui_lib "$risk" "$evidence" ui_has "$risk" "unchecked:desc=$ack" || { fail "unchecked risk checkbox not found"; return; }
  with_ui_lib "$risk" "$evidence" ui_has "$risk" "checked:desc=$ack" && { fail "checked: matched an unchecked box"; return; }
  # Multi-window dump (uiautomator dump --windows): a bottom sheet is its own window, which
  # a single-window dump can miss; the window layer is carried per node.
  local sheet="$UI_FIXTURES/clone-sheet-windows.xml"
  assert_eq "540 2257" "$(with_ui_lib "$sheet" "$evidence" ui_find_center "$sheet" 'text=准备安装包')" "sheet button" || return
  assert_eq "0" "$(with_ui_lib "$sheet" "$evidence" ui_nodes "$sheet" | awk -F '\t' '$1 == "准备安装包" { print $13 }')" "sheet window layer" || return
  assert_eq "2" "$(with_ui_lib "$sheet" "$evidence" ui_nodes "$sheet" | awk -F '\t' 'NR == 1 { print $13 }')" "first window layer" || return
  local texts
  texts="$(with_ui_lib "$settings" "$evidence" ui_visible_texts "$settings")"
  [[ "$texts" == *"危险区 | 删除双开空间 | 永久删除双开空间及其中所有分身的数据"* ]] || fail "visible texts: $texts"
}

test_ui_capture_evidence_without_hierarchy() {
  local spaces="$UI_FIXTURES/spaces-dual-segment.xml"
  local evidence="$TEMP_ROOT/ui-capture" output code
  # Captured: screenshot and hierarchy, nothing reported.
  output="$(with_ui_lib "$spaces" "$evidence/ok" ui_capture_evidence parent)"
  code=$?
  assert_eq "0" "$code" "capture exit" || return
  assert_eq "" "$output" "nothing reported when captured" || return
  [[ -s "$evidence/ok/parent-screen.png" ]] || { fail "screenshot missing"; return; }
  assert_contains "$evidence/ok/parent-window.xml" "<hierarchy" || return
  # Not captured: the tool's own error is kept, the screenshot too, and the caller does not fail.
  output="$(FAKE_ADB_UI_ERROR='ERROR: null root node returned by UiTestAutomationBridge.' \
    with_ui_lib "$spaces" "$evidence/missing" ui_capture_evidence profile)"
  code=$?
  assert_eq "0" "$code" "not-captured exit" || return
  [[ "$output" == "hierarchy not captured: profile: ERROR: null root node returned by UiTestAutomationBridge."* ]] \
    || { fail "not-captured report: $output"; return; }
  assert_contains "$evidence/missing/profile-hierarchy-error.txt" "null root node" || return
  [[ ! -e "$evidence/missing/profile-window.xml" ]] || { fail "an empty hierarchy file was left as evidence"; return; }
  [[ -s "$evidence/missing/profile-screen.png" ]] || fail "screenshot not kept"
}

test_ui_bounded_wait_leaves_evidence() {
  local spaces="$UI_FIXTURES/spaces-dual-segment.xml"
  local evidence="$TEMP_ROOT/ui-wait" started code
  started=$SECONDS
  with_ui_lib "$spaces" "$evidence" ui_wait_for 2 'text=不存在的按钮' probe 2> "$evidence.stderr"
  code=$?
  assert_eq "1" "$code" "timeout exit" || return
  ((SECONDS - started < 15)) || { fail "wait was not bounded: $((SECONDS - started))s"; return; }
  assert_contains "$evidence.stderr" "reason=ui_timeout step=probe" || return
  assert_contains "$evidence.stderr" "none of [text=不存在的按钮] appeared within 2s" || return
  assert_contains "$evidence.stderr" "on screen: [主空间 | 双开空间 | 在双开空间内搜索" || return
  assert_contains "$evidence.stderr" "focus=[0 fixture.app fixture.app.Main]" || return
  assert_file_exists "$evidence/001-probe-FAILED.xml" || return
  assert_file_exists "$evidence/002-probe-FAILED.png" || return

  # A blocking screen (for example an install captcha) fails at once with its reason code.
  local blocked="$TEMP_ROOT/ui-blocked"
  started=$SECONDS
  with_ui_lib "$spaces" "$blocked" eval '
    UI_BLOCKER_SPECS=("text~=批量"); UI_BLOCKER_REASONS=(install_captcha)
    ui_wait_for 30 "text=不存在的按钮" blocked' 2> "$blocked.stderr"
  assert_eq "1" "$?" "blocked exit" || return
  assert_contains "$blocked.stderr" "reason=install_captcha" || return
  ((SECONDS - started < 10)) || { fail "blocking screen did not fail at once"; return; }

  # A drive rule taps the center of the matched node; nothing else is tapped.
  local drive="$TEMP_ROOT/ui-drive"
  with_ui_lib "$spaces" "$drive" eval '
    never() { return 1; }
    ui_drive_until 1 drive never "text=没有这个 -> text=也没有" "text=主空间 -> last:text=设置"' 2>/dev/null
  assert_eq "1" "$?" "drive timeout exit" || return
  assert_contains "$drive/fake-adb.log" "shell input tap 952 2289" || return
  assert_not_contains "$drive/fake-adb.log" "shell input tap 295 374" || return
  assert_contains "$drive/prompts.log" "text=主空间 -> last:text=设置" || return
}

test_ui_label_table() {
  local root="$TEMP_ROOT/ui-labels"
  mkdir -p "$root/mobile/src/main/res/values-zh" "$root/mobile/src/main/res/values"
  cat > "$root/mobile/src/main/res/values-zh/strings.xml" <<'EOF'
<resources>
    <string name="lz_nav_home">首页</string>
    <string name="lz_quote">别 \'担心\' &amp; 继续</string>
    <string name="lz_done_title">「%1$s」已安装</string>
</resources>
EOF
  printf '<resources><string name="lz_nav_home">Home</string></resources>\n' > "$root/mobile/src/main/res/values/strings.xml"
  local table='
# comment
home     | app  | lz_nav_home
quote    | app  | lz_quote
done     | app~ | lz_done_title
accept   | rom  | 接受并继续 | HyperOS OS3.0.307 managedprovisioning
'
  resolve_labels() {
    ui_labels_load "$1" "$2" || return 1
    printf '%s|%s|%s|%s\n' "$(ui_label home)" "$(ui_label quote)" "$(ui_label done)" "$(ui_label accept)"
    printf '%s|%s\n' "${UI_LABEL_SOURCES[done]}" "${UI_LABEL_SOURCES[accept]}"
    if ui_label missing 2>/dev/null; then echo "missing-resolved"; fi
  }
  local output
  output="$(with_ui_lib /dev/null "$root/evidence" resolve_labels "$table" "$root")" ||
    { fail "label table did not load"; return; }
  assert_eq "首页|别 '担心' & 继续|」已安装|接受并继续
resource-fragment:lz_done_title|rom:HyperOS OS3.0.307 managedprovisioning" "$output" "resolved labels" || return

  with_ui_lib /dev/null "$root/evidence" ui_labels_load "x | app | lz_done_title" "$root" 2>/dev/null &&
    { fail "a format string was accepted as an exact label"; return; }
  with_ui_lib /dev/null "$root/evidence" ui_labels_load "x | app | lz_absent" "$root" 2>/dev/null &&
    { fail "a missing resource was accepted"; return; }
  with_ui_lib /dev/null "$root/evidence" ui_labels_load "x | web | y" "$root" 2>/dev/null &&
    { fail "an unknown label kind was accepted"; return; }
  return 0
}

test_help_and_shell_syntax() {
  bash -n \
    "$SOURCE_HARNESS_ROOT/run.sh" \
    "$SOURCE_HARNESS_ROOT/release-gate.sh" \
    "$SOURCE_HARNESS_ROOT/lib/"*.sh \
    "$SOURCE_HARNESS_ROOT/scenarios/"*.sh \
    "$TESTS_ROOT/fake-adb.sh" \
    "$TESTS_ROOT/device-model.sh" \
    "$TESTS_ROOT/fake-apksigner.sh" \
    "$TESTS_ROOT/fixtures/scenarios/"*.sh || return
  local output
  output="$($SOURCE_HARNESS_ROOT/run.sh --help)" || return
  [[ "$output" == *"--serial SERIAL"* ]] || fail "help omits required serial"
  [[ "$output" == *"never inferred"* ]] || fail "help omits explicit selection guarantee"
  output="$($SOURCE_HARNESS_ROOT/release-gate.sh --help)" || return
  [[ "$output" == *"--published-apk PATH"* ]] || fail "gate help omits the published APK"
  [[ "$output" == *"--previous-apk PATH"* ]] || fail "gate help omits the previous APK"
}

run_test() {
  local name="$1"
  local function_name="$2"
  printf 'TEST %s ... ' "$name"
  if "$function_name"; then
    PASSED=$((PASSED + 1))
    echo "PASS"
  else
    FAILED=$((FAILED + 1))
    echo "FAIL"
  fi
}

run_test "success and configured ADB" test_success_and_configured_adb
run_test "serial validation" test_missing_and_malformed_serial_do_not_contact_adb
run_test "destructive authorization" test_destructive_authorization_is_exact
run_test "release attestation" test_release_attestation_is_exact_and_complete
run_test "default ADB port" test_default_adb_port_is_omitted
run_test "unavailable device" test_unavailable_device_fails_preflight
run_test "unavailable ADB evidence" test_unavailable_adb_leaves_failure_evidence
run_test "evidence non-overwrite" test_evidence_is_not_overwritten
run_test "same-device lock" test_same_device_lock_blocks_before_adb
run_test "different-device lock" test_different_device_lock_does_not_block
run_test "ADB timeout" test_adb_timeout_is_distinct_and_bounded
run_test "scenario failure cleanup" test_scenario_failure_runs_cleanup
run_test "scenario timeout cleanup" test_action_timeout_runs_cleanup
run_test "cleanup failure precedence" test_cleanup_failure_has_failure_precedence
run_test "interruption cleanup" test_interruption_runs_cleanup
run_test "lineage switch authorization" test_deploy_switches_lineage_only_with_authorization
run_test "in-place candidate update" test_deploy_updates_compatible_lineage_in_place
run_test "published prepare" test_published_prepare_installs_previous_release
run_test "owned removal skips foreign users" test_owned_profile_removal_skips_foreign_users
run_test "uninstall waits for owner records" test_uninstall_waits_for_owner_records_to_clear
run_test "uninstall wait and failure evidence" test_uninstall_wait_and_failure_are_never_silent
run_test "published prepare without PrismSpace" test_published_prepare_without_prismspace
run_test "driver failure reported at once" test_driver_failure_is_reported_at_once
run_test "foreign managed profile slot" test_foreign_managed_profile_fails_slot_precondition
run_test "published hash in both users" test_published_artifact_requires_hash_in_both_users
run_test "published certificate pin" test_gate_rejects_unpinned_certificate_before_device
run_test "UI hierarchy selectors" test_ui_hierarchy_selectors
run_test "UI evidence without hierarchy" test_ui_capture_evidence_without_hierarchy
run_test "UI bounded wait evidence" test_ui_bounded_wait_leaves_evidence
run_test "UI label table" test_ui_label_table
run_test "help and shell syntax" test_help_and_shell_syntax

printf 'RESULT passed=%s failed=%s\n' "$PASSED" "$FAILED"
((FAILED == 0))
