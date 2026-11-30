#!/usr/bin/env bash
# Stateful fake of the Android facts the release-gate scenarios read and change. Sourced by
# fake-adb.sh when FAKE_ADB_DEVICE_DIR is set. State files in that directory:
#   users          Android user ids, one per line (0 first)
#   owners         user ids whose profile owner is PrismSpace
#   foreign-owners optional: "<user id> <package>" profile owners that are not PrismSpace
#   user-types     optional: "<user id> <type>" (default profile.MANAGED of parent 0), for
#                  example "999 profile.CLONE" or "12 full.SECONDARY"
#   pkg-prism      PrismSpace install: hash=, cert=, versionCode=, versionName=, installer=
#   pkg-test       present when the instrumentation package is installed
#   pkg-probe      present when the PrismProbe fixture is installed in user 0
#   profile-stale  optional: a hash the dual space reports instead (simulates a stale copy)
#   next-user      next Android user id handed out by profile creation (default 11)
#   owner-lag      optional: N. A removed user's PrismSpace profile-owner record outlives the
#                  user for N device-policy reads (seen on HyperOS OS3.0.307); while any such
#                  record is listed, uninstalling PrismSpace fails with
#                  DELETE_FAILED_INTERNAL_ERROR
#   stale-owners   "<user id> <reads left>" records kept by owner-lag
#   uninstall-fails optional: uninstalling PrismSpace fails even with no owner record
#   root-denied    optional: the profile-creation driver fails with RootDenied
#   files/         files pushed to the device
# Fixture "APKs" are text files with package=, cert=, versionCode=, versionName= lines.
# Returns 99 for commands the model does not own.

readonly MODEL_PRISM="com.yzddmr6.prismspace"
readonly MODEL_TEST="com.yzddmr6.prismspace.test"
readonly MODEL_PROBE="com.yzddmr6.prismprobe"

model_file() { printf '%s/files/%s' "$FAKE_ADB_DEVICE_DIR" "${1//\//_}"; }
model_prop() { sed -n "s/^$2=//p" "$1" 2>/dev/null | sed -n '1p'; }
model_has_user() { grep -Fx "$1" "$FAKE_ADB_DEVICE_DIR/users" >/dev/null 2>&1; }
model_prism_path() { printf '/data/app/~~fixture/%s-%s/base.apk' "$MODEL_PRISM" "$(model_prop "$FAKE_ADB_DEVICE_DIR/pkg-prism" cert)"; }
readonly MODEL_STALE_PATH="/data/app/~~stale/com.yzddmr6.prismspace/base.apk"

model_remove_user() {
  local d="$FAKE_ADB_DEVICE_DIR"
  if [[ -f "$d/owner-lag" ]] && grep -Fx "$1" "$d/owners" >/dev/null 2>&1; then
    printf '%s %s\n' "$1" "$(<"$d/owner-lag")" >> "$d/stale-owners"
  fi
  grep -Fxv "$1" "$d/users" > "$d/users.tmp" || true
  mv "$d/users.tmp" "$d/users"
  grep -Fxv "$1" "$d/owners" > "$d/owners.tmp" || true
  mv "$d/owners.tmp" "$d/owners"
}

model_install() {
  local d="$FAKE_ADB_DEVICE_DIR" command="$1"
  local remote="${command##* }"
  local source
  source="$(model_file "$remote")"
  [[ -f "$source" ]] || { echo "Failure [INSTALL_FAILED_INVALID_URI]"; return 1; }
  if [[ "$(model_prop "$source" package)" == "$MODEL_TEST" ]]; then
    : > "$d/pkg-test"
    echo "Success"
    return 0
  fi
  if [[ "$(model_prop "$source" package)" == "$MODEL_PROBE" ]]; then
    : > "$d/pkg-probe"
    echo "Success"
    return 0
  fi
  local cert
  cert="$(model_prop "$source" cert)"
  if [[ -f "$d/pkg-prism" ]]; then
    [[ " $command " == *" -r "* ]] || { echo "Failure [INSTALL_FAILED_ALREADY_EXISTS]"; return 1; }
    if [[ "$(model_prop "$d/pkg-prism" cert)" != "$cert" ]]; then
      echo "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: Existing package $MODEL_PRISM signatures do not match newer version; ignoring!]"
      return 1
    fi
  fi
  {
    printf 'hash=%s\n' "$(sha256sum "$source" | awk '{print $1}')"
    printf 'cert=%s\n' "$cert"
    printf 'versionCode=%s\n' "$(model_prop "$source" versionCode)"
    printf 'versionName=%s\n' "$(model_prop "$source" versionName)"
    printf 'installer=null\n'
  } > "$d/pkg-prism"
  echo "Success"
}

device_model() {
  local d="$FAKE_ADB_DEVICE_DIR"
  mkdir -p "$d/files"
  touch "$d/users" "$d/owners"
  if [[ "${1:-}" == "push" ]]; then
    cp "$2" "$(model_file "$3")" || return 1
    echo "$3: 1 file pushed"
    return 0
  fi
  [[ "${1:-}" == "shell" ]] || return 99
  shift
  local cmd="$*"
  if [[ "$cmd" =~ ^su\ -c\ \'(.*)\'$ ]]; then
    cmd="${BASH_REMATCH[1]}"
  fi

  local user package
  case "$cmd" in
    "id") echo "uid=0(root) gid=0(root)" ;;
    "am get-current-user") echo "0" ;;
    "pm list users")
      echo "Users:"
      while IFS= read -r user; do printf '\tUserInfo{%s:User%s:0} running\n' "$user" "$user"; done < "$d/users"
      ;;
    "cmd user list -v")
      local index=0
      while IFS= read -r user; do
        local type
        type="$(awk -v id="$user" '$1 == id { print $2; exit }' "$d/user-types" 2>/dev/null)"
        if [[ "$user" == "0" ]]; then
          printf '%s: id=0, user=Owner, type=full.SYSTEM, flags=ADMIN|FULL|PRIMARY (running)\n' "$index"
        elif [[ "${type:-profile.MANAGED}" == profile.* ]]; then
          printf '%s: id=%s, user=Work, type=%s, flags=PROFILE (parentId=0) (running)\n' "$index" "$user" "${type:-profile.MANAGED}"
        else
          printf '%s: id=%s, user=Other, type=%s, flags=FULL (running)\n' "$index" "$user" "$type"
        fi
        index=$((index + 1))
      done < "$d/users"
      ;;
    "dumpsys device_policy | sed -n '1,/^  Admin Services:/p'")
      echo "Current Device Policy Manager state:"
      while IFS= read -r user; do
        printf '  Profile Owner (User %s): \n    admin=ComponentInfo{%s/.Admin}\n    package=%s\n' "$user" "$MODEL_PRISM" "$MODEL_PRISM"
      done < "$d/owners"
      local owner
      while read -r user owner; do
        [[ -n "$user" ]] || continue
        printf '  Profile Owner (User %s): \n    admin=ComponentInfo{%s/.Admin}\n    package=%s\n' "$user" "$owner" "$owner"
      done < <(cat "$d/foreign-owners" 2>/dev/null)
      local left
      : > "$d/stale-owners.tmp"
      while read -r user left; do
        [[ -n "$user" ]] || continue
        ((left > 0)) || continue
        printf '  Profile Owner (User %s): \n    admin=ComponentInfo{%s/.Admin}\n    package=%s\n' "$user" "$MODEL_PRISM" "$MODEL_PRISM"
        printf '%s %s\n' "$user" "$((left - 1))" >> "$d/stale-owners.tmp"
      done < <(cat "$d/stale-owners" 2>/dev/null)
      mv "$d/stale-owners.tmp" "$d/stale-owners"
      echo "  Admin Services:"
      ;;
    "am get-started-user-state "*)
      model_has_user "${cmd##* }" && echo "RUNNING_UNLOCKED" || echo "User is not started"
      ;;
    "pm path --user "*)
      # Like the real pm: nothing printed and exit 1 when the package is absent.
      read -r _ _ _ user package <<<"$cmd"
      model_has_user "$user" || return 1
      if [[ "$package" == "$MODEL_PRISM" && -f "$d/pkg-prism" ]]; then
        if [[ "$user" != "0" && -f "$d/profile-stale" ]]; then
          echo "package:$MODEL_STALE_PATH"
        else
          echo "package:$(model_prism_path)"
        fi
      elif [[ "$package" == "$MODEL_TEST" && -f "$d/pkg-test" ]]; then
        echo "package:/data/app/~~fixture/$MODEL_TEST/base.apk"
      elif [[ "$package" == "$MODEL_PROBE" && "$user" == "0" && -f "$d/pkg-probe" ]]; then
        echo "package:/data/app/~~fixture/$MODEL_PROBE/base.apk"
      else
        return 1
      fi
      ;;
    "sha256sum "*)
      local path="${cmd#sha256sum }"
      if [[ -f "$d/pkg-prism" && "$path" == "$(model_prism_path)" ]]; then
        printf '%s  %s\n' "$(model_prop "$d/pkg-prism" hash)" "$path"
      elif [[ "$path" == "$MODEL_STALE_PATH" ]]; then
        printf '%s  %s\n' "$(<"$d/profile-stale")" "$path"
      elif [[ -f "$(model_file "$path")" ]]; then
        printf '%s  %s\n' "$(sha256sum "$(model_file "$path")" | awk '{print $1}')" "$path"
      else
        echo "sha256sum: $path: No such file or directory" >&2
        return 1
      fi
      ;;
    "rm -f "*) rm -f "$(model_file "${cmd#rm -f }")" ;;
    "test ! -e "*) [[ ! -e "$(model_file "${cmd#test ! -e }")" ]] ;;
    "pm install "*) model_install "$cmd" ;;
    "cmd package install-existing "*) echo "Package installed for user" ;;
    "pm uninstall "*)
      package="${cmd##* }"
      if [[ "$package" == "$MODEL_TEST" ]]; then
        rm -f "$d/pkg-test"
        echo "Success"
      elif [[ ! -f "$d/pkg-prism" ]]; then
        echo "Failure [DELETE_FAILED_INTERNAL_ERROR]"
        return 1
      elif [[ -s "$d/owners" ]]; then
        echo "Failure [DELETE_FAILED_DEVICE_POLICY_MANAGER]"
        return 1
      elif awk '$2 > 0 { found = 1 } END { exit !found }' "$d/stale-owners" 2>/dev/null ||
           [[ -f "$d/uninstall-fails" ]]; then
        echo "Failure [DELETE_FAILED_INTERNAL_ERROR]"
        return 1
      else
        rm -f "$d/pkg-prism"
        echo "Success"
      fi
      ;;
    "pm remove-user "*)
      model_remove_user "${cmd##* }"
      echo "Success: removed user"
      ;;
    "settings get global verifier_verify_adb_installs") cat "$d/verifier" 2>/dev/null || echo "null" ;;
    "settings put global verifier_verify_adb_installs "*) printf '%s\n' "${cmd##* }" > "$d/verifier" ;;
    "settings delete global verifier_verify_adb_installs") rm -f "$d/verifier" ;;
    "getprop fw.max_users") cat "$d/max-users" 2>/dev/null || echo "" ;;
    "setprop fw.max_users "*) printf '%s\n' "${cmd#setprop fw.max_users }" | tr -d '"' > "$d/max-users" ;;
    "am instrument "*"createProfileThroughProductionPath"*)
      if [[ -f "$d/root-denied" ]]; then
        # A fresh install has a new uid that the root manager has not granted (KernelSU).
        printf '1) createProfileThroughProductionPath(com.yzddmr6.prismspace.device.ProfileLifecycleDriverTest)\n'
        printf 'java.lang.AssertionError: Root channel resolution returned Unavailable(reason=RootDenied)\n\nFAILURES!!!\nTests run: 1,  Failures: 1\n'
        return 0
      fi
      local next
      next="$(cat "$d/next-user" 2>/dev/null || echo 11)"
      echo "$next" >> "$d/users"
      echo "$next" >> "$d/owners"
      echo $((next + 1)) > "$d/next-user"
      printf 'INSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\n'
      ;;
    "am instrument "*"deleteCurrentProfileThroughProductionPath"*)
      read -r _ _ user _ <<<"${cmd#am }"
      model_remove_user "$user"
      printf 'INSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\n'
      ;;
    "dumpsys package $MODEL_PRISM")
      [[ -f "$d/pkg-prism" ]] || { echo "Unable to find package: $MODEL_PRISM"; return 0; }
      printf 'Packages:\n  Package [%s] (fixture):\n' "$MODEL_PRISM"
      printf '    versionCode=%s minSdk=24 targetSdk=36\n' "$(model_prop "$d/pkg-prism" versionCode)"
      printf '    versionName=%s\n' "$(model_prop "$d/pkg-prism" versionName)"
      printf '    installerPackageName=%s\n' "$(model_prop "$d/pkg-prism" installer)"
      ;;
    *) return 99 ;;
  esac
}
