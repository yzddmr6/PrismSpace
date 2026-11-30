#!/usr/bin/env bash
set -euo pipefail

source "${PRISM_DEVICE_TEST_COMMON:?}"
source "$(dirname "$PRISM_DEVICE_TEST_COMMON")/prism-device.sh"
source "$(dirname "$PRISM_DEVICE_TEST_COMMON")/ui.sh"
require_device_test_environment

# User-layer smoke: drives the real PrismSpace UI and the real system surfaces the way a
# user does, and checks each step against host facts. Destructive: it deletes the dual
# space, creates one through the normal system wizard, adds, opens, freezes and reopens a
# clone, pauses and resumes the space, and deletes it again. It ends with NO dual space.
#
# Steps (stop at the first failure; each writes PASS/FAIL to steps.tsv and keeps its
# hierarchy XML, screenshots, host facts and Prism.* log lines under steps/<id>/):
#   0-candidate  the installed PrismSpace is this checkout's debug build (built and
#                installed with root pm when it differs; never uninstalls)
#   a-reset      no dual space: an existing one is deleted through Settings (two-step
#                confirmation); pm remove-user only as a recorded FAILED fallback
#   b-create     Home -> create -> start -> system wizard to its final page -> system-app
#                picker (confirm) -> Home healthy; one enabled, running, unlocked managed
#                profile of user 0 owned by PrismSpace
#   b2-mode      Settings -> 权限模式 -> 普通模式 through the UI (the saved mode outlives
#                earlier sessions); the mode found is recorded as mode_before
#   c-clone     normal-mode clone through the dual-space install entry and the system
#                package installer; package installed in the profile; listed in the app
#   d-open       open from the Spaces tab; clone resumed in the profile; op=app.launch
#   e-freeze     freeze from the action sheet (hidden/suspended on the host), then open
#                it from the app: unfrozen and resumed
#   f-pause      pause through the quick-settings "work apps" tile, Home paused, Home's
#                resume button + system confirmation, profile running and Home healthy
#   g-delete     delete through Settings; user gone; Home "not created"
#
# Only installing the build, reading host facts, opening/closing the quick-settings panel
# and cleanup use adb/root. No product step is performed with root.
#
# Device state, not an app bug: after many profile create/delete cycles the HyperOS test
# device's MediaProvider failed for every NEW profile (logcat "Xattr:user.extdbnextrowid<id>
# not found" then "Exception thrown by custom scalar function"; even the system
# DownloadManager failed), so step c failed with op=file.import_apk_set reason=unexpected
# until the device was rebooted. If step c fails that way, reboot before debugging the app.

readonly PRISM_PACKAGE="com.yzddmr6.prismspace"
readonly MAIN_COMPONENT="$PRISM_PACKAGE/.MainActivity"
readonly STEPS_FILE="$PRISM_DEVICE_SCENARIO_DIR/steps.tsv"
readonly STATE_FILE="$PRISM_DEVICE_SCENARIO_DIR/state.properties"
readonly REMOTE_APK="/data/local/tmp/prismspace-user-smoke.apk"
readonly PROBE_PACKAGE="$PRISM_PROBE_PACKAGE"
readonly PROBE_LABEL="PrismProbe"
# Apps a clone may be made of, in order of preference: "<package> <launcher label>". The
# label is typed into the app's search field, so it must be plain ASCII. When none is
# installed in the main space, the project's Probe app (the shared gate fixture) is used,
# installed there first when absent.
readonly -a CLONE_CANDIDATES=("mark.via Via")

# Every label the suite depends on. "app" rows are read from this checkout's values-zh
# resources at run time; "rom" rows are system strings pinned with where they were seen.
readonly LABEL_TABLE='
nav_home              | app | lz_nav_home
nav_space             | app | lz_nav_space
nav_settings          | app | lz_nav_settings
home_healthy          | app | lz_home_status_normal_title
home_not_created      | app | lz_home_status_notcreated_title
home_paused           | app | lz_home_status_suspended_title
home_create           | app | lz_set_create_title
home_resume           | app | lz_set_resume_title
setup_start           | app | prism_setup_cta_primary
picker_title          | app | lz_sysapp_picker_title
picker_confirm        | app | lz_sysapp_picker_confirm
segment_main          | app | lz_space_main_name
segment_dual          | app | default_space_name
search_main           | app | lz_space_search_main
search_dual           | app | lz_space_search_dual
row_add_clone         | app | lz_space_row_add_clone
row_open              | app | lz_space_row_open
row_frozen            | app | lz_vm_chip_paused
clone_prepare         | app | lz_clone_prepare_packages
clone_go_install      | app | lz_home_pending_action
entry_install         | app | lz_pf_install
entry_installed       | app~ | lz_pf_install_done_title
sheet_open            | app | lz_app_launch
sheet_freeze          | app | lz_app_freeze
settings_general      | app | lz_set_group_general
mode_row_normal       | app | lz_app_method_filesync_summary
mode_row_enhanced     | app | lz_shell_enhanced_method
mode_shizuku          | app | lz_mode_shizuku
mode_root             | app | lz_mode_root
mode_sheet_normal     | app | lz_set_mode_normal_summary
settings_delete       | app | lz_set_delete_space_title
delete_continue       | app | lz_app_continue_delete
delete_confirm        | app | lz_app_permanently_delete
delete_inside_open    | app | lz_delete_inside_open
inside_delete         | app | lz_pf_delete_title
wizard_accept         | rom | 接受并继续 | HyperOS OS3.0.307 managedprovisioning PreProvisioningActivity
wizard_next           | rom | 下一步 | HyperOS OS3.0.307 managedprovisioning ProvisioningActivity, final page
notification_prompt   | rom | 发送通知 | HyperOS OS3.0.307 permissioncontroller GrantPermissionsActivity (contained)
notification_deny     | rom | 拒绝 | HyperOS OS3.0.307 permissioncontroller GrantPermissionsActivity
sources_toggle        | rom | 允许来自此来源的应用 | HyperOS OS3.0.307 settings ManageExternalSourcesActivity
sources_switch_id     | rom | com.android.settings:id/switchWidget | HyperOS OS3.0.307 settings ManageExternalSourcesActivity
risk_ack              | rom | 我已知晓可能存在的风险，并自愿承担可能导致的后果 | HyperOS OS3.0.307 securitycenter SpecialPermissionInterceptActivity (content-desc)
risk_ok               | rom | 确定 | HyperOS OS3.0.307 securitycenter SpecialPermissionInterceptActivity (after countdown)
install_attempt       | rom | 正尝试安装应用 | earlier HyperOS OS3.0.307 manual runs (contained); not seen in the suite runs
install_attempt_go    | rom | 继续 | earlier HyperOS OS3.0.307 manual runs
installer_offline_dialog    | rom | 若您信任该应用 | HyperOS OS3.0.307 miui packageinstaller offline-scan risk dialog (contained)
installer_offline_dialog_go | rom | 继续 | HyperOS OS3.0.307 miui packageinstaller offline-scan risk dialog
installer_offline_page      | rom | 无法进行联网检测 | HyperOS OS3.0.307 miui packageinstaller (contained)
installer_offline_retry     | rom | 重试 | HyperOS OS3.0.307 miui packageinstaller
installer_intro_ok    | rom | 知道了 | HyperOS OS3.0.307 miui packageinstaller
installer_continue    | rom | 继续安装 | HyperOS OS3.0.307 miui packageinstaller
installer_done        | rom | 完成 | HyperOS OS3.0.307 miui packageinstaller InstallProgressActivity
installer_decline     | rom | 放弃 | HyperOS OS3.0.307 miui packageinstaller security-guard upsell
qs_work_apps          | rom | 工作应用 | HyperOS OS3.0.307 SystemUI control-center tile (content-desc)
unpause_confirm       | rom | 解除暂停 | HyperOS OS3.0.307 android UnlaunchableAppActivity
captcha_frequent      | rom | 频繁 | HyperOS manual notes only (frequent-install slider); not seen in this suite
captcha_slider        | rom | 滑块 | HyperOS manual notes only (slider captcha); not seen in this suite
'

L() { ui_label "$1"; }

# --- Step bookkeeping ----------------------------------------------------------------------

CURRENT_STEP=""
STEP_DIR=""
STEP_STARTED=0
STEP_LOG_SINCE=""

device_clock() {
  device_adb shell "date +'%m-%d %H:%M:%S.000'" | prism_trim_cr | tr -d '\n'
}

# Saves the Prism.* (and installer/provisioning) log lines since the step started.
save_step_log() {
  [[ -n "$STEP_LOG_SINCE" && -n "$STEP_DIR" ]] || return 0
  device_adb shell "logcat -d -v threadtime -T '$STEP_LOG_SINCE'" 2>/dev/null \
    | prism_trim_cr \
    | grep -E ' Prism\.|ManagedProvisioning|PackageInstaller' > "$STEP_DIR/prism-log.txt" || true
}

fact() {
  printf '%s=%s\n' "$1" "$2" >> "$STEP_DIR/facts.txt"
}

step_begin() {
  CURRENT_STEP="$1"
  STEP_DIR="$PRISM_DEVICE_SCENARIO_DIR/steps/$1"
  mkdir -p "$STEP_DIR"
  : > "$STEP_DIR/facts.txt"
  UI_EVIDENCE_DIR="$STEP_DIR"
  UI_SEQ=0
  UI_FAIL_REASON=""
  UI_FAIL_MESSAGE=""
  STEP_STARTED=$SECONDS
  STEP_LOG_SINCE="$(device_clock)"
  echo "STEP $1: $2"
}

step_end() {
  save_step_log
  ui_screenshot end || true
  printf '%s\tPASS\t%s\t-\t-\n' "$CURRENT_STEP" "$((SECONDS - STEP_STARTED))" >> "$STEPS_FILE"
  echo "STEP $CURRENT_STEP: PASS ($((SECONDS - STEP_STARTED))s)"
  CURRENT_STEP=""
}

# Fails the current step with a reason code; the EXIT trap records it.
step_fail() {
  local reason="$1" message="$2"
  ui_fail_with_evidence "${CURRENT_STEP:-step}" "$message" "$reason"
}

on_exit() {
  local code=$?
  if [[ -n "$CURRENT_STEP" ]]; then
    set +e
    save_step_log
    record_user_facts
    local reason="${UI_FAIL_REASON:-command_failed}"
    local detail="${UI_FAIL_MESSAGE:-see execute.stderr}"
    printf '%s\tFAIL\t%s\t%s\t%s\n' \
      "$CURRENT_STEP" "$((SECONDS - STEP_STARTED))" "$reason" "${detail//$'\t'/ }" >> "$STEPS_FILE"
    echo "STEP $CURRENT_STEP: FAIL reason=$reason" >&2
    ((code != 0)) || code=1
  fi
  exit "$code"
}

state_set() { printf '%s=%s\n' "$1" "$2" >> "$STATE_FILE"; }
state_get() { [[ -f "$STATE_FILE" ]] && sed -n "s/^$1=//p" "$STATE_FILE" | tail -1; }

# Bounded host poll: polls the command once a second until it succeeds.
wait_host() {
  local timeout_seconds="$1" description="$2"
  shift 2
  local deadline=$((SECONDS + timeout_seconds))
  until "$@"; do
    ((SECONDS < deadline)) || { step_fail host_state_timeout "$description not reached within ${timeout_seconds}s"; return 1; }
    sleep 1
  done
}

# --- Host facts -------------------------------------------------------------------------

users_verbose() {
  device_adb shell cmd user list -v | prism_trim_cr
}

# Managed profiles of user 0 whoever owns them; diagnostics only.
managed_profiles_of_parent() {
  prism_managed_profile_ids_of_parent <(users_verbose)
}

# PrismSpace-owned managed profiles of user 0 (the library's one definition). Other users,
# such as the vendor clone profile, are never counted or touched.
owned_profiles() {
  local owners="$STEP_DIR/owners.txt"
  prism_capture_owners "$owners" >/dev/null 2>&1 || return 1
  prism_owned_profile_ids "$owners" "$PRISM_PACKAGE"
}

user_line() {
  users_verbose | awk -v id="$1" '$0 ~ "^[0-9]+: id=" id ","'
}

user_absent() {
  ! prism_user_exists "$1"
}

user_running_unlocked() {
  [[ "$(prism_user_state "$1")" == "RUNNING_UNLOCKED" ]]
}

user_quiet() {
  [[ "$(user_line "$1")" == *QUIET_MODE* ]]
}

user_running_not_quiet() {
  user_running_unlocked "$1" && ! user_quiet "$1"
}

package_user_flags() {
  device_adb shell "dumpsys package $1" | prism_trim_cr | awk -v id="$2" '$1 == "User" && $2 == id ":" && !seen++ { print }'
}

package_frozen() {
  local flags
  flags="$(package_user_flags "$1" "$2")"
  [[ "$flags" == *"hidden=true"* || "$flags" == *"suspended=true"* ]]
}

package_unfrozen() {
  local flags
  flags="$(package_user_flags "$1" "$2")"
  [[ "$flags" == *"hidden=false"* && "$flags" == *"suspended=false"* ]]
}

profile_package_installed() {
  prism_package_present "$PROFILE_ID" "$CLONE_PACKAGE"
}

# Prints the single PrismSpace-owned, enabled, running, unlocked managed profile of user 0.
healthy_profile() {
  local -a ids=()
  local id
  while IFS= read -r id; do ids+=("$id"); done < <(owned_profiles)
  ((${#ids[@]} == 1)) || return 1
  id="${ids[0]}"
  [[ "$(user_line "$id")" != *DISABLED* ]] || return 1
  user_running_unlocked "$id" || return 1
  printf '%s\n' "$id"
}

record_user_facts() {
  users_verbose > "$STEP_DIR/users.txt" || true
  prism_capture_owners "$STEP_DIR/owners.txt" >/dev/null 2>&1 || true
}

# --- UI helpers ----------------------------------------------------------------------------

prism_navigation_shown() { ui_has "$1" "last:text=$(L nav_settings)"; }

# Waits for PrismSpace's bottom navigation, answering a notification-permission prompt
# (the dual-space PrismSpace may raise one over the main space) the way a user would.
wait_prism_navigation() {
  ui_drive_until "$1" "$2" prism_navigation_shown \
    "text~=$(L notification_prompt) -> text=$(L notification_deny)"
}

# Starts PrismSpace in the main space from a clean task (as after swiping it away) and
# waits for the bottom navigation.
open_prism_fresh() {
  device_adb shell "am force-stop --user 0 $PRISM_PACKAGE" >/dev/null || return 1
  device_adb shell "am start --user 0 -W -n $MAIN_COMPONENT" >/dev/null || return 1
  wait_prism_navigation 30 launched
}

# Brings the existing PrismSpace task of the main space back to the front (recents).
return_to_prism() {
  device_adb shell "am start --user 0 -n $MAIN_COMPONENT" >/dev/null 2>&1
  wait_prism_navigation 20 returned
}

focus_is() {
  local user="$1" package="$2" focus
  focus="$(ui_focus)"
  [[ "$focus" == "$user $package "* ]]
}

wait_focus() {
  local timeout_seconds="$1" user="$2" package="$3"
  local deadline=$((SECONDS + timeout_seconds))
  until focus_is "$user" "$package"; do
    ((SECONDS < deadline)) || { step_fail wrong_foreground "expected u$user $package in front within ${timeout_seconds}s"; return 1; }
    sleep 1
  done
  fact resumed "$(ui_focus)"
}

in_space_entry_shown() {
  focus_is "$PENDING_DELETE_ID" "$PRISM_PACKAGE"
}

# Settings -> delete -> continue -> permanently delete, through the two-step confirmation.
# Explicit "|| return" because step a calls it as a condition (where set -e is off).
delete_space_through_app() {
  local profile_id="$1"
  PENDING_DELETE_ID="$profile_id"
  open_prism_fresh || return 1
  ui_tap 10 "last:text=$(L nav_settings)" settings || return 1
  ui_scroll_to_and_tap 30 "text=$(L settings_delete)" delete-row || return 1
  ui_wait_any 15 delete-sheet "text=$(L delete_continue)" "text=$(L delete_inside_open)" \
    "text=$(L inside_delete)" || return 1
  if ((UI_MATCH_INDEX == 2)); then
    # The app's bridge auto-recovery put the dual-space PrismSpace page in front (it does
    # so while the bridge is down); the user deletes from the page that is on screen.
    fact delete_route "inside the dual space (its page was brought to the front: $(ui_focus))"
    ui_scroll_to_and_tap 30 "text=$(L inside_delete)" inside-delete-row || return 1
  elif ((UI_MATCH_INDEX == 1)); then
    # The main space cannot delete directly (for example its bridge to the space is down)
    # and sends the user into the dual space: follow that path, as a user would.
    fact delete_route "inside the dual space (main space offered $(L delete_inside_open))"
    ui_tap 5 "text=$(L delete_inside_open)" delete-inside-open || return 1
    ui_drive_until 30 in-space-entry in_space_entry_shown \
      "text~=$(L notification_prompt) -> text=$(L notification_deny)" || return 1
    ui_scroll_to_and_tap 30 "text=$(L inside_delete)" inside-delete-row || return 1
  else
    fact delete_route "from the main space"
  fi
  ui_tap 15 "text=$(L delete_continue)" delete-continue || return 1
  ui_tap 15 "text=$(L delete_confirm)" delete-confirm || return 1
  wait_host 90 "user $profile_id removed" user_absent "$profile_id" || return 1
  fact deleted_user "$profile_id"
}

require_home_not_created() {
  ui_tap 10 "last:text=$(L nav_home)" home
  ui_wait_for 30 "text=$(L home_not_created)" home-not-created
  [[ -z "$(owned_profiles)" ]] || {
    step_fail profile_still_present "Home says not created but a PrismSpace-owned profile remains"
    return 1
  }
  fact home "$(L home_not_created)"
}

# Opens the Spaces tab on the given segment, searches for the label, and waits for its row.
open_space_row() {
  local segment="$1" search="$2" label="$3"
  ui_tap 10 "last:text=$(L nav_space)" nav-space
  ui_tap 10 "text=$segment" segment
  ui_tap 10 "text=$search" search
  ui_type "$label"
  ui_wait_for 20 "last:text=$label" row
}

# --- Steps -----------------------------------------------------------------------------------

step_candidate() {
  step_begin 0-candidate "installed PrismSpace is this checkout's debug build"
  "$PRISM_DEVICE_REPOSITORY_ROOT/gradlew" -p "$PRISM_DEVICE_REPOSITORY_ROOT" --console=plain -q \
    :assembly:assembleDebug > "$STEP_DIR/gradle.txt" 2>&1 || {
    step_fail build_failed "assembleDebug failed; see $STEP_DIR/gradle.txt"
    return 1
  }
  local candidate local_hash installed_path installed_hash
  candidate="$(prism_find_single_apk "$PRISM_DEVICE_REPOSITORY_ROOT/assembly/build/outputs/apk/debug" Debug)"
  local_hash="$(sha256sum "$candidate" | awk '{print $1}')"
  installed_path="$(prism_package_path 0 "$PRISM_PACKAGE")"
  installed_hash=""
  [[ -n "$installed_path" ]] && installed_hash="$(prism_root_sha256 "$installed_path")"
  fact candidate_sha256 "$local_hash"
  fact installed_sha256_before "$installed_hash"
  if [[ "$installed_hash" != "$local_hash" ]]; then
    prism_root_shell "rm -f $REMOTE_APK" >/dev/null
    device_adb push "$candidate" "$REMOTE_APK" >/dev/null
    local output
    output="$(prism_root_shell "pm install -r -t $REMOTE_APK")"
    prism_root_shell "rm -f $REMOTE_APK" >/dev/null
    fact install_output "$output"
    [[ "$output" == *Success* ]] || {
      UI_FAIL_REASON=candidate_install_failed
      UI_FAIL_MESSAGE="pm install: $output"
      echo "reason=candidate_install_failed: $output (a differently signed PrismSpace needs the release gate's deploy stage)" >&2
      return 1
    }
    installed_hash="$(prism_root_sha256 "$(prism_package_path 0 "$PRISM_PACKAGE")")"
  fi
  fact installed_sha256 "$installed_hash"
  [[ "$installed_hash" == "$local_hash" ]] || {
    UI_FAIL_REASON=candidate_mismatch
    UI_FAIL_MESSAGE="installed=$installed_hash local=$local_hash"
    echo "reason=candidate_mismatch installed=$installed_hash local=$local_hash" >&2
    return 1
  }
  step_end
}

step_reset() {
  step_begin a-reset "bring the device to no dual space through the app"
  local -a ids=()
  local id
  # A system wizard left over from an earlier, interrupted creation resurfaces above
  # PrismSpace on HyperOS. It belongs to no flow of this run: close it (recorded).
  local activities
  activities="$(device_adb shell dumpsys activity activities | prism_trim_cr)"
  if [[ "$activities" == *"com.android.managedprovisioning/"* ]]; then
    device_adb shell am force-stop com.android.managedprovisioning >/dev/null
    fact stale_provisioning_wizard "force-stopped com.android.managedprovisioning before the run"
  fi
  # Only PrismSpace-owned profiles are ours to delete; the precondition already proved no one
  # else holds the managed-profile slot.
  while IFS= read -r id; do ids+=("$id"); done < <(owned_profiles)
  record_user_facts
  fact owned_profiles_before "${ids[*]:-none}"
  if ((${#ids[@]} > 1)); then
    step_fail several_owned_profiles "expected at most one PrismSpace-owned profile, found: ${ids[*]}"
    return 1
  fi
  if ((${#ids[@]} == 1)); then
    id="${ids[0]}"
    if ! (delete_space_through_app "$id"); then
      # The app path failed: remove the space with root so later runs start clean, and
      # record this as a failed check.
      local failed_reason="${UI_FAIL_REASON:-app_delete_failed}"
      prism_root_shell "pm remove-user $id" > "$STEP_DIR/fallback-remove-user.txt" 2>&1 || true
      fact fallback_pm_remove_user "used"
      UI_FAIL_REASON="app_delete_failed_fallback_used"
      UI_FAIL_MESSAGE="deleting user $id through the app failed ($failed_reason); removed with pm remove-user"
      echo "reason=app_delete_failed_fallback_used: deleting user $id through the app failed ($failed_reason); removed with pm remove-user" >&2
      return 1
    fi
  fi
  open_prism_fresh
  require_home_not_created
  step_end
}

# Condition for the drive: the wizard's final page or PrismSpace taking over.
wizard_final_page() { ui_has "$1" "text=$(L wizard_next)"; }

step_create() {
  step_begin b-create "create the dual space through the normal system wizard"
  open_prism_fresh
  ui_tap 10 "last:text=$(L nav_home)" home
  ui_tap 30 "text=$(L home_create)" home-create
  ui_tap 30 "text=$(L setup_start)" setup-start
  ui_tap 60 "text=$(L wizard_accept)" wizard-accept
  # The final page only appears once the system finished provisioning the profile.
  if ! ui_tap 150 "text=$(L wizard_next)" wizard-next; then
    local id line
    for id in $(managed_profiles_of_parent); do
      line="$(user_line "$id")"
      fact profile_after_wizard "$line"
      if [[ "$line" == *DISABLED* ]]; then
        UI_FAIL_REASON=wizard_left_profile_disabled
        UI_FAIL_MESSAGE="the system wizard never reached its final page and user $id stayed DISABLED: $line"
      fi
    done
    return 1
  fi
  ui_wait_for 60 "text=$(L picker_title)" picker
  ui_tap 10 "text=$(L picker_confirm)" picker-confirm
  ui_wait_for 60 "text=$(L home_healthy)" home-healthy
  wait_host 30 "one healthy PrismSpace-owned managed profile" healthy_profile >/dev/null
  PROFILE_ID="$(healthy_profile)"
  record_user_facts
  fact profile_id "$PROFILE_ID"
  fact profile_user_line "$(user_line "$PROFILE_ID")"
  fact profile_state "$(prism_user_state "$PROFILE_ID")"
  fact profile_owner "$PRISM_PACKAGE"
  fact home "$(L home_healthy)"
  state_set profile_id "$PROFILE_ID"
  step_end
}

# Settings -> 权限模式 -> 普通模式, the way a user switches. The saved mode survives earlier
# sessions (a Shizuku or Root choice would make step c take the privileged path), so the run
# establishes it instead of assuming it; the mode found is recorded as mode_before.
step_normal_mode() {
  step_begin b2-mode "select 普通模式 under Settings -> 权限模式"
  open_prism_fresh
  ui_tap 10 "last:text=$(L nav_settings)" settings
  # The 通用 group title sits right below the mode row: once it is on screen, so is the row.
  # Tapping a group title does nothing.
  ui_scroll_to_and_tap 30 "text=$(L settings_general)" mode-group
  ui_wait_any 10 mode-row "text=$(L mode_row_normal)" "text=$(L mode_row_enhanced)"
  local before=normal
  if ((UI_MATCH_INDEX == 1)); then
    if ui_has "$UI_LAST_XML" "text=$(L mode_shizuku)"; then before=shizuku
    elif ui_has "$UI_LAST_XML" "text=$(L mode_root)"; then before=root
    else before=enhanced-unknown
    fi
  fi
  fact mode_before "$before"
  state_set mode_before "$before"
  if [[ "$before" != normal ]]; then
    ui_tap 10 "text=$(L mode_row_enhanced)" mode-row-open
    ui_tap 15 "text=$(L mode_sheet_normal)" mode-sheet-normal
    ui_wait_gone 15 "text=$(L mode_sheet_normal)" mode-sheet-closed
    ui_wait_for 15 "text=$(L mode_row_normal)" mode-row-normal
  fi
  fact mode_after normal
  step_end
}

choose_clone_app() {
  local candidate package label
  for candidate in "${CLONE_CANDIDATES[@]}"; do
    read -r package label <<< "$candidate"
    if prism_package_present 0 "$package"; then
      CLONE_PACKAGE="$package"
      CLONE_LABEL="$label"
      fact clone_source "installed candidate"
      return 0
    fi
  done
  local probe_result
  probe_result="$(prism_ensure_probe_in_parent "$STEP_DIR" 2> "$STEP_DIR/probe-install.txt")" || {
    step_fail probe_install_failed "$(tr '\n' ' ' < "$STEP_DIR/probe-install.txt")"
    return 1
  }
  CLONE_PACKAGE="$PROBE_PACKAGE"
  CLONE_LABEL="$PROBE_LABEL"
  if [[ "$probe_result" == "installed" ]]; then
    fact clone_source "probe installed into main space by the suite"
    state_set probe_installed_by_suite true
  else
    fact clone_source "probe already installed in main space"
  fi
}

install_entry_ready() { ui_has "$1" "text=$(L entry_install)"; }

clone_installed() {
  ui_has "$1" "text~=$(L entry_installed)" && profile_package_installed
}

step_clone() {
  step_begin c-clone "add a clone in normal mode through the system package installer"
  PROFILE_ID="$(state_get profile_id)"
  choose_clone_app
  fact clone_package "$CLONE_PACKAGE"
  fact clone_label "$CLONE_LABEL"
  if profile_package_installed; then
    step_fail clone_already_present "$CLONE_PACKAGE is already installed in user $PROFILE_ID"
    return 1
  fi
  state_set clone_package "$CLONE_PACKAGE"
  state_set clone_label "$CLONE_LABEL"

  open_prism_fresh
  open_space_row "$(L segment_main)" "$(L search_main)" "$CLONE_LABEL"
  ui_tap 10 "text=$(L row_add_clone)" add-clone
  ui_tap 15 "text=$(L clone_prepare)" prepare
  ui_tap 60 "text=$(L clone_go_install)" go-install
  ui_drive_until 30 entry install_entry_ready \
    "text~=$(L notification_prompt) -> text=$(L notification_deny)"
  wait_focus 10 "$PROFILE_ID" "$PRISM_PACKAGE"
  ui_tap 10 "text=$(L entry_install)" entry-install
  # The MIUI installer's online scan can fail while a new profile's network comes up; the
  # user path is its own "retry" button. Each use is recorded in prompts.log, and a scan
  # that never succeeds fails with installer_offline_check.
  if ! ui_drive_until 120 installer clone_installed \
    "unchecked:desc=$(L risk_ack)" \
    "checked:desc=$(L risk_ack) -> text=$(L risk_ok)" \
    "unchecked:id=$(L sources_switch_id) -> text=$(L sources_toggle)" \
    "checked:id=$(L sources_switch_id) -> key:BACK" \
    "text~=$(L install_attempt) -> text=$(L install_attempt_go)" \
    "text~=$(L installer_offline_dialog) -> text=$(L installer_offline_dialog_go)" \
    "text~=$(L installer_offline_page) -> text=$(L installer_offline_retry)" \
    "text=$(L installer_intro_ok)" \
    "text=$(L installer_continue)" \
    "text=$(L installer_decline)" \
    "text=$(L installer_done)" \
    "text~=$(L notification_prompt) -> text=$(L notification_deny)"; then
    if [[ -f "$UI_LAST_XML" ]] && ui_has "$UI_LAST_XML" "text~=$(L installer_offline_page)"; then
      UI_FAIL_REASON=installer_offline_check
    fi
    return 1
  fi
  fact profile_package_path "$(prism_package_path "$PROFILE_ID" "$CLONE_PACKAGE")"
  fact installer_package "$(device_adb shell "dumpsys package $CLONE_PACKAGE" | prism_trim_cr | sed -n 's/^ *installerPackageName=//p' | sed -n '1p')"
  [[ -f "$STEP_DIR/prompts.log" ]] && fact prompts_handled "$(cut -f3 "$STEP_DIR/prompts.log" | tr '\n' ';')"

  open_prism_fresh
  open_space_row "$(L segment_dual)" "$(L search_dual)" "$CLONE_LABEL"
  ui_wait_for 10 "text=$(L row_open)" listed
  fact listed_in_app "dual segment row with $(L row_open)"
  step_end
}

require_launch_log() {
  save_step_log
  grep -E "op=app.launch route=[a-z_]+ .*pkg=$CLONE_PACKAGE user=$PROFILE_ID" "$STEP_DIR/prism-log.txt" \
    > "$STEP_DIR/launch-log.txt" || {
    step_fail launch_not_logged "no op=app.launch line for $CLONE_PACKAGE user $PROFILE_ID"
    return 1
  }
  fact launch_log "$(tail -1 "$STEP_DIR/launch-log.txt" | sed 's/^.*op=app.launch/op=app.launch/')"
}

step_open() {
  step_begin d-open "open the clone from the Spaces tab"
  PROFILE_ID="$(state_get profile_id)"
  CLONE_PACKAGE="$(state_get clone_package)"
  CLONE_LABEL="$(state_get clone_label)"
  open_prism_fresh
  open_space_row "$(L segment_dual)" "$(L search_dual)" "$CLONE_LABEL"
  ui_tap 10 "text=$(L row_open)" open
  wait_focus 20 "$PROFILE_ID" "$CLONE_PACKAGE"
  require_launch_log
  step_end
}

step_freeze() {
  step_begin e-freeze "freeze the clone, then open it from the app"
  PROFILE_ID="$(state_get profile_id)"
  CLONE_PACKAGE="$(state_get clone_package)"
  CLONE_LABEL="$(state_get clone_label)"
  open_prism_fresh
  open_space_row "$(L segment_dual)" "$(L search_dual)" "$CLONE_LABEL"
  ui_tap 10 "last:text=$CLONE_LABEL" action-sheet
  ui_tap 10 "text=$(L sheet_freeze)" freeze
  ui_wait_for 20 "text=$(L row_frozen)" frozen-row
  wait_host 20 "$CLONE_PACKAGE hidden or suspended in user $PROFILE_ID" package_frozen "$CLONE_PACKAGE" "$PROFILE_ID"
  fact frozen_flags "$(package_user_flags "$CLONE_PACKAGE" "$PROFILE_ID")"
  ui_tap 10 "last:text=$CLONE_LABEL" action-sheet-frozen
  ui_tap 10 "text=$(L sheet_open)" open-frozen
  wait_focus 20 "$PROFILE_ID" "$CLONE_PACKAGE"
  package_unfrozen "$CLONE_PACKAGE" "$PROFILE_ID" || {
    step_fail still_frozen "$CLONE_PACKAGE resumed but flags are $(package_user_flags "$CLONE_PACKAGE" "$PROFILE_ID")"
    return 1
  }
  fact unfrozen_flags "$(package_user_flags "$CLONE_PACKAGE" "$PROFILE_ID")"
  require_launch_log
  step_end
}

step_pause() {
  step_begin f-pause "pause through quick settings, resume from Home"
  PROFILE_ID="$(state_get profile_id)"
  open_prism_fresh
  ui_tap 10 "last:text=$(L nav_home)" home
  ui_wait_for 20 "text=$(L home_healthy)" home-healthy-before
  # The panel is opened with the status-bar service (the swipe-down gesture's equivalent);
  # the tile itself is tapped like a user would.
  device_adb shell cmd statusbar expand-settings >/dev/null
  fact pause_trigger "quick-settings tile desc=$(L qs_work_apps) tapped; panel opened with cmd statusbar expand-settings"
  ui_tap 10 "desc=$(L qs_work_apps)" qs-tile
  wait_host 20 "user $PROFILE_ID in quiet mode" user_quiet "$PROFILE_ID"
  fact paused_user_line "$(user_line "$PROFILE_ID")"
  device_adb shell cmd statusbar collapse >/dev/null
  ui_wait_for 30 "text=$(L home_paused)" home-paused
  ui_tap 10 "text=$(L home_resume)" home-resume
  ui_tap 20 "text=$(L unpause_confirm)" unpause-confirm
  wait_host 30 "user $PROFILE_ID running, unlocked, not quiet" user_running_not_quiet "$PROFILE_ID"
  fact resumed_user_line "$(user_line "$PROFILE_ID")"
  fact resumed_state "$(prism_user_state "$PROFILE_ID")"
  fact foreground_after_resume "$(ui_focus)"
  return_to_prism
  ui_tap 10 "last:text=$(L nav_home)" home-after
  ui_wait_for 30 "text=$(L home_healthy)" home-healthy-after
  fact home "$(L home_healthy)"
  step_end
}

step_delete() {
  step_begin g-delete "delete the dual space through the app"
  PROFILE_ID="$(state_get profile_id)"
  record_user_facts
  delete_space_through_app "$PROFILE_ID"
  require_home_not_created
  record_user_facts
  step_end
}

# --- Actions ----------------------------------------------------------------------------------

precondition() {
  require_destructive_authorization
  local current_user
  current_user="$(device_adb shell am get-current-user | prism_trim_cr | tr -d '\n')"
  [[ "$current_user" == "0" ]] || { echo "User-layer smoke requires parent user 0" >&2; return 1; }
  [[ "$(prism_root_shell id)" == uid=0* ]] || { echo "User-layer smoke requires root for host facts" >&2; return 1; }
  prism_package_present 0 "$PRISM_PACKAGE" || { echo "PrismSpace is not installed in user 0" >&2; return 1; }
  # The run creates a dual space through the system wizard: the managed-profile slot of
  # user 0 must not be held by anyone else (a vendor clone profile does not hold it).
  prism_require_no_foreign_managed_profile "$PRISM_PACKAGE" "$PRISM_DEVICE_SCENARIO_DIR"
  ui_labels_load "$LABEL_TABLE" "$PRISM_DEVICE_REPOSITORY_ROOT"
  ui_labels_write "$PRISM_DEVICE_SCENARIO_DIR/labels.tsv"
  {
    printf 'stay_on_while_plugged_in=%s\n' "$(device_adb shell settings get global stay_on_while_plugged_in | prism_trim_cr | tr -d '\n')"
  } > "$STATE_FILE"
}

execute() {
  ui_labels_load "$LABEL_TABLE" "$PRISM_DEVICE_REPOSITORY_ROOT"
  UI_BLOCKER_SPECS=("text~=$(L captcha_frequent)" "text~=$(L captcha_slider)")
  UI_BLOCKER_REASONS=(install_captcha install_captcha)
  printf 'step\tstatus\tseconds\treason\tdetail\n' > "$STEPS_FILE"
  trap on_exit EXIT
  if [[ "${PRISM_UI_TRACE:-0}" == "1" ]]; then
    exec {trace_fd}> "$PRISM_DEVICE_SCENARIO_DIR/trace.txt"
    BASH_XTRACEFD=$trace_fd
    set -x
  fi

  # Keep the screen on while plugged in for the run; cleanup restores the setting.
  prism_root_shell "settings put global stay_on_while_plugged_in 7" >/dev/null
  device_adb shell input keyevent KEYCODE_WAKEUP >/dev/null
  prism_root_shell "wm dismiss-keyguard" >/dev/null

  local started=$SECONDS
  step_candidate
  step_reset
  step_create
  step_normal_mode
  step_clone
  step_open
  step_freeze
  step_pause
  step_delete
  printf 'total_seconds=%s\n' "$((SECONDS - started))" >> "$STATE_FILE"
  echo "User-layer smoke passed in $((SECONDS - started))s"
}

cleanup() {
  local failed=0
  local stay_on
  stay_on="$(state_get stay_on_while_plugged_in || true)"
  if [[ "$stay_on" =~ ^[0-9]+$ ]]; then
    prism_root_shell "settings put global stay_on_while_plugged_in $stay_on" >/dev/null || failed=1
  elif [[ "$stay_on" == "null" ]]; then
    prism_root_shell "settings delete global stay_on_while_plugged_in" >/dev/null || failed=1
  fi
  device_adb shell cmd statusbar collapse >/dev/null 2>&1 || true
  prism_root_shell "rm -f $REMOTE_APK $UI_REMOTE_XML" >/dev/null || failed=1
  if [[ "$(state_get probe_installed_by_suite || true)" == "true" ]]; then
    prism_root_shell "pm uninstall --user 0 $PROBE_PACKAGE" >/dev/null 2>&1 || failed=1
  fi
  return "$failed"
}

case "${1:-}" in
  precondition) precondition ;;
  execute) execute ;;
  cleanup) cleanup ;;
  *) exit 2 ;;
esac
