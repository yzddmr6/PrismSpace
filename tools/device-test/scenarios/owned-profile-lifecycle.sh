#!/usr/bin/env bash
set -euo pipefail

source "${PRISM_DEVICE_TEST_COMMON:?}"
source "$(dirname "$PRISM_DEVICE_TEST_COMMON")/prism-device.sh"
require_device_test_environment

readonly PRISM_PACKAGE="com.yzddmr6.prismspace"
readonly TEST_PACKAGE="$PRISM_TEST_PACKAGE"
readonly REMOTE_TEST_APK="/data/local/tmp/prismspace-release-gate-lifecycle-test.apk"
readonly BASELINE_FILE="$PRISM_DEVICE_SCENARIO_DIR/baseline.properties"
readonly DELETE_METHOD="com.yzddmr6.prismspace.device.ProfileLifecycleDriverTest#deleteCurrentProfileThroughProductionPath"
readonly CREATE_METHOD="com.yzddmr6.prismspace.device.ProfileLifecycleDriverTest#createProfileThroughProductionPath"

# The last value wins: a run that starts without a dual space appends the id it created.
read_baseline() {
  sed -n "s/^$1=//p" "$BASELINE_FILE" | tail -n 1
}

current_structural_profile() {
  local owners_path="$1"
  prism_capture_owners "$owners_path" >/dev/null 2>&1 || return 1
  local profile_id
  profile_id="$(prism_require_single_owned_profile "$owners_path" "$PRISM_PACKAGE" 2>/dev/null || true)"
  [[ "$profile_id" =~ ^[0-9]+$ ]] || return 1
  [[ "$(prism_user_state "$profile_id" 2>/dev/null || true)" == "RUNNING_UNLOCKED" ]] || return 1
  prism_package_present "$profile_id" "$PRISM_PACKAGE" || return 1
  printf '%s\n' "$profile_id"
}

precondition() {
  require_destructive_authorization
  local current_user
  current_user="$(device_adb shell am get-current-user | prism_trim_cr | tr -d '\n')"
  [[ "$current_user" == "0" ]] || { echo "Lifecycle requires parent user 0" >&2; return 1; }
  [[ "$(prism_root_shell id)" == uid=0* ]] || { echo "Lifecycle requires root" >&2; return 1; }

  # Starts from one healthy PrismSpace-owned dual space, or from none (the user-layer smoke
  # stage before this one ends by deleting the space); in that case execute creates one
  # through the production root path first.
  # The stage deletes and creates the dual space, so the managed-profile slot of user 0 must
  # not be held by anyone else; other users (a vendor clone profile) are left alone.
  prism_require_no_foreign_managed_profile "$PRISM_PACKAGE" "$PRISM_DEVICE_SCENARIO_DIR"
  local owners="$PRISM_DEVICE_SCENARIO_DIR/owners-before.txt"
  prism_capture_owners "$owners"
  local -a owned=()
  local user_id profile_id=""
  while IFS= read -r user_id; do owned+=("$user_id"); done < <(prism_owned_profile_ids "$owners" "$PRISM_PACKAGE")
  if ((${#owned[@]} == 1)); then
    profile_id="${owned[0]}"
    [[ "$(prism_user_state "$profile_id")" == "RUNNING_UNLOCKED" ]] || return 1
    prism_package_present "$profile_id" "$PRISM_PACKAGE" || return 1
  elif ((${#owned[@]} != 0)); then
    echo "Lifecycle authority requires at most one PrismSpace-owned profile; found ${owned[*]}" >&2
    return 1
  fi

  local candidate installed_path local_hash installed_hash
  candidate="$(prism_find_single_apk \
    "$PRISM_DEVICE_REPOSITORY_ROOT/assembly/build/outputs/apk/debug" \
    "Debug")"
  installed_path="$(prism_package_path 0 "$PRISM_PACKAGE")"
  local_hash="$(sha256sum "$candidate" | awk '{print $1}')"
  installed_hash="$(prism_root_sha256 "$installed_path")"
  [[ "$local_hash" == "$installed_hash" ]] || {
    echo "Lifecycle candidate mismatch local=$local_hash installed=$installed_hash" >&2
    return 1
  }

  {
    printf 'old_profile_id=%s\n' "$profile_id"
    printf 'verifier=%s\n' "$(prism_read_verifier_setting)"
    printf 'fw_max_users=%s\n' "$(prism_read_max_users_property)"
    printf 'candidate_sha256=%s\n' "$local_hash"
  } > "$BASELINE_FILE"
}

execute() {
  local old_profile_id
  old_profile_id="$(read_baseline old_profile_id)"
  if [[ -z "$old_profile_id" ]]; then
    printf 'production_create_started=true\n' > "$PRISM_DEVICE_SCENARIO_DIR/creation-attempted.properties"
    prism_install_test_driver 0 "$REMOTE_TEST_APK"
    prism_run_driver 0 "$CREATE_METHOD" "$PRISM_DEVICE_SCENARIO_DIR/create-initial-driver.txt"
    prism_fail_on_driver_failure "$PRISM_DEVICE_SCENARIO_DIR/create-initial-driver.txt"
    old_profile_id="$(prism_wait_for_healthy_owner \
      "$PRISM_PACKAGE" "$PRISM_DEVICE_SCENARIO_DIR/owners-after-initial-create.txt" 300)"
    if prism_driver_has_explicit_failure "$PRISM_DEVICE_SCENARIO_DIR/create-initial-driver.txt"; then
      echo "Initial profile creation driver reported an explicit failure" >&2
      return 1
    fi
    printf 'old_profile_id=%s\nstarted_without_profile=true\n' "$old_profile_id" >> "$BASELINE_FILE"
  fi
  prism_install_test_driver "$old_profile_id" "$REMOTE_TEST_APK"

  local delete_output="$PRISM_DEVICE_SCENARIO_DIR/delete-driver.txt"
  prism_run_driver "$old_profile_id" "$DELETE_METHOD" "$delete_output"
  prism_wait_for_user_absent "$old_profile_id" 240
  if prism_driver_has_explicit_failure "$delete_output"; then
    echo "Profile deletion driver reported an explicit failure" >&2
    return 1
  fi

  local owners_after_delete="$PRISM_DEVICE_SCENARIO_DIR/owners-after-delete.txt"
  prism_capture_owners "$owners_after_delete"
  local stale_or_live_owner
  while IFS= read -r stale_or_live_owner; do
    if prism_user_exists "$stale_or_live_owner"; then
      echo "Live PrismSpace profile owner remains after deleting user $old_profile_id: $stale_or_live_owner" >&2
      return 1
    fi
  done < <(prism_owned_profile_ids "$owners_after_delete" "$PRISM_PACKAGE")

  local create_output="$PRISM_DEVICE_SCENARIO_DIR/create-driver.txt"
  printf 'production_create_started=true\n' > "$PRISM_DEVICE_SCENARIO_DIR/creation-attempted.properties"
  prism_run_driver 0 "$CREATE_METHOD" "$create_output"
  prism_fail_on_driver_failure "$create_output"
  local new_profile_id
  new_profile_id="$(prism_wait_for_healthy_owner \
    "$PRISM_PACKAGE" "$PRISM_DEVICE_SCENARIO_DIR/owners-after-create.txt" 300)"
  [[ "$new_profile_id" != "$old_profile_id" ]] || {
    echo "Profile recreation reused the removed user id unexpectedly" >&2
    return 1
  }
  printf '%s\n' "$new_profile_id" > "$PRISM_DEVICE_SCENARIO_DIR/new-profile-id.txt"
  if prism_driver_has_explicit_failure "$create_output"; then
    echo "Profile creation driver reported an explicit failure" >&2
    return 1
  fi

  local profile_path profile_hash
  profile_path="$(prism_package_path "$new_profile_id" "$PRISM_PACKAGE")"
  profile_hash="$(prism_root_sha256 "$profile_path")"
  [[ "$profile_hash" == "$(read_baseline candidate_sha256)" ]] || {
    echo "Recreated profile PrismSpace hash mismatch" >&2
    return 1
  }

  local verifier_after max_users_after
  verifier_after="$(prism_read_verifier_setting)"
  max_users_after="$(prism_read_max_users_property)"
  {
    printf 'new_profile_id=%s\n' "$new_profile_id"
    printf 'verifier_after=%s\n' "$verifier_after"
    printf 'fw_max_users_after=%s\n' "$max_users_after"
    printf 'profile_sha256=%s\n' "$profile_hash"
  } > "$PRISM_DEVICE_SCENARIO_DIR/lifecycle-result.properties"
  [[ "$verifier_after" == "$(read_baseline verifier)" ]] || {
    echo "verifier_verify_adb_installs was not restored" >&2
    return 1
  }
  [[ "$max_users_after" == "$(read_baseline fw_max_users)" ]] || {
    echo "fw.max_users was not restored" >&2
    return 1
  }
}

recover_profile_if_needed() {
  local old_profile_id="$1"
  local current_profile
  current_profile="$(current_structural_profile "$PRISM_DEVICE_SCENARIO_DIR/owners-cleanup-before.txt" || true)"
  if [[ "$current_profile" =~ ^[0-9]+$ ]]; then
    return 0
  fi

  if prism_user_exists "$old_profile_id"; then
    device_adb shell "am start-user -w $old_profile_id" >/dev/null || true
    current_profile="$(current_structural_profile "$PRISM_DEVICE_SCENARIO_DIR/owners-cleanup-old.txt" || true)"
    [[ "$current_profile" =~ ^[0-9]+$ ]] && return 0
    echo "Original profile $old_profile_id remains but is not structurally healthy" >&2
    return 1
  fi

  [[ -f "$PRISM_DEVICE_SCENARIO_DIR/creation-attempted.properties" ]] || {
    echo "Refusing to remove an unattributed Android user during recovery" >&2
    return 1
  }
  local users_verbose="$PRISM_DEVICE_SCENARIO_DIR/users-before-recovery.txt"
  local owners_recovery="$PRISM_DEVICE_SCENARIO_DIR/owners-before-recovery.txt"
  prism_capture_verbose_users "$users_verbose" || return 1
  prism_capture_owners "$owners_recovery" || return 1
  # Candidates: managed profiles of user 0 owned by PrismSpace, or by nobody yet (this run's
  # interrupted creation; the precondition proved the slot was not anyone else's). A profile
  # owned by another package and every other kind of user are never touched.
  local user_id owner
  while IFS= read -r user_id; do
    owner="$(prism_profile_owner_package "$owners_recovery" "$user_id")"
    [[ -z "$owner" || "$owner" == "$PRISM_PACKAGE" ]] || continue
    printf '%s\n' "$user_id" >> "$PRISM_DEVICE_SCENARIO_DIR/recovery-removal-candidates.txt"
    prism_root_shell "pm remove-user $user_id" >/dev/null || return 1
    prism_wait_for_user_absent "$user_id" 120 || return 1
  done < <(prism_managed_profile_ids_of_parent "$users_verbose")

  prism_install_test_driver 0 "$REMOTE_TEST_APK" || return 1
  prism_run_driver 0 "$CREATE_METHOD" "$PRISM_DEVICE_SCENARIO_DIR/create-recovery-driver.txt"
  prism_fail_on_driver_failure "$PRISM_DEVICE_SCENARIO_DIR/create-recovery-driver.txt" || return 1
  current_profile="$(prism_wait_for_healthy_owner \
    "$PRISM_PACKAGE" "$PRISM_DEVICE_SCENARIO_DIR/owners-cleanup-recreated.txt" 300)" || return 1
  printf '%s\n' "$current_profile" > "$PRISM_DEVICE_SCENARIO_DIR/recovery-profile-id.txt"
}

cleanup() {
  local failed=0
  local old_profile_id=""
  local verifier=""
  local max_users=""
  if [[ -s "$BASELINE_FILE" ]]; then
    old_profile_id="$(read_baseline old_profile_id)"
    verifier="$(read_baseline verifier)"
    max_users="$(read_baseline fw_max_users)"
  fi

  if [[ "$old_profile_id" =~ ^[0-9]+$ ]]; then
    recover_profile_if_needed "$old_profile_id" || failed=1
    prism_restore_provisioning_side_effects "$verifier" "$max_users" || failed=1
  fi

  prism_root_shell "pm uninstall --user 0 $TEST_PACKAGE" >/dev/null 2>&1 || true
  prism_root_shell "rm -f $REMOTE_TEST_APK" >/dev/null || failed=1
  prism_package_present 0 "$TEST_PACKAGE" && failed=1
  prism_root_shell "test ! -e $REMOTE_TEST_APK" >/dev/null || failed=1

  if [[ "$old_profile_id" =~ ^[0-9]+$ ]]; then
    [[ "$(prism_read_verifier_setting)" == "$verifier" ]] || failed=1
    [[ "$(prism_read_max_users_property)" == "$max_users" ]] || failed=1
    local final_profile
    final_profile="$(current_structural_profile "$PRISM_DEVICE_SCENARIO_DIR/owners-final.txt" || true)"
    [[ "$final_profile" =~ ^[0-9]+$ ]] || failed=1
    printf 'final_profile_id=%s\nverifier=%s\nfw_max_users=%s\n' \
      "$final_profile" "$(prism_read_verifier_setting)" "$(prism_read_max_users_property)" \
      > "$PRISM_DEVICE_SCENARIO_DIR/final-state.properties"
  fi
  return "$failed"
}

case "${1:-}" in
  precondition) precondition ;;
  execute) execute ;;
  cleanup) cleanup ;;
  *) exit 2 ;;
esac
