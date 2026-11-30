#!/usr/bin/env bash
set -euo pipefail

source "${PRISM_DEVICE_TEST_COMMON:?}"
source "$(dirname "$PRISM_DEVICE_TEST_COMMON")/prism-device.sh"
require_device_test_environment

# Deploys the debug candidate. An update-compatible install is updated in place. An install
# signed with a different certificate (for example the release lineage left by the previous
# published-artifact stage) is replaced: its owned profiles are removed, PrismSpace is
# uninstalled, the candidate is installed fresh, and one profile is created through the
# production root path so the destructive lifecycle stage starts from a healthy profile.
# Both branches require the gate's explicit destructive authorization. It also puts the
# PrismProbe fixture in the main space when absent and leaves it there for later stages.

readonly PRISM_PACKAGE="com.yzddmr6.prismspace"
readonly REMOTE_APK="/data/local/tmp/prismspace-release-gate-candidate.apk"
readonly REMOTE_TEST_APK="/data/local/tmp/prismspace-release-gate-deploy-test.apk"
readonly BASELINE_FILE="$PRISM_DEVICE_SCENARIO_DIR/baseline.properties"
readonly SWITCH_FILE="$PRISM_DEVICE_SCENARIO_DIR/lineage-switch.properties"
readonly CREATE_METHOD="com.yzddmr6.prismspace.device.ProfileLifecycleDriverTest#createProfileThroughProductionPath"

read_property() {
  sed -n "s/^$2=//p" "$1" | sed -n '1p'
}

precondition() {
  require_destructive_authorization
  local current_user
  current_user="$(device_adb shell am get-current-user | prism_trim_cr | tr -d '\n')"
  [[ "$current_user" == "0" ]] || { echo "Candidate deployment requires parent user 0" >&2; return 1; }
  local root_id
  root_id="$(prism_root_shell id)"
  [[ "$root_id" == uid=0* ]] || { echo "Root unavailable for candidate deployment" >&2; return 1; }

  local installed_path
  installed_path="$(prism_package_path 0 "$PRISM_PACKAGE")"
  [[ -n "$installed_path" ]] || { echo "PrismSpace is not installed in parent" >&2; return 1; }
  # A lineage switch creates a dual space, so the managed-profile slot must not be taken.
  prism_require_no_foreign_managed_profile "$PRISM_PACKAGE" "$PRISM_DEVICE_SCENARIO_DIR"

  # A healthy owned profile is required for an in-place update; a lineage switch removes it.
  local owners="$PRISM_DEVICE_SCENARIO_DIR/owners-before.txt"
  prism_capture_owners "$owners"
  local profile_id
  profile_id="$(prism_require_single_owned_profile "$owners" "$PRISM_PACKAGE" 2>/dev/null || true)"
  if [[ "$profile_id" =~ ^[0-9]+$ ]] &&
     { [[ "$(prism_user_state "$profile_id")" != "RUNNING_UNLOCKED" ]] ||
       [[ "$(prism_package_path "$profile_id" "$PRISM_PACKAGE")" != "$installed_path" ]]; }; then
    profile_id=""
  fi

  {
    printf 'profile_id=%s\n' "$profile_id"
    printf 'installed_path_before=%s\n' "$installed_path"
    printf 'installed_hash_before=%s\n' "$(prism_root_sha256 "$installed_path")"
  } > "$BASELINE_FILE"
}

switch_lineage() {
  local install_output="$1"
  {
    printf 'lineage_switch_started=true\n'
    printf 'rejected_update=%s\n' "$(printf '%s' "$install_output" | tr '\n' ' ')"
    printf 'previous_installed_sha256=%s\n' "$(read_property "$BASELINE_FILE" installed_hash_before)"
  } > "$SWITCH_FILE"

  prism_remove_owned_profiles "$PRISM_PACKAGE" "$PRISM_DEVICE_SCENARIO_DIR"
  prism_root_shell "pm uninstall $PRISM_TEST_PACKAGE" >/dev/null 2>&1 || true
  local uninstall_output
  uninstall_output="$(prism_root_shell "pm uninstall $PRISM_PACKAGE")"
  printf '%s\n' "$uninstall_output" > "$PRISM_DEVICE_SCENARIO_DIR/uninstall.txt"
  [[ "$uninstall_output" == *"Success"* ]] || {
    echo "Uninstalling the differently signed PrismSpace failed: $uninstall_output" >&2
    return 1
  }
  printf 'removed_profile_ids=%s\n' "$(tr '\n' ' ' < "$PRISM_DEVICE_SCENARIO_DIR/removed-profile-ids.txt" | sed 's/ $//')" \
    >> "$SWITCH_FILE"
  printf 'uninstalled=true\n' >> "$SWITCH_FILE"

  local verifier max_users
  verifier="$(prism_read_verifier_setting)"
  max_users="$(prism_read_max_users_property)"
  printf 'verifier=%s\nfw_max_users=%s\n' "$verifier" "$max_users" >> "$SWITCH_FILE"

  local fresh_output
  fresh_output="$(prism_root_shell "pm install -t $REMOTE_APK")"
  printf '%s\n' "$fresh_output" > "$PRISM_DEVICE_SCENARIO_DIR/install-fresh.txt"
  [[ "$fresh_output" == *"Success"* ]] || {
    echo "Fresh candidate install failed: $fresh_output" >&2
    return 1
  }

  prism_install_test_driver 0 "$REMOTE_TEST_APK"
  local create_output="$PRISM_DEVICE_SCENARIO_DIR/create-driver.txt"
  prism_run_driver 0 "$CREATE_METHOD" "$create_output"
  local new_profile_id
  new_profile_id="$(prism_wait_for_healthy_owner \
    "$PRISM_PACKAGE" "$PRISM_DEVICE_SCENARIO_DIR/owners-after-create.txt" 300)"
  if prism_driver_has_explicit_failure "$create_output"; then
    echo "Profile creation driver reported an explicit failure" >&2
    return 1
  fi
  [[ "$(prism_read_verifier_setting)" == "$verifier" ]] || {
    echo "verifier_verify_adb_installs was not restored after provisioning" >&2
    return 1
  }
  [[ "$(prism_read_max_users_property)" == "$max_users" ]] || {
    echo "fw.max_users was not restored after provisioning" >&2
    return 1
  }
  printf 'created_profile_id=%s\n' "$new_profile_id" >> "$SWITCH_FILE"
}

execute() {
  "$PRISM_DEVICE_REPOSITORY_ROOT/gradlew" \
    -p "$PRISM_DEVICE_REPOSITORY_ROOT" \
    --console=plain \
    :assembly:assembleDebug \
    :assembly:assembleDebugAndroidTest
  local candidate
  candidate="$(prism_find_single_apk \
    "$PRISM_DEVICE_REPOSITORY_ROOT/assembly/build/outputs/apk/debug" \
    "Debug")"
  local local_hash
  local_hash="$(sha256sum "$candidate" | awk '{print $1}')"

  prism_root_shell "rm -f $REMOTE_APK" >/dev/null
  device_adb push "$candidate" "$REMOTE_APK"
  local install_output
  install_output="$(prism_root_shell "pm install -r -t $REMOTE_APK")"
  printf '%s\n' "$install_output" > "$PRISM_DEVICE_SCENARIO_DIR/install.txt"

  local profile_id lineage_switched
  profile_id="$(read_property "$BASELINE_FILE" profile_id)"
  if [[ "$install_output" == *"Success"* ]]; then
    lineage_switched=false
    # In place: either one running, unlocked PrismSpace-owned profile, or no owned profile
    # at all (the state the user-layer smoke leaves; the lifecycle stage then creates one).
    # A present but unhealthy owned profile is refused.
    if [[ ! "$profile_id" =~ ^[0-9]+$ ]]; then
      local owners_after="$PRISM_DEVICE_SCENARIO_DIR/owners-after-install.txt"
      prism_capture_owners "$owners_after"
      if [[ -n "$(prism_owned_profile_ids "$owners_after" "$PRISM_PACKAGE")" ]]; then
        echo "In-place update requires one running, unlocked PrismSpace-owned profile or none" >&2
        return 1
      fi
    fi
  elif [[ "$install_output" == *"INSTALL_FAILED_UPDATE_INCOMPATIBLE"* ]]; then
    lineage_switched=true
    switch_lineage "$install_output"
    profile_id="$(read_property "$SWITCH_FILE" created_profile_id)"
  else
    echo "Candidate deployment failed: $install_output" >&2
    return 1
  fi

  local owners installed_path installed_hash
  owners="$PRISM_DEVICE_SCENARIO_DIR/owners-after.txt"
  prism_capture_owners "$owners"
  installed_path="$(prism_package_path 0 "$PRISM_PACKAGE")"
  if [[ -n "$profile_id" ]]; then
    [[ "$(prism_require_single_owned_profile "$owners" "$PRISM_PACKAGE")" == "$profile_id" ]] || {
      echo "Profile ownership changed during candidate deployment" >&2
      return 1
    }
    [[ "$(prism_package_path "$profile_id" "$PRISM_PACKAGE")" == "$installed_path" ]] || return 1
  fi
  installed_hash="$(prism_root_sha256 "$installed_path")"
  {
    printf 'candidate_apk=%s\n' "$candidate"
    printf 'candidate_sha256=%s\n' "$local_hash"
    printf 'installed_path_after=%s\n' "$installed_path"
    printf 'installed_sha256=%s\n' "$installed_hash"
    printf 'lineage_switched=%s\n' "$lineage_switched"
    printf 'profile_id=%s\n' "$profile_id"
  } > "$PRISM_DEVICE_SCENARIO_DIR/candidate.properties"
  [[ "$local_hash" =~ ^[0-9a-f]{64}$ && "$installed_hash" == "$local_hash" ]] || {
    echo "Candidate hash mismatch local=$local_hash installed=$installed_hash" >&2
    return 1
  }

  local probe_fixture
  probe_fixture="$(prism_ensure_probe_in_parent "$PRISM_DEVICE_SCENARIO_DIR")" || return
  printf 'probe_fixture=%s\n' "$probe_fixture" >> "$PRISM_DEVICE_SCENARIO_DIR/candidate.properties"
}

cleanup() {
  local failed=0
  prism_root_shell "rm -f $REMOTE_APK" >/dev/null || failed=1
  prism_root_shell "test ! -e $REMOTE_APK" >/dev/null || failed=1
  if [[ -f "$SWITCH_FILE" ]]; then
    prism_root_shell "pm uninstall --user 0 $PRISM_TEST_PACKAGE" >/dev/null 2>&1 || true
    prism_root_shell "rm -f $REMOTE_TEST_APK" >/dev/null || failed=1
    prism_package_present 0 "$PRISM_TEST_PACKAGE" && failed=1
    if grep -q '^verifier=' "$SWITCH_FILE"; then
      local verifier max_users
      verifier="$(read_property "$SWITCH_FILE" verifier)"
      max_users="$(read_property "$SWITCH_FILE" fw_max_users)"
      if [[ "$(prism_read_verifier_setting)" != "$verifier" ||
            "$(prism_read_max_users_property)" != "$max_users" ]]; then
        prism_restore_provisioning_side_effects "$verifier" "$max_users" || failed=1
        failed=1
      fi
    fi
  fi
  return "$failed"
}

case "${1:-}" in
  precondition) precondition ;;
  execute) execute ;;
  cleanup) cleanup ;;
  *) exit 2 ;;
esac
