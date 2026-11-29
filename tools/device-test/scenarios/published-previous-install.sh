#!/usr/bin/env bash
set -euo pipefail

source "${PRISM_DEVICE_TEST_COMMON:?}"
source "$(dirname "$PRISM_DEVICE_TEST_COMMON")/prism-device.sh"
require_device_test_environment

# Published-artifact stage, tooling half: puts the device on the release lineage with the
# PREVIOUS published APK installed and no dual space, and copies the file to be published
# into the device Download directory for the operator. It never installs the file to be
# published; a person updates to it through the system package installer afterwards.
#
# Inputs (exported by release-gate.sh): PRISM_RELEASE_PREVIOUS_APK, PRISM_RELEASE_PREVIOUS_SHA256,
# PRISM_RELEASE_PUBLISHED_APK, PRISM_RELEASE_PUBLISHED_SHA256, PRISM_RELEASE_PUBLISHED_DEVICE_PATH.

readonly PRISM_PACKAGE="com.yzddmr6.prismspace"
readonly REMOTE_PREVIOUS_APK="/data/local/tmp/prismspace-release-gate-previous.apk"
readonly RESULT_FILE="$PRISM_DEVICE_SCENARIO_DIR/previous-install.properties"

require_release_inputs() {
  local name
  for name in PRISM_RELEASE_PREVIOUS_APK PRISM_RELEASE_PREVIOUS_SHA256 \
      PRISM_RELEASE_PUBLISHED_APK PRISM_RELEASE_PUBLISHED_SHA256 PRISM_RELEASE_PUBLISHED_DEVICE_PATH; do
    [[ -n "${!name:-}" ]] || { echo "Missing published-artifact input: $name" >&2; return 1; }
  done
  [[ "$PRISM_RELEASE_PUBLISHED_DEVICE_PATH" =~ ^/sdcard/Download/[A-Za-z0-9._-]+\.apk$ ]] || {
    echo "Unsafe device path for the published APK: $PRISM_RELEASE_PUBLISHED_DEVICE_PATH" >&2
    return 1
  }
  [[ "$(sha256sum "$PRISM_RELEASE_PREVIOUS_APK" | awk '{print $1}')" == "$PRISM_RELEASE_PREVIOUS_SHA256" ]] || {
    echo "Previous published APK changed since the gate hashed it" >&2
    return 1
  }
  [[ "$(sha256sum "$PRISM_RELEASE_PUBLISHED_APK" | awk '{print $1}')" == "$PRISM_RELEASE_PUBLISHED_SHA256" ]] || {
    echo "APK to be published changed since the gate hashed it" >&2
    return 1
  }
}

precondition() {
  require_destructive_authorization
  require_release_inputs
  local current_user
  current_user="$(device_adb shell am get-current-user | prism_trim_cr | tr -d '\n')"
  [[ "$current_user" == "0" ]] || { echo "Published-artifact stage requires parent user 0" >&2; return 1; }
  [[ "$(prism_root_shell id)" == uid=0* ]] || { echo "Published-artifact stage requires root" >&2; return 1; }
  local installed_path
  installed_path="$(prism_package_path 0 "$PRISM_PACKAGE")"
  printf 'installed_path_before=%s\n' "$installed_path" > "$RESULT_FILE"
  if [[ -n "$installed_path" ]]; then
    printf 'installed_sha256_before=%s\n' "$(prism_root_sha256 "$installed_path")" >> "$RESULT_FILE"
  fi
}

execute() {
  prism_remove_owned_profiles "$PRISM_PACKAGE" "$PRISM_DEVICE_SCENARIO_DIR"
  printf 'removed_profile_ids=%s\n' "$(tr '\n' ' ' < "$PRISM_DEVICE_SCENARIO_DIR/removed-profile-ids.txt" | sed 's/ $//')" \
    >> "$RESULT_FILE"
  prism_root_shell "pm uninstall $PRISM_TEST_PACKAGE" >/dev/null 2>&1 || true
  if prism_package_present 0 "$PRISM_PACKAGE"; then
    local uninstall_output
    uninstall_output="$(prism_root_shell "pm uninstall $PRISM_PACKAGE")"
    printf '%s\n' "$uninstall_output" > "$PRISM_DEVICE_SCENARIO_DIR/uninstall.txt"
    [[ "$uninstall_output" == *"Success"* ]] || {
      echo "Uninstalling the debug lineage failed: $uninstall_output" >&2
      return 1
    }
    printf 'uninstalled=true\n' >> "$RESULT_FILE"
  fi

  prism_root_shell "rm -f $REMOTE_PREVIOUS_APK" >/dev/null
  device_adb push "$PRISM_RELEASE_PREVIOUS_APK" "$REMOTE_PREVIOUS_APK"
  local install_output
  install_output="$(prism_root_shell "pm install $REMOTE_PREVIOUS_APK")"
  printf '%s\n' "$install_output" > "$PRISM_DEVICE_SCENARIO_DIR/install-previous.txt"
  [[ "$install_output" == *"Success"* ]] || {
    echo "Installing the previous published APK failed: $install_output" >&2
    return 1
  }
  local installed_path installed_hash facts
  installed_path="$(prism_package_path 0 "$PRISM_PACKAGE")"
  installed_hash="$(prism_root_sha256 "$installed_path")"
  facts="$(prism_package_facts "$PRISM_PACKAGE" "$PRISM_DEVICE_SCENARIO_DIR/package-previous.txt")"
  {
    printf 'previous_sha256=%s\n' "$PRISM_RELEASE_PREVIOUS_SHA256"
    printf 'previous_installed_sha256=%s\n' "$installed_hash"
    printf 'previous_version_code=%s\n' "$(awk '{print $1}' <<<"$facts")"
    printf 'previous_version_name=%s\n' "$(awk '{print $2}' <<<"$facts")"
  } >> "$RESULT_FILE"
  [[ "$installed_hash" == "$PRISM_RELEASE_PREVIOUS_SHA256" ]] || {
    echo "Installed previous APK hash mismatch installed=$installed_hash" >&2
    return 1
  }

  device_adb shell "rm -f $PRISM_RELEASE_PUBLISHED_DEVICE_PATH" >/dev/null
  device_adb push "$PRISM_RELEASE_PUBLISHED_APK" "$PRISM_RELEASE_PUBLISHED_DEVICE_PATH"
  local copied_hash
  copied_hash="$(device_adb shell "sha256sum $PRISM_RELEASE_PUBLISHED_DEVICE_PATH" | prism_trim_cr | awk '{print $1}')"
  {
    printf 'published_device_path=%s\n' "$PRISM_RELEASE_PUBLISHED_DEVICE_PATH"
    printf 'published_device_sha256=%s\n' "$copied_hash"
  } >> "$RESULT_FILE"
  [[ "$copied_hash" == "$PRISM_RELEASE_PUBLISHED_SHA256" ]] || {
    echo "Copied published APK hash mismatch on device: $copied_hash" >&2
    return 1
  }
}

cleanup() {
  local failed=0
  prism_root_shell "rm -f $REMOTE_PREVIOUS_APK" >/dev/null || failed=1
  prism_root_shell "test ! -e $REMOTE_PREVIOUS_APK" >/dev/null || failed=1
  return "$failed"
}

case "${1:-}" in
  precondition) precondition ;;
  execute) execute ;;
  cleanup) cleanup ;;
  *) exit 2 ;;
esac
