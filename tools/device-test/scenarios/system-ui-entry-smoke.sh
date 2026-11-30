#!/usr/bin/env bash
set -euo pipefail

source "${PRISM_DEVICE_TEST_COMMON:?}"
source "$(dirname "$PRISM_DEVICE_TEST_COMMON")/prism-device.sh"
source "$(dirname "$PRISM_DEVICE_TEST_COMMON")/ui.sh"
require_device_test_environment

# Opening PrismSpace in the main space and its entry page in the dual space puts nothing else in front
# (foreground-conduct spec). The verdict rests on two facts only: the focused app (dumpsys window) and
# the absence of a permission request launched by PrismSpace (dumpsys activity). Screenshots and
# hierarchies are evidence; a hierarchy the tool cannot capture is reported, never a failure.

readonly PRISM_PACKAGE="com.yzddmr6.prismspace"
readonly MAIN_COMPONENT="$PRISM_PACKAGE/.MainActivity"
readonly PROFILE_COMPONENT="$PRISM_PACKAGE/.settings.PrismSettingsActivity"
readonly PROFILE_ID_FILE="$PRISM_DEVICE_SCENARIO_DIR/profile-id.txt"
# Long enough to cover one automatic connect after the main-space launch (about 1-2 s on the device).
readonly OBSERVATION_SECONDS="${PRISM_UI_ENTRY_OBSERVATION_SECONDS:-6}"
# PrismSpace's own no-UI steps: they show nothing and finish at once, so they may hold the focus for a
# moment while the page underneath stays visible. Anything else in front is a failure.
readonly NO_UI_STEPS='android/com\.android\.internal\.app\.(IntentForwarderActivity|ForwardIntentToManagedProfile)|com\.yzddmr6\.prismspace/(\.prism\.launch\.LaunchRelayActivity|\.shuttle\.ShuttleCarrierActivity)'
UI_EVIDENCE_DIR="$PRISM_DEVICE_SCENARIO_DIR"

focused_application() {
  device_adb shell dumpsys window \
    | prism_trim_cr \
    | awk '/mFocusedApp=/ { if (!found) print; found = 1 }'
}

wake_display() {
  prism_root_shell "cmd power wakeup" >/dev/null
  prism_root_shell "wm dismiss-keyguard" >/dev/null
}

# Fails when a permission request launched by PrismSpace is alive in the activity stack.
require_no_permission_request() {
  local name="$1" activities="$PRISM_DEVICE_SCENARIO_DIR/$1-activities.txt"
  device_adb shell dumpsys activity activities | prism_trim_cr > "$activities"
  require_nonempty_file "$activities" "$name activity stack"
  if awk -v pkg="$PRISM_PACKAGE" '
      /^ *\* Hist/ { request = 0 }
      /act=android\.content\.pm\.action\.REQUEST_PERMISSIONS|GrantPermissionsActivity/ { request = 1 }
      request && index($0, "launchedFromPackage=" pkg) { found = 1 }
      END { exit found ? 0 : 1 }' "$activities"; then
    echo "$name: a permission request launched by PrismSpace is on the activity stack" >&2
    return 1
  fi
}

# Polls the focus for [seconds]: every sample is the expected PrismSpace page of [user] or one of
# PrismSpace's no-UI steps; the last sample must be the expected page itself.
require_focus_held() {
  local name="$1" user="$2" component="$3" seconds="$4"
  local samples="$PRISM_DEVICE_SCENARIO_DIR/$name-focus-samples.txt" sample deadline=$((SECONDS + seconds))
  : > "$samples"
  while :; do
    sample="$(focused_application)"
    printf '%s\t%s\n' "$SECONDS" "$sample" >> "$samples"
    if [[ "$sample" == *" u$user $component "* ]]; then :
    elif printf '%s' "$sample" | grep -E "$NO_UI_STEPS" >/dev/null; then :
    else
      echo "$name: focus left the PrismSpace page of user $user: $sample" >&2
      return 1
    fi
    ((SECONDS < deadline)) || break
    sleep 1
  done
  [[ "$sample" == *" u$user $component "* ]] || {
    echo "$name: after ${seconds}s the focus is not the PrismSpace page of user $user: $sample" >&2
    return 1
  }
}

precondition() {
  local current_user
  current_user="$(device_adb shell am get-current-user | prism_trim_cr | tr -d '\n')"
  [[ "$current_user" == "0" ]] || { echo "UI smoke requires parent user 0" >&2; return 1; }
  local owners="$PRISM_DEVICE_SCENARIO_DIR/owners.txt"
  prism_capture_owners "$owners"
  local profile_id
  profile_id="$(prism_require_single_owned_profile "$owners" "$PRISM_PACKAGE")"
  [[ "$(prism_user_state "$profile_id")" == "RUNNING_UNLOCKED" ]] || return 1
  printf '%s\n' "$profile_id" > "$PROFILE_ID_FILE"
}

execute() {
  local profile_id
  profile_id="$(<"$PROFILE_ID_FILE")"
  wake_display
  device_adb shell "am force-stop --user 0 $PRISM_PACKAGE" >/dev/null
  device_adb shell "am start --user 0 -W -n $MAIN_COMPONENT" \
    | prism_trim_cr > "$PRISM_DEVICE_SCENARIO_DIR/parent-launch.txt"
  require_focus_held parent 0 "$MAIN_COMPONENT" "$OBSERVATION_SECONDS"
  require_no_permission_request parent
  ui_capture_evidence parent

  device_adb shell "am force-stop --user $profile_id $PRISM_PACKAGE" >/dev/null
  device_adb shell "am start --user $profile_id -W -n $PROFILE_COMPONENT" \
    | prism_trim_cr > "$PRISM_DEVICE_SCENARIO_DIR/profile-launch.txt"
  require_focus_held profile "$profile_id" "$PROFILE_COMPONENT" 3
  require_no_permission_request profile
  ui_capture_evidence profile
}

cleanup() {
  local failed=0
  local profile_id=""
  [[ -s "$PROFILE_ID_FILE" ]] && profile_id="$(<"$PROFILE_ID_FILE")"
  device_adb shell "am force-stop --user 0 $PRISM_PACKAGE" >/dev/null || failed=1
  if [[ "$profile_id" =~ ^[0-9]+$ ]]; then
    device_adb shell "am force-stop --user $profile_id $PRISM_PACKAGE" >/dev/null || failed=1
  fi
  prism_root_shell "rm -f $UI_REMOTE_XML" >/dev/null || failed=1
  return "$failed"
}

case "${1:-}" in
  precondition) precondition ;;
  execute) execute ;;
  cleanup) cleanup ;;
  *) exit 2 ;;
esac
