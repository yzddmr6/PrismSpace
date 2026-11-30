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

# Runs a root shell command whose failure must be diagnosable: its output is written to
# output_path and its exit code to "$output_path.exit-code" whatever the outcome, then the
# output is printed and the command's exit code returned. `pm` exits non-zero on Failure
# [...], so a bare `x="$(prism_root_shell "pm ...")"` under set -e ends the scenario before
# anything records what pm said; callers judge the result only after the evidence exists.
prism_root_shell_recorded() {
  local output_path="$1"
  local command="$2"
  local output code=0
  output="$(prism_root_shell "$command")" || code=$?
  printf '%s\n' "$output" > "$output_path" || return
  printf '%s\n' "$code" > "$output_path.exit-code" || return
  printf '%s\n' "$output"
  return "$code"
}

# Prints the base APK path, or nothing when the package is absent for that user. `pm path`
# exits 1 for an absent package (HyperOS OS3.0.307), which is a fact, not a failure: only a
# failure of adb itself (other exit codes, for example the timeout's 124) is returned, so
# `x="$(prism_package_path ...)"` under set -e does not end a scenario silently.
prism_package_path() {
  local user_id="$1"
  local package_name="$2"
  local output code=0
  output="$(device_adb shell "pm path --user $user_id $package_name")" || code=$?
  if ((code != 0 && code != 1)); then
    echo "pm path --user $user_id $package_name failed (exit $code): $output" >&2
    return "$code"
  fi
  printf '%s\n' "$output" | prism_trim_cr | sed -n 's/^package://p' | sed -n '1p'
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

# THE answer to "which Android users are PrismSpace-owned managed profiles of user 0"; every
# helper that removes, counts or requires owned profiles goes through it. A user counts only
# when (1) the device-policy dump names package_name as its profile owner, (2) the user exists
# (DevicePolicyManager can keep listing the owner of a user that was already removed), and
# (3) it is a managed profile of parent 0. Anything else (a vendor clone profile, another
# app's work profile, a secondary user) is not ours: it is never counted and never removed.
#   prism_owned_profile_ids <owners-file> <package> [<verbose-users-file>]
# Without a verbose-users file the current `cmd user list -v` is read.
prism_owned_profile_ids() {
  local owners_file="$1"
  local package_name="$2"
  local users_verbose="${3:-}"
  local users_text user_id live_users
  if [[ -n "$users_verbose" ]]; then
    users_text="$(<"$users_verbose")" || return
  else
    users_text="$(device_adb shell cmd user list -v | prism_trim_cr)" || return
  fi
  live_users=" $(prism_user_ids | tr '\n' ' ') "
  while IFS= read -r user_id; do
    [[ "$live_users" == *" $user_id "* ]] || continue
    prism_user_is_managed_profile_of_parent <(printf '%s\n' "$users_text") "$user_id" 0 || continue
    if [[ "$(prism_profile_owner_package "$owners_file" "$user_id")" == "$package_name" ]]; then
      printf '%s\n' "$user_id"
    fi
  done < <(sed -n 's/^  Profile Owner (User \([0-9][0-9]*\)):.*/\1/p' "$owners_file")
}

# Managed profiles of user 0, whoever owns them (nobody yet, PrismSpace or another app). For
# diagnostics and the explicit slot precondition below; never a removal list by itself.
prism_managed_profile_ids_of_parent() {
  local users_verbose="$1"
  awk '/type=profile[.]MANAGED/ && /[(]parentId=0[)]/ { sub(/^.*: id=/, ""); sub(/,.*$/, ""); print }' "$users_verbose"
}

# Explicit precondition of a stage that creates a dual space: Android allows one managed
# profile per parent, so no managed profile of user 0 may belong to anyone but package_name.
# Other kinds of users (vendor clone profiles, secondary users) do not occupy that slot.
prism_require_no_foreign_managed_profile() {
  local package_name="$1"
  local evidence_dir="$2"
  local owners="$evidence_dir/owners-slot.txt"
  local users_verbose="$evidence_dir/users-slot.txt"
  prism_capture_owners "$owners" || return
  prism_capture_verbose_users "$users_verbose" || return
  local owned user_id
  local -a foreign=()
  owned=" $(prism_owned_profile_ids "$owners" "$package_name" "$users_verbose" | tr '\n' ' ') "
  while IFS= read -r user_id; do
    [[ "$owned" == *" $user_id "* ]] || foreign+=("$user_id")
  done < <(prism_managed_profile_ids_of_parent "$users_verbose")
  if ((${#foreign[@]} != 0)); then
    echo "The managed-profile slot of user 0 is occupied by a profile not owned by $package_name: ${foreign[*]}" >&2
    return 1
  fi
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
  install_output="$(prism_root_shell "pm install -r -t --user 0 $remote_apk")" || true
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

# Fails at once, with the driver's own failure line, when the driver reported an explicit
# failure; called before waiting on the facts the driver should have produced, so a failure
# such as "Root channel resolution returned Unavailable(reason=RootDenied)" is not hidden
# behind a bounded wait that then reports only the missing fact.
prism_fail_on_driver_failure() {
  local output_path="$1"
  prism_driver_has_explicit_failure "$output_path" || return 0
  echo "Driver reported a failure ($output_path): $(grep -m1 -E 'Error|Exception|Unavailable' "$output_path" || echo 'see the driver output')" >&2
  return 1
}

# Removes every managed profile of user 0 owned by the given package (prism_owned_profile_ids)
# and nothing else: users that are not ours are skipped silently and never removed. Removed
# ids are recorded in "$evidence_dir/removed-profile-ids.txt".
prism_remove_owned_profiles() {
  local package_name="$1"
  local evidence_dir="$2"
  local owners="$evidence_dir/owners-before-removal.txt"
  local users_verbose="$evidence_dir/users-before-removal.txt"
  prism_capture_owners "$owners" || return
  prism_capture_verbose_users "$users_verbose" || return

  local -a removable=()
  local user_id
  while IFS= read -r user_id; do removable+=("$user_id"); done \
    < <(prism_owned_profile_ids "$owners" "$package_name" "$users_verbose")

  : > "$evidence_dir/removed-profile-ids.txt" || return
  for user_id in "${removable[@]}"; do
    printf '%s\n' "$user_id" >> "$evidence_dir/removed-profile-ids.txt"
    prism_root_shell_recorded "$evidence_dir/remove-user-$user_id.txt" "pm remove-user $user_id" >/dev/null || {
      echo "pm remove-user $user_id failed: $(tr '\n' ' ' < "$evidence_dir/remove-user-$user_id.txt")" >&2
      return 1
    }
    prism_wait_for_user_absent "$user_id" 120 || return
  done
}

# User ids whose device-policy profile-owner record names package_name, whether or not the
# user still exists (unlike prism_owned_profile_ids, which counts live profiles only).
prism_profile_owner_record_ids() {
  local owners_file="$1"
  local package_name="$2"
  local user_id
  while IFS= read -r user_id; do
    [[ "$(prism_profile_owner_package "$owners_file" "$user_id")" == "$package_name" ]] && printf '%s\n' "$user_id"
  done < <(sed -n 's/^  Profile Owner (User \([0-9][0-9]*\)):.*/\1/p' "$owners_file")
  return 0
}

# After prism_remove_owned_profiles, waits (bounded, polled once a second) for the two facts
# under which the package can be uninstalled, then uninstalls it:
#   users_gone          every id in removed-profile-ids.txt is absent from `pm list users`
#   owner_records_gone  device policy lists no profile-owner record for package_name
# Removing a profile does not end the package's profile-owner role at once: on HyperOS
# OS3.0.307 device policy still listed PrismSpace as owner of just-removed users and
# `pm uninstall` failed with DELETE_FAILED_INTERNAL_ERROR (2026-11-30); a package that is
# still a profile owner is an active admin and cannot be uninstalled. Evidence in
# evidence_dir: owner-release.txt (the facts at the end of the wait), owners-release.txt (the
# last device-policy dump), uninstall.txt(.exit-code) (pm's output, written before judging).
# A wait that expires fails naming the fact that was still false; an uninstall that fails
# with both facts true fails with pm's output (no retry). Bound: the third argument, else
# PRISM_DEVICE_OWNER_RELEASE_TIMEOUT_SECONDS, else 120 seconds.
prism_uninstall_after_profile_removal() {
  local package_name="$1"
  local evidence_dir="$2"
  local timeout_seconds="${3:-${PRISM_DEVICE_OWNER_RELEASE_TIMEOUT_SECONDS:-120}}"
  local owners="$evidence_dir/owners-release.txt"
  local facts="$evidence_dir/owner-release.txt"
  local -a removed=()
  local user_id
  [[ -f "$evidence_dir/removed-profile-ids.txt" ]] &&
    while IFS= read -r user_id; do [[ -n "$user_id" ]] && removed+=("$user_id"); done \
      < "$evidence_dir/removed-profile-ids.txt"

  local started=$SECONDS deadline=$((SECONDS + timeout_seconds)) live still_users still_owners
  while :; do
    still_users=""
    still_owners=""
    live=" $(prism_user_ids | tr '\n' ' ') "
    for user_id in "${removed[@]}"; do
      [[ "$live" == *" $user_id "* ]] && still_users+="$user_id "
    done
    if prism_capture_owners "$owners" >/dev/null 2>&1; then
      still_owners="$(prism_profile_owner_record_ids "$owners" "$package_name" | tr '\n' ' ')"
    else
      still_owners="unreadable "
    fi
    [[ -z "$still_users" && -z "$still_owners" ]] && break
    ((SECONDS < deadline)) || break
    sleep 1
  done
  {
    printf 'removed_profile_ids=%s\n' "${removed[*]}"
    printf 'users_gone=%s\n' "$([[ -z "$still_users" ]] && echo true || echo "false (still listed: ${still_users% })")"
    printf 'owner_records_gone=%s\n' "$([[ -z "$still_owners" ]] && echo true || echo "false (profile owner of users: ${still_owners% })")"
    printf 'waited_seconds=%s\n' "$((SECONDS - started))"
  } > "$facts" || return
  if [[ -n "$still_users" ]]; then
    echo "Removed users still listed after ${timeout_seconds}s: ${still_users% }" >&2
    return 1
  fi
  if [[ -n "$still_owners" ]]; then
    echo "Device policy still lists $package_name as profile owner after ${timeout_seconds}s: users ${still_owners% }" >&2
    return 1
  fi

  local output
  output="$(prism_root_shell_recorded "$evidence_dir/uninstall.txt" "pm uninstall $package_name")" || true
  [[ "$output" == *"Success"* ]] || {
    echo "pm uninstall $package_name failed with no profile-owner record left: $output" >&2
    return 1
  }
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
