#!/usr/bin/env bash

if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then
  echo "prism-device.sh must be sourced by a device-test scenario" >&2
  exit 2
fi

prism_trim_cr() {
  tr -d '\r'
}

prism_root_shell() {
  local command="$1"
  device_adb shell "su -c '$command'" | prism_trim_cr
}

prism_package_path() {
  local user_id="$1"
  local package_name="$2"
  device_adb shell "pm path --user $user_id $package_name" \
    | prism_trim_cr \
    | sed -n 's/^package://p' \
    | sed -n '1p'
}

prism_package_present() {
  [[ -n "$(prism_package_path "$1" "$2")" ]]
}

prism_capture_owners() {
  local output_path="$1"
  device_adb shell "dumpsys device_policy | sed -n '1,/^  Admin Services:/p'" \
    | prism_trim_cr > "$output_path"
  require_nonempty_file "$output_path" "device-policy owners"
}

prism_profile_owner_package() {
  local owners_file="$1"
  local user_id="$2"
  awk -v header="Profile Owner (User $user_id)" '
    index($0, header) { in_owner = 1; next }
    in_owner && /package=/ {
      sub(/^.*package=/, "")
      sub(/[[:space:]]+$/, "")
      print
      exit
    }
  ' "$owners_file"
}

# Only live Android users count: DevicePolicyManager can keep listing the owner of a user
# that was already removed.
prism_owned_profile_ids() {
  local owners_file="$1"
  local package_name="$2"
  local user_id live_users
  live_users=" $(prism_user_ids | tr '\n' ' ') "
  while IFS= read -r user_id; do
    [[ "$live_users" == *" $user_id "* ]] || continue
    if [[ "$(prism_profile_owner_package "$owners_file" "$user_id")" == "$package_name" ]]; then
      printf '%s\n' "$user_id"
    fi
  done < <(sed -n 's/^  Profile Owner (User \([0-9][0-9]*\)):.*/\1/p' "$owners_file")
}

prism_require_single_owned_profile() {
  local owners_file="$1"
  local package_name="$2"
  local -a ids=()
  while IFS= read -r user_id; do
    ids+=("$user_id")
  done < <(prism_owned_profile_ids "$owners_file" "$package_name")
  if ((${#ids[@]} != 1)); then
    echo "Expected exactly one $package_name profile owner, found ${#ids[@]}" >&2
    return 1
  fi
  printf '%s\n' "${ids[0]}"
}

prism_user_ids() {
  device_adb shell pm list users \
    | prism_trim_cr \
    | sed -n 's/.*UserInfo{\([0-9][0-9]*\):.*/\1/p' \
    | sort -n -u
}

prism_user_exists() {
  local expected="$1"
  prism_user_ids | grep -Fx "$expected" >/dev/null
}

prism_capture_verbose_users() {
  local output_path="$1"
  device_adb shell cmd user list -v | prism_trim_cr > "$output_path"
  require_nonempty_file "$output_path" "verbose Android-user inventory"
}

prism_user_is_managed_profile_of_parent() {
  local users_file="$1"
  local user_id="$2"
  local parent_id="$3"
  awk -v id="$user_id" -v parent="$parent_id" '
    $0 ~ "^[0-9]+: id=" id "," &&
    $0 ~ "type=profile[.]MANAGED" &&
    $0 ~ "[(]parentId=" parent "[)]" { found = 1 }
    END { exit found ? 0 : 1 }
  ' "$users_file"
}

prism_user_state() {
  device_adb shell "am get-started-user-state $1" | prism_trim_cr | tr -d '\n'
}

prism_find_single_apk() {
  local directory="$1"
  local description="$2"
  local -a apks=()
  while IFS= read -r path; do
    apks+=("$path")
  done < <(find "$directory" -maxdepth 1 -type f -name '*.apk' -print | sort)
  if ((${#apks[@]} != 1)); then
    echo "Expected one $description APK under $directory, found ${#apks[@]}" >&2
    return 1
  fi
  printf '%s\n' "${apks[0]}"
}

prism_wait_for_user_absent() {
  local user_id="$1"
  local attempts="${2:-120}"
  local attempt
  for ((attempt = 0; attempt < attempts; attempt++)); do
    if ! prism_user_exists "$user_id"; then
      return 0
    fi
    sleep 0.5
  done
  echo "Android user $user_id was not removed within the bounded wait" >&2
  return 1
}

prism_wait_for_healthy_owner() {
  local package_name="$1"
  local owners_path="$2"
  local attempts="${3:-240}"
  local attempt profile_id
  for ((attempt = 0; attempt < attempts; attempt++)); do
    if prism_capture_owners "$owners_path" >/dev/null 2>&1; then
      profile_id="$(prism_require_single_owned_profile "$owners_path" "$package_name" 2>/dev/null || true)"
      if [[ "$profile_id" =~ ^[0-9]+$ ]] &&
         [[ "$(prism_user_state "$profile_id" 2>/dev/null || true)" == "RUNNING_UNLOCKED" ]] &&
         prism_package_present "$profile_id" "$package_name"; then
        printf '%s\n' "$profile_id"
        return 0
      fi
    fi
    sleep 0.5
  done
  echo "No structurally healthy $package_name profile appeared within the bounded wait" >&2
  return 1
}

prism_root_sha256() {
  prism_root_shell "sha256sum $1" | awk '{print $1}'
}

prism_read_verifier_setting() {
  device_adb shell settings get global verifier_verify_adb_installs \
    | prism_trim_cr \
    | tr -d '\n'
}

prism_read_max_users_property() {
  device_adb shell getprop fw.max_users | prism_trim_cr | tr -d '\n'
}

# Restores the two global values product provisioning may change to their captured
# representations, including the unset representations ("null" and empty).
prism_restore_provisioning_side_effects() {
  local verifier="$1"
  local max_users="$2"
  if [[ "$verifier" == "null" || -z "$verifier" ]]; then
    prism_root_shell "settings delete global verifier_verify_adb_installs" >/dev/null
  else
    [[ "$verifier" =~ ^-?[0-9]+$ ]] || { echo "Unsafe verifier baseline: $verifier" >&2; return 1; }
    prism_root_shell "settings put global verifier_verify_adb_installs $verifier" >/dev/null
  fi
  [[ -z "$max_users" || "$max_users" =~ ^[0-9]+$ ]] || {
    echo "Unsafe fw.max_users baseline: $max_users" >&2
    return 1
  }
  prism_root_shell "setprop fw.max_users \"$max_users\"" >/dev/null
}

readonly PRISM_TEST_PACKAGE="com.yzddmr6.prismspace.test"

prism_test_apk_path() {
  prism_find_single_apk \
    "$PRISM_DEVICE_REPOSITORY_ROOT/assembly/build/outputs/apk/androidTest/debug" \
    "Debug AndroidTest"
}

# Installs the debug instrumentation driver in parent 0 and, for a profile id, there too.
prism_install_test_driver() {
  local user_id="$1"
  local remote_apk="$2"
  local test_apk
  test_apk="$(prism_test_apk_path)" || return
  prism_root_shell "rm -f $remote_apk" >/dev/null
  device_adb push "$test_apk" "$remote_apk" >/dev/null || return
  local install_output
  install_output="$(prism_root_shell "pm install -r -t --user 0 $remote_apk")"
  [[ "$install_output" == *"Success"* ]] || {
    echo "Lifecycle test package install failed: $install_output" >&2
    return 1
  }
  if [[ "$user_id" != "0" ]]; then
    prism_root_shell "cmd package install-existing --user $user_id $PRISM_TEST_PACKAGE" >/dev/null
    prism_package_present "$user_id" "$PRISM_TEST_PACKAGE" || {
      echo "Lifecycle test package is absent from user $user_id" >&2
      return 1
    }
  fi
}

prism_run_driver() {
  local user_id="$1"
  local method="$2"
  local output_path="$3"
  local code
  set +e
  device_adb shell \
    "am instrument --user $user_id -w -r -e class $method $PRISM_TEST_PACKAGE/androidx.test.runner.AndroidJUnitRunner" \
    | prism_trim_cr > "$output_path"
  code=${PIPESTATUS[0]}
  set -e
  printf '%s\n' "$code" > "$output_path.exit-code"
}

prism_driver_has_explicit_failure() {
  grep -E 'FAILURES!!!|INSTRUMENTATION_STATUS_CODE: -2' "$1" >/dev/null 2>&1
}

# Removes every Android user other than parent 0, but only when each one is a managed
# profile of parent 0 owned by the given package; otherwise it removes nothing. Removed
# ids are recorded in "$evidence_dir/removed-profile-ids.txt".
prism_remove_owned_profiles() {
  local package_name="$1"
  local evidence_dir="$2"
  local owners="$evidence_dir/owners-before-removal.txt"
  local users_verbose="$evidence_dir/users-before-removal.txt"
  prism_capture_owners "$owners" || return
  prism_capture_verbose_users "$users_verbose" || return

  local -a owned=() removable=()
  local user_id
  while IFS= read -r user_id; do owned+=("$user_id"); done < <(prism_owned_profile_ids "$owners" "$package_name")
  while IFS= read -r user_id; do
    [[ "$user_id" == "0" ]] && continue
    if ! prism_user_is_managed_profile_of_parent "$users_verbose" "$user_id" 0 ||
       [[ " ${owned[*]} " != *" $user_id "* ]]; then
      echo "Refusing to remove Android user $user_id: not a $package_name-owned managed profile of user 0" >&2
      return 1
    fi
    removable+=("$user_id")
  done < <(prism_user_ids)

  : > "$evidence_dir/removed-profile-ids.txt" || return
  for user_id in "${removable[@]}"; do
    printf '%s\n' "$user_id" >> "$evidence_dir/removed-profile-ids.txt"
    prism_root_shell "pm remove-user $user_id" >/dev/null || return
    prism_wait_for_user_absent "$user_id" 120 || return
  done
}

# Saves the package dump to output_path and prints
# "<versionCode> <versionName> <installerPackageName>", each "-" when absent.
prism_package_facts() {
  local package_name="$1"
  local output_path="$2"
  device_adb shell "dumpsys package $package_name" | prism_trim_cr > "$output_path"
  require_nonempty_file "$output_path" "$package_name package dump" || return
  awk '
    function value(text, key) { sub("^.*" key "=", "", text); sub(/[[:space:]].*$/, "", text); return text }
    /versionCode=/ && code == "" { code = value($0, "versionCode") }
    /versionName=/ && name == "" { name = value($0, "versionName") }
    /installerPackageName=/ && installer == "" { installer = value($0, "installerPackageName") }
    END {
      printf "%s %s %s\n", (code == "" ? "-" : code), (name == "" ? "-" : name), (installer == "" ? "-" : installer)
    }
  ' "$output_path"
}

# The PrismProbe test app in the main space is a gate fixture: deploy-debug-candidate puts it
# there and leaves it; the user-layer smoke reuses it. Idempotent. Prints "present" when it was
# already installed in user 0 and "installed" when this call built and installed it. Gradle
# output goes to evidence_dir/gradle-probe.txt.
readonly PRISM_PROBE_PACKAGE="com.yzddmr6.prismprobe"

prism_ensure_probe_in_parent() {
  local evidence_dir="$1"
  if prism_package_present 0 "$PRISM_PROBE_PACKAGE"; then
    echo present
    return 0
  fi
  "$PRISM_DEVICE_REPOSITORY_ROOT/gradlew" -p "$PRISM_DEVICE_REPOSITORY_ROOT" --console=plain -q \
    :probe:assembleDebug > "$evidence_dir/gradle-probe.txt" 2>&1 || {
    echo "Building Probe debug failed; see $evidence_dir/gradle-probe.txt" >&2
    return 1
  }
  local probe remote_apk="/data/local/tmp/prismspace-probe-fixture.apk"
  probe="$(prism_find_single_apk "$PRISM_DEVICE_REPOSITORY_ROOT/probe/build/outputs/apk/debug" "Probe debug")" || return
  prism_root_shell "rm -f $remote_apk" >/dev/null
  device_adb push "$probe" "$remote_apk" >/dev/null || return
  local output
  output="$(prism_root_shell "pm install -r -t --user 0 $remote_apk")"
  prism_root_shell "rm -f $remote_apk" >/dev/null
  if [[ "$output" != *Success* ]] || ! prism_package_present 0 "$PRISM_PROBE_PACKAGE"; then
    echo "Installing Probe in the main space failed: $output" >&2
    return 1
  fi
  echo installed
}
