#!/usr/bin/env bash
set -euo pipefail

source "${PRISM_DEVICE_TEST_COMMON:?}"
source "$(dirname "$PRISM_DEVICE_TEST_COMMON")/prism-device.sh"
require_device_test_environment

# Published-artifact stage, proof half: after a person updated PrismSpace to the file to be
# published through the system package installer, proves that the base APK installed in the
# main user and in the dual space is exactly that file and that PrismSpace still owns the
# dual space. Read-only apart from removing the operator copy in Download during cleanup.
#
# Inputs (exported by release-gate.sh): PRISM_RELEASE_PUBLISHED_SHA256,
# PRISM_RELEASE_PUBLISHED_DEVICE_PATH.

readonly PRISM_PACKAGE="com.yzddmr6.prismspace"
readonly RESULT_FILE="$PRISM_DEVICE_SCENARIO_DIR/published-artifact.properties"
readonly PROFILE_ID_FILE="$PRISM_DEVICE_SCENARIO_DIR/profile-id.txt"

precondition() {
  [[ "${PRISM_RELEASE_PUBLISHED_SHA256:-}" =~ ^[0-9a-f]{64}$ ]] || {
    echo "Missing published-artifact input: PRISM_RELEASE_PUBLISHED_SHA256" >&2
    return 1
  }
  local current_user
  current_user="$(device_adb shell am get-current-user | prism_trim_cr | tr -d '\n')"
  [[ "$current_user" == "0" ]] || { echo "Published-artifact proof requires parent user 0" >&2; return 1; }
  [[ "$(prism_root_shell id)" == uid=0* ]] || { echo "Published-artifact proof requires root" >&2; return 1; }
  local owners="$PRISM_DEVICE_SCENARIO_DIR/owners.txt"
  prism_capture_owners "$owners"
  local profile_id
  profile_id="$(prism_require_single_owned_profile "$owners" "$PRISM_PACKAGE")"
  [[ "$(prism_user_state "$profile_id")" == "RUNNING_UNLOCKED" ]] || {
    echo "Owned profile $profile_id is not running and unlocked" >&2
    return 1
  }
  printf '%s\n' "$profile_id" > "$PROFILE_ID_FILE"
}

execute() {
  local profile_id parent_path profile_path parent_hash profile_hash facts
  profile_id="$(<"$PROFILE_ID_FILE")"
  parent_path="$(prism_package_path 0 "$PRISM_PACKAGE")"
  profile_path="$(prism_package_path "$profile_id" "$PRISM_PACKAGE")"
  [[ -n "$parent_path" && -n "$profile_path" ]] || {
    echo "PrismSpace is not installed in both users" >&2
    return 1
  }
  parent_hash="$(prism_root_sha256 "$parent_path")"
  profile_hash="$(prism_root_sha256 "$profile_path")"
  facts="$(prism_package_facts "$PRISM_PACKAGE" "$PRISM_DEVICE_SCENARIO_DIR/package-published.txt")"
  local owners_after="$PRISM_DEVICE_SCENARIO_DIR/owners-after.txt"
  prism_capture_owners "$owners_after"
  local owner
  owner="$(prism_profile_owner_package "$owners_after" "$profile_id")"
  {
    printf 'published_sha256=%s\n' "$PRISM_RELEASE_PUBLISHED_SHA256"
    printf 'parent_path=%s\n' "$parent_path"
    printf 'parent_sha256=%s\n' "$parent_hash"
    printf 'profile_id=%s\n' "$profile_id"
    printf 'profile_path=%s\n' "$profile_path"
    printf 'profile_sha256=%s\n' "$profile_hash"
    printf 'profile_owner=%s\n' "$owner"
    printf 'version_code=%s\n' "$(awk '{print $1}' <<<"$facts")"
    printf 'version_name=%s\n' "$(awk '{print $2}' <<<"$facts")"
    printf 'installer_package=%s\n' "$(awk '{print $3}' <<<"$facts")"
  } > "$RESULT_FILE"

  [[ "$parent_hash" == "$PRISM_RELEASE_PUBLISHED_SHA256" ]] || {
    echo "Main-user base APK is not the published file: $parent_hash" >&2
    return 1
  }
  [[ "$profile_hash" == "$PRISM_RELEASE_PUBLISHED_SHA256" ]] || {
    echo "Dual-space base APK is not the published file: $profile_hash" >&2
    return 1
  }
  [[ "$owner" == "$PRISM_PACKAGE" ]] || {
    echo "Dual space $profile_id is not owned by PrismSpace: $owner" >&2
    return 1
  }
}

cleanup() {
  local failed=0
  if [[ "${PRISM_RELEASE_PUBLISHED_DEVICE_PATH:-}" =~ ^/sdcard/Download/[A-Za-z0-9._-]+\.apk$ ]]; then
    device_adb shell "rm -f $PRISM_RELEASE_PUBLISHED_DEVICE_PATH" >/dev/null || failed=1
  fi
  return "$failed"
}

case "${1:-}" in
  precondition) precondition ;;
  execute) execute ;;
  cleanup) cleanup ;;
  *) exit 2 ;;
esac
