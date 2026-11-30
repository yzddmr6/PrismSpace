#!/usr/bin/env bash

if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then
  echo "ui.sh must be sourced by a device-test scenario" >&2
  exit 2
fi

# UI-driving primitives for user-layer scenarios. Sourced after common.sh.
#
# Selectors are "kind=value" strings:
#   text=V    node text equals V          text~=V   node text contains V
#   desc=V    content-desc equals V       desc~=V   content-desc contains V
#   id=V      resource-id equals V
# optionally prefixed by last: (last match), checked: or unchecked: (checkable state).
# Taps are always derived from the matched node's bounds; there are no coordinates here.
# Every wait is bounded. On timeout the hierarchy XML and a screenshot are saved and the
# step fails with the texts that were on screen. The only sleeps are short settle delays
# after an input event.
#
# Labels are data: a scenario loads one table (ui_labels_load) and refers to labels by key.
# Table rows, "|"-separated, blank lines and "#" comments ignored:
#   key | app | <string resource name>              value read from values-zh at run time
#   key | app~ | <string resource name>             longest literal fragment of a format string
#   key | rom | <literal> | <where it was observed>  ROM string, pinned

readonly UI_REMOTE_XML="/data/local/tmp/prismspace-ui-window.xml"
readonly UI_SETTLE_SECONDS="${UI_SETTLE_SECONDS:-0.6}"

UI_EVIDENCE_DIR="${UI_EVIDENCE_DIR:-${PRISM_DEVICE_SCENARIO_DIR:-}}"
UI_SEQ=0
UI_LAST_XML=""
UI_MATCH_INDEX=-1
UI_FAIL_REASON=""
UI_FAIL_MESSAGE=""
# Selectors that, when on screen during any wait, fail the step at once with the paired
# reason code (for example an anti-automation captcha the suite must not try to solve).
declare -ga UI_BLOCKER_SPECS=()
declare -ga UI_BLOCKER_REASONS=()
declare -gA UI_LABELS=()
declare -gA UI_LABEL_SOURCES=()

# --- Labels -------------------------------------------------------------------------------

ui_xml_unescape() {
  sed -e 's/&#10;/ /g' -e 's/&quot;/"/g' -e "s/&apos;/'/g" -e 's/&lt;/</g' -e 's/&gt;/>/g' -e 's/&amp;/\&/g'
}

# Prints the values-zh value of an Android string resource from the checked-out source.
ui_resource_string() {
  local repository_root="$1" name="$2"
  local -a files=()
  local file
  for file in "$repository_root"/*/src/main/res/values-zh/*.xml; do
    [[ -f "$file" ]] && files+=("$file")
  done
  ((${#files[@]} > 0)) || { echo "No values-zh resources under $repository_root" >&2; return 1; }
  local value
  value="$(sed -n "s|^[[:space:]]*<string name=\"$name\"[^>]*>\(.*\)</string>[[:space:]]*\$|\1|p" "${files[@]}" | sed -n '1p')"
  [[ -n "$value" ]] || { echo "String resource $name not found in values-zh" >&2; return 1; }
  printf '%s' "$value" | sed -e "s/\\\\'/'/g" -e 's/\\"/"/g' -e 's/\\n/ /g' | ui_xml_unescape
}

# Longest literal run of a format string such as "「%1$s」已安装" -> "」已安装".
ui_format_fragment() {
  printf '%s' "$1" | awk '{
    n = split($0, parts, /%([0-9]+\$)?[-#+ 0,(]*[0-9]*(\.[0-9]+)?[a-zA-Z]/)
    best = ""
    for (i = 1; i <= n; i++) if (length(parts[i]) > length(best)) best = parts[i]
    printf "%s", best
  }'
}

ui_trim() {
  local value="$1"
  value="${value#"${value%%[![:space:]]*}"}"
  value="${value%"${value##*[![:space:]]}"}"
  printf '%s' "$value"
}

ui_labels_load() {
  local table="$1" repository_root="$2"
  local line key kind ref note value
  while IFS= read -r line || [[ -n "$line" ]]; do
    [[ "$line" =~ ^[[:space:]]*(#|$) ]] && continue
    IFS='|' read -r key kind ref note <<< "$line"
    key="$(ui_trim "$key")"; kind="$(ui_trim "$kind")"; ref="$(ui_trim "$ref")"; note="$(ui_trim "${note:-}")"
    [[ "$key" =~ ^[a-z0-9_]+$ && -n "$ref" ]] || { echo "Malformed label row: $line" >&2; return 1; }
    case "$kind" in
      app)
        value="$(ui_resource_string "$repository_root" "$ref")" || return 1
        [[ "$value" != *%* ]] || { echo "Label $key: $ref is a format string; use app~" >&2; return 1; }
        UI_LABEL_SOURCES["$key"]="resource:$ref"
        ;;
      app~)
        value="$(ui_resource_string "$repository_root" "$ref")" || return 1
        value="$(ui_format_fragment "$value")"
        UI_LABEL_SOURCES["$key"]="resource-fragment:$ref"
        ;;
      rom)
        value="$ref"
        UI_LABEL_SOURCES["$key"]="rom:${note:-unspecified}"
        ;;
      *) echo "Unknown label kind for $key: $kind" >&2; return 1 ;;
    esac
    [[ -n "$value" ]] || { echo "Label $key resolved to an empty string" >&2; return 1; }
    UI_LABELS["$key"]="$value"
  done <<< "$table"
}

ui_label() {
  local key="$1"
  [[ -n "${UI_LABELS[$key]+set}" ]] || { echo "Unknown UI label: $key" >&2; return 1; }
  printf '%s' "${UI_LABELS[$key]}"
}

# Writes the resolved table (key, value, source) for the evidence directory.
ui_labels_write() {
  local output="$1" key
  for key in $(printf '%s\n' "${!UI_LABELS[@]}" | sort); do
    printf '%s\t%s\t%s\n' "$key" "${UI_LABELS[$key]}" "${UI_LABEL_SOURCES[$key]}"
  done > "$output"
}

# --- Hierarchy parsing (pure) -------------------------------------------------------------

# Prints one TSV row per node: text, resource-id, content-desc, package, x1, y1, x2, y2,
# clickable, enabled, checked, scrollable, window layer (0 for a single-window dump).
# Entities are decoded; newlines become spaces.
ui_nodes() {
  local xml="$1"
  awk '
    function attr(s, name,   m) {
      if (match(s, " " name "=\"[^\"]*\"")) return substr(s, RSTART + length(name) + 3, RLENGTH - length(name) - 4)
      return ""
    }
    function decode(s) {
      gsub(/&#10;|&#13;|\t/, " ", s); gsub(/&quot;/, "\"", s); gsub(/&apos;/, "\047", s)
      gsub(/&lt;/, "<", s); gsub(/&gt;/, ">", s); gsub(/&amp;/, "\\&", s)
      return s
    }
    { buffer = buffer $0 " " }
    END {
      n = split(buffer, chunks, /<node /)
      layer = 0
      for (i = 1; i <= n; i++) {
        c = chunks[i]
        if (i >= 2 && !ime) {
          b = attr(c, "bounds")
          if (match(b, /^\[-?[0-9]+,-?[0-9]+\]\[-?[0-9]+,-?[0-9]+\]$/)) {
            gsub(/[\[\]]/, " ", b); gsub(/,/, " ", b)
            split(b, xy, " ")
            printf "%s\t%s\t%s\t%s\t%d\t%d\t%d\t%d\t%s\t%s\t%s\t%s\t%d\n", decode(attr(c, "text")), attr(c, "resource-id"),
              decode(attr(c, "content-desc")), attr(c, "package"), xy[1], xy[2], xy[3], xy[4],
              attr(c, "clickable"), attr(c, "enabled"), attr(c, "checked"), attr(c, "scrollable"), layer
          }
        }
        # A multi-window dump announces each window before its first node. Keyboard
        # windows are skipped: their keys are never a target and could shadow a label.
        if (match(c, /<window [^>]*>/)) {
          w = substr(c, RSTART, RLENGTH)
          layer = (match(w, / layer="-?[0-9]+"/) ? substr(w, RSTART + 8, RLENGTH - 9) + 0 : 0)
          ime = index(w, "type=\"TYPE_INPUT_METHOD\"") > 0
        }
      }
    }
  ' "$xml"
}

ui_spec_valid() {
  [[ "$1" =~ ^(last:|checked:|unchecked:)?(text|text~|desc|desc~|id)=.+$ ]]
}

# Prints "x1 y1 x2 y2" of the first visible (non-empty area) node matching the selector,
# searching the topmost window that has a match (a sheet or dialog window above an
# activity wins over the activity).
# Optional prefixes: "last:" takes the last match in document order (Compose exposes no
# ids, so a bottom navigation label is the last node with that text); "checked:" and
# "unchecked:" only match nodes whose checked attribute is true / false.
ui_find_bounds() {
  local xml="$1" spec="$2" which=first checked=""
  ui_spec_valid "$spec" || { echo "Invalid selector: $spec" >&2; return 2; }
  case "$spec" in
    last:*) which=last; spec="${spec#last:}" ;;
    checked:*) checked=true; spec="${spec#checked:}" ;;
    unchecked:*) checked=false; spec="${spec#unchecked:}" ;;
  esac
  local kind="${spec%%=*}" value="${spec#*=}"
  ui_nodes "$xml" | UI_KIND="$kind" UI_VALUE="$value" UI_WHICH="$which" UI_CHECKED="$checked" awk -F '\t' '
    BEGIN { kind = ENVIRON["UI_KIND"]; value = ENVIRON["UI_VALUE"]; which = ENVIRON["UI_WHICH"]; checked = ENVIRON["UI_CHECKED"] }
    # No early exit: the producer must not die of SIGPIPE under pipefail.
    $7 <= $5 || $8 <= $6 { next }
    checked != "" && $11 != checked { next }
    (kind == "text" && $1 == value) || (kind == "text~" && index($1, value)) ||
    (kind == "desc" && $3 == value) || (kind == "desc~" && index($3, value)) ||
    (kind == "id" && $2 == value) {
      # The topmost window with a match wins; within it, the first (or last) match.
      if (match_bounds == "" || $13 > best || ($13 == best && which == "last")) {
        match_bounds = $5 " " $6 " " $7 " " $8
        best = $13
      }
    }
    END { if (match_bounds == "") exit 1; print match_bounds }
  '
}

ui_has() {
  ui_find_bounds "$1" "$2" >/dev/null
}

# Prints "x y", the center of the first node matching the selector.
ui_find_center() {
  local bounds x1 y1 x2 y2
  bounds="$(ui_find_bounds "$1" "$2")" || return
  read -r x1 y1 x2 y2 <<< "$bounds"
  printf '%s %s\n' $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
}

# Prints "x1 y1 x2 y2" of the largest scrollable node.
ui_scrollable_bounds() {
  ui_nodes "$1" | awk -F '\t' '
    $12 == "true" && ($7 - $5) * ($8 - $6) > best { best = ($7 - $5) * ($8 - $6); b = $5 " " $6 " " $7 " " $8 }
    END { if (b == "") exit 1; print b }
  '
}

# Prints the distinct non-empty texts and content-descs on screen, joined by " | ".
ui_visible_texts() {
  ui_nodes "$1" | awk -F '\t' '
    { for (f = 1; f <= 3; f += 2) if ($f != "" && !seen[$f]++) out = out (out == "" ? "" : " | ") $f }
    END { print out }
  '
}

# Prints the index of the first of the given selectors present in the XML.
ui_first_present() {
  local xml="$1"
  shift
  local index=0 spec
  for spec in "$@"; do
    if ui_has "$xml" "$spec"; then
      printf '%s\n' "$index"
      return 0
    fi
    index=$((index + 1))
  done
  return 1
}

# --- Device primitives --------------------------------------------------------------------

# Sets UI_NEXT_PATH to the next numbered evidence file (not via command substitution, so
# the sequence survives).
ui_next_evidence() {
  local name="$1" suffix="$2"
  UI_SEQ=$((UI_SEQ + 1))
  printf -v UI_NEXT_PATH '%s/%03d-%s.%s' "$UI_EVIDENCE_DIR" "$UI_SEQ" "$name" "$suffix"
}

# Dumps the current window hierarchy of the default display (all users' windows on it)
# into the given host path.
# On failure UI_DUMP_ERROR holds what the tool printed (for example "null root node returned by
# UiTestAutomationBridge").
UI_DUMP_ERROR=""
ui_dump_to() {
  local output="$1" raw marker="<!--prism-ui-dump-->"
  UI_DUMP_ERROR=""
  raw="$(device_adb shell "uiautomator dump --windows $UI_REMOTE_XML 2>&1; echo '$marker'; cat $UI_REMOTE_XML 2>/dev/null; rm -f $UI_REMOTE_XML" \
    | tr -d '\r')" || { UI_DUMP_ERROR="adb shell failed"; return 1; }
  if [[ "$raw" == *"$marker"* ]]; then
    printf '%s\n' "${raw#*"$marker"}" > "$output"
    UI_DUMP_ERROR="${raw%%"$marker"*}"
  else
    printf '%s\n' "$raw" > "$output"
    UI_DUMP_ERROR="$raw"
  fi
  grep -F '<hierarchy' "$output" >/dev/null 2>&1
}

# Evidence of the current screen, never a verdict: "<name>-screen.png" and "<name>-window.xml" in
# UI_EVIDENCE_DIR. A hierarchy the tool cannot capture is recorded as "<name>-hierarchy-error.txt"
# (the tool's own output) and reported on stdout as "hierarchy not captured"; that alone does not
# fail the caller. Fails only when not even the screenshot could be taken.
ui_capture_evidence() {
  local name="$1" dir="${UI_EVIDENCE_DIR:?UI_EVIDENCE_DIR is required}"
  device_adb exec-out screencap -p > "$dir/$name-screen.png" 2>/dev/null
  if ! ui_dump_to "$dir/$name-window.xml"; then
    printf '%s\n' "${UI_DUMP_ERROR:-<no output>}" > "$dir/$name-hierarchy-error.txt"
    rm -f "$dir/$name-window.xml"
    echo "hierarchy not captured: $name: $(tr '\n' ' ' < "$dir/$name-hierarchy-error.txt" | cut -c1-200)"
  fi
  [[ -s "$dir/$name-screen.png" ]] || { echo "screenshot not captured: $name" >&2; return 1; }
}

ui_dump() {
  local name="$1" output
  ui_next_evidence "$name" xml
  output="$UI_NEXT_PATH"
  ui_dump_to "$output" || { echo "uiautomator dump failed for $name" >&2; return 1; }
  UI_LAST_XML="$output"
}

ui_screenshot() {
  local name="$1" output
  ui_next_evidence "$name" png
  output="$UI_NEXT_PATH"
  device_adb exec-out screencap -p > "$output" 2>/dev/null || return 1
  [[ -s "$output" ]]
}

# Prints "<user> <package> <activity>" of the top resumed activity.
ui_focus() {
  device_adb shell dumpsys activity activities | tr -d '\r' | awk '
    done { next }
    /topResumedActivity=|mResumedActivity:/ {
      for (i = 1; i <= NF; i++) if ($i ~ /^u[0-9]+$/) { user = substr($i, 2); component = $(i + 1); break }
      if (component != "") {
        split(component, part, "/")
        activity = part[2]
        if (activity ~ /^\./) activity = part[1] activity
        print user, part[1], activity
        done = 1
      }
    }
  '
}

ui_key() {
  case "$1" in
    BACK|HOME|WAKEUP|ENTER) device_adb shell input keyevent "KEYCODE_$1" >/dev/null ;;
    *) echo "Unsupported key: $1" >&2; return 2 ;;
  esac
  sleep "$UI_SETTLE_SECONDS"
}

ui_tap_point() {
  device_adb shell input tap "$1" "$2" >/dev/null || return
  sleep "$UI_SETTLE_SECONDS"
}

# Types ASCII text into the focused field.
ui_type() {
  [[ "$1" =~ ^[A-Za-z0-9._-]+$ ]] || { echo "ui_type accepts plain ASCII words only: $1" >&2; return 2; }
  device_adb shell input text "$1" >/dev/null || return
  sleep "$UI_SETTLE_SECONDS"
}

# Saves the hierarchy and a screenshot named after the failure, and prints a message with
# the texts that were on screen and the focused activity.
ui_fail_with_evidence() {
  local name="$1" message="$2" reason="${3:-ui_timeout}"
  local xml="${UI_LAST_XML:-}"
  local saved
  ui_next_evidence "$name-FAILED" xml
  saved="$UI_NEXT_PATH"
  if ui_dump_to "$saved"; then
    xml="$saved"
  elif [[ -n "$xml" && -f "$xml" ]]; then
    cp "$xml" "$saved"
    xml="$saved"
  fi
  ui_screenshot "$name-FAILED" || true
  UI_FAIL_REASON="$reason"
  local on_screen="(no hierarchy)"
  [[ -n "$xml" && -f "$xml" ]] && on_screen="$(ui_visible_texts "$xml")"
  UI_FAIL_MESSAGE="$message"
  echo "reason=$reason step=$name: $message; focus=[$(ui_focus 2>/dev/null)]; on screen: [$on_screen]" >&2
  return 1
}

ui_check_blockers() {
  local xml="$1" name="$2" index
  ((${#UI_BLOCKER_SPECS[@]} > 0)) || return 0
  index="$(ui_first_present "$xml" "${UI_BLOCKER_SPECS[@]}")" || return 0
  UI_LAST_XML="$xml"
  ui_fail_with_evidence "$name" "blocking screen ${UI_BLOCKER_SPECS[index]}" "${UI_BLOCKER_REASONS[index]}"
}

# Waits until one of the selectors is on screen; sets UI_MATCH_INDEX and UI_LAST_XML.
#   ui_wait_any <timeout-seconds> <name> <selector>...
ui_wait_any() {
  local timeout_seconds="$1" name="$2"
  shift 2
  local spec
  for spec in "$@"; do ui_spec_valid "$spec" || { echo "Invalid selector: $spec" >&2; return 2; }; done
  local deadline=$((SECONDS + timeout_seconds))
  local current="$UI_EVIDENCE_DIR/.current-window.xml"
  while true; do
    if ui_dump_to "$current"; then
      ui_check_blockers "$current" "$name" || return 1
      if UI_MATCH_INDEX="$(ui_first_present "$current" "$@")"; then
        ui_next_evidence "$name" xml
        UI_LAST_XML="$UI_NEXT_PATH"
        mv "$current" "$UI_LAST_XML"
        return 0
      fi
      UI_LAST_XML="$current"
    fi
    ((SECONDS < deadline)) || break
  done
  ui_fail_with_evidence "$name" "none of [$*] appeared within ${timeout_seconds}s"
}

ui_wait_for() {
  local timeout_seconds="$1" spec="$2" name="${3:-wait}"
  ui_wait_any "$timeout_seconds" "$name" "$spec"
}

# Waits until the selector is no longer on screen.
ui_wait_gone() {
  local timeout_seconds="$1" spec="$2" name="${3:-wait-gone}"
  ui_spec_valid "$spec" || { echo "Invalid selector: $spec" >&2; return 2; }
  local deadline=$((SECONDS + timeout_seconds))
  local current="$UI_EVIDENCE_DIR/.current-window.xml"
  while true; do
    if ui_dump_to "$current"; then
      ui_check_blockers "$current" "$name" || return 1
      if ! ui_has "$current" "$spec"; then
        ui_next_evidence "$name" xml
        UI_LAST_XML="$UI_NEXT_PATH"
        mv "$current" "$UI_LAST_XML"
        return 0
      fi
      UI_LAST_XML="$current"
    fi
    ((SECONDS < deadline)) || break
  done
  ui_fail_with_evidence "$name" "$spec was still on screen after ${timeout_seconds}s"
}

# Waits for the selector, then taps the center of its bounds.
ui_tap() {
  local timeout_seconds="$1" spec="$2" name="${3:-tap}"
  ui_wait_for "$timeout_seconds" "$spec" "$name" || return
  local center
  center="$(ui_find_center "$UI_LAST_XML" "$spec")" || return
  ui_tap_point $center
}

# Scrolls the largest scrollable container forward (content moves up) until the selector is
# on screen, then taps it. Bounded by timeout-seconds; the swipe is derived from the
# container's bounds.
ui_scroll_to_and_tap() {
  local timeout_seconds="$1" spec="$2" name="${3:-scroll-tap}"
  ui_spec_valid "$spec" || { echo "Invalid selector: $spec" >&2; return 2; }
  local deadline=$((SECONDS + timeout_seconds))
  local current="$UI_EVIDENCE_DIR/.current-window.xml" bounds x1 y1 x2 y2 center previous=""
  while true; do
    if ui_dump_to "$current"; then
      ui_check_blockers "$current" "$name" || return 1
      UI_LAST_XML="$current"
      if center="$(ui_find_center "$current" "$spec")"; then
        # Tap only once two consecutive dumps agree on the position (the list has stopped).
        if [[ "$center" == "$previous" ]]; then
          ui_next_evidence "$name" xml
          UI_LAST_XML="$UI_NEXT_PATH"
          mv "$current" "$UI_LAST_XML"
          ui_tap_point $center
          return
        fi
        previous="$center"
      elif bounds="$(ui_scrollable_bounds "$current")"; then
        previous=""
        read -r x1 y1 x2 y2 <<< "$bounds"
        device_adb shell input swipe $(((x1 + x2) / 2)) $((y1 + (y2 - y1) * 3 / 4)) \
          $(((x1 + x2) / 2)) $((y1 + (y2 - y1) / 4)) 600 >/dev/null
        sleep "$UI_SETTLE_SECONDS"
      fi
    fi
    ((SECONDS < deadline)) || break
  done
  ui_fail_with_evidence "$name" "$spec not found while scrolling for ${timeout_seconds}s"
}

# One dump; taps the first of the selectors that is present and sets UI_MATCH_INDEX.
# Returns 1 (without failing the step) when none is present, 2 on a blocking screen.
# For optional system prompts.
ui_tap_if_present() {
  local name="$1"
  shift
  local current="$UI_EVIDENCE_DIR/.current-window.xml" index center
  UI_MATCH_INDEX=-1
  ui_dump_to "$current" || return 1
  ui_check_blockers "$current" "$name" || return 2
  index="$(ui_first_present "$current" "$@")" || return 1
  ui_next_evidence "$name-prompt" xml
  UI_LAST_XML="$UI_NEXT_PATH"
  mv "$current" "$UI_LAST_XML"
  center="$(ui_find_center "$UI_LAST_XML" "${@:index+1:1}")" || return 1
  ui_tap_point $center || return 1
  UI_MATCH_INDEX="$index"
}

# Splits a drive rule "WHEN -> ACTION" (or just "WHEN", meaning tap WHEN) and prints the
# action: a selector to tap, or "key:BACK".
ui_rule_when() { local rule="$1"; printf '%s' "${rule%% -> *}"; }
ui_rule_action() {
  local rule="$1"
  if [[ "$rule" == *" -> "* ]]; then printf '%s' "${rule#* -> }"; else printf '%s' "$rule"; fi
}

# Drives a sequence of known screens until the condition holds. Each pass takes one dump,
# calls "<condition-command> <xml-path>" and, when it fails, applies the first rule whose
# WHEN selector is on screen. Every applied rule is recorded in prompts.log. Bounded by
# timeout-seconds; an unknown screen that never resolves fails with evidence.
#   ui_drive_until <timeout-seconds> <name> <condition-command> <rule>...
ui_drive_until() {
  local timeout_seconds="$1" name="$2" condition="$3"
  shift 3
  local rule
  for rule in "$@"; do
    ui_spec_valid "$(ui_rule_when "$rule")" || { echo "Invalid rule: $rule" >&2; return 2; }
  done
  local deadline=$((SECONDS + timeout_seconds))
  local current="$UI_EVIDENCE_DIR/.current-window.xml" action center
  while true; do
    if ui_dump_to "$current"; then
      ui_check_blockers "$current" "$name" || return 1
      UI_LAST_XML="$current"
      if "$condition" "$current"; then
        ui_next_evidence "$name" xml
        UI_LAST_XML="$UI_NEXT_PATH"
        mv "$current" "$UI_LAST_XML"
        return 0
      fi
      for rule in "$@"; do
        ui_has "$current" "$(ui_rule_when "$rule")" || continue
        ui_next_evidence "$name-prompt" xml
        UI_LAST_XML="$UI_NEXT_PATH"
        mv "$current" "$UI_LAST_XML"
        action="$(ui_rule_action "$rule")"
        printf '%s\t%s\t%s\n' "$(date -u +%H:%M:%S)" "$name" "$rule" >> "$UI_EVIDENCE_DIR/prompts.log"
        if [[ "$action" == key:* ]]; then
          ui_key "${action#key:}" || return 1
        elif center="$(ui_find_center "$UI_LAST_XML" "$action")"; then
          ui_tap_point $center || return 1
        fi
        break
      done
    fi
    ((SECONDS < deadline)) || break
  done
  ui_fail_with_evidence "$name" "condition '$condition' not reached within ${timeout_seconds}s"
}
