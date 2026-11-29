#!/usr/bin/env bash
# Verify that a release R8 mapping keeps every named PrismSpace class under its
# original name: not renamed and not merged into another class.
#
# Usage: scripts/check-release-mapping.sh <path/to/mapping.txt>
#        scripts/check-release-mapping.sh --self-test
#
# Exits non-zero when:
#   1. the mapping file is missing or empty;
#   2. BridgeExecutionException is not mapped to itself;
#   3. RENAMED: a non-synthetic com.yzddmr6.prismspace.* class maps to a different
#      real class name;
#   4. MERGED: a non-synthetic com.yzddmr6.prismspace.* class maps to
#      R8$$REMOVED$$CLASS$$* while one of its methods still runs non-inlined
#      inside another class.
# Compiler-synthesized classes ($$ExternalSynthetic, $$Lambda, $r8$) are exempt.
#
# How "merged" is told apart from "shrunk / only inlined" (measured on R8 8.3.37
# mappings: the pre-keepnames baseline had 815 removed PrismSpace classes, the
# -keepnames build has 6, all absent from the dex):
#
#   A removed class never has member lines in its own section. Its methods only
#   appear as qualified frames ("<ret> <owner>.<method>(<args>)") under other
#   classes. Each residual position is a group of consecutive member lines with
#   the same minified range and residual name. The innermost frame comes first and
#   carries an original range ":a:b" (or none); each enclosing caller frame
#   follows with a single original line ":N" (R8 retrace format, innermost first).
#   The last frame of a group is the method that actually exists in the dex.
#   A method marked "# {"id":"com.android.tools.r8.synthesized"}" is code R8
#   created; retrace drops its frames. The marker is written once, below the
#   first mapping line of that residual method, but applies to every line of
#   it. So when the outermost frame belongs to a synthesized method (e.g. the
#   invoke dispatcher R8 builds when it merges lambda classes horizontally),
#   the frame below it is the effective outermost one.
#
#   MERGED  <=> some group's effective outermost frame is owned by the removed
#               class: its method body was moved into another class (baseline:
#               ProfileBridgeOperationKt.runProfileBridgeOperation residing in
#               kotlin.LazyKt__LazyKt).
#   SHRUNK  <=> the removed class's frames only occur as inner frames: Kotlin
#               `inline` functions or R8-inlined callees (final build: e.g.
#               DiagnosticsCommandsKt.requireDiagnosticsParcelable inside
#               decodeResult). Not a violation.
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

self_test() {
    local fixtures="$script_dir/testdata/release-mapping"
    local failed=0 name expected needle code output
    # <fixture> <pass|fail> <text the output must contain>
    while read -r name expected needle; do
        set +e
        output="$("${BASH_SOURCE[0]}" "$fixtures/$name" 2>&1)"
        code=$?
        set -e
        if { { [ "$expected" = pass ] && [ "$code" -eq 0 ]; } ||
             { [ "$expected" = fail ] && [ "$code" -ne 0 ]; }; } &&
           [[ "$output" == *"$needle"* ]]; then
            echo "self-test: $name: $expected: ok"
        else
            echo "self-test: $name: expected $expected with '$needle', got exit $code: FAILED"
            printf '%s\n' "$output" | sed 's/^/    /'
            failed=1
        fi
    done <<'EOF'
clean.txt pass OK, 1 PrismSpace classes keep their original names (0 removed
inline-only.txt pass (1 removed only by shrinking or inlining)
merged.txt fail merged: com.yzddmr6.prismspace.prism.service.ProfileBridgeOperationKt -> R8$$REMOVED$$CLASS$$2466:
merged-lambda.txt fail merged: com.yzddmr6.prismspace.controller.PrismAppClones$request$sheet$1 -> R8$$REMOVED$$CLASS$$1900:
renamed.txt fail renamed: com.yzddmr6.prismspace.bridge.BridgeDispatcher -> com.yzddmr6.prismspace.a.b:
missing-anchor.txt fail missing identity mapping line
empty.txt fail mapping file missing or empty
does-not-exist.txt fail mapping file missing or empty
EOF
    if [ "$failed" -eq 0 ]; then echo "self-test: all fixtures behave as expected"; fi
    return "$failed"
}

if [ "$#" -eq 1 ] && [ "$1" = "--self-test" ]; then
    self_test
    exit $?
fi

if [ "$#" -ne 1 ]; then
    echo "usage: $0 <mapping.txt> | --self-test" >&2
    exit 2
fi

mapping="$1"
if [ ! -s "$mapping" ]; then
    echo "check-release-mapping: mapping file missing or empty: $mapping" >&2
    exit 1
fi

anchor='com.yzddmr6.prismspace.bridge.BridgeExecutionException -> com.yzddmr6.prismspace.bridge.BridgeExecutionException:'

# Pass 1 collects class lines; pass 2 finds effective outermost frames.
result="$(awk '
    function is_app_named(c) {
        return index(c, "com.yzddmr6.prismspace.") == 1 &&
            c !~ /\$\$ExternalSynthetic/ && c !~ /\$\$Lambda/ && c !~ /\$r8\$/
    }
    # Only groups whose two outermost frames could involve a removed class are kept;
    # whether the outermost frame is synthesized is resolved in END, because the
    # marker may appear under a later line than the group.
    function close_group() {
        if (g_size > 0) {
            last = g_owner[g_size]
            prev = g_size >= 2 ? g_owner[g_size - 1] : ""
            if ((last in removed) || (prev in removed)) {
                groups++
                grp_key[groups] = g_key; grp_last[groups] = last; grp_prev[groups] = prev
            }
        }
        g_size = 0
    }
    FNR == NR {
        if ($0 ~ /^[^ \t#]/ && $0 ~ / -> .*:$/) {
            split($0, parts, " -> ")
            orig = parts[1]
            target = substr(parts[2], 1, length(parts[2]) - 1)
            if (!is_app_named(orig)) next
            checked++
            line_of[orig] = $0
            order[checked] = orig
            if (target ~ /^R8\$\$REMOVED\$\$CLASS/) removed[orig] = 1
            else if (orig != target) renamed[orig] = 1
        }
        next
    }
    /^[^ \t#]/ { close_group(); section = $0; sub(/ -> .*/, "", section); last_key = ""; next }
    /^#/ { next }
    /^[ \t]+#/ {
        # Marker comments stack directly below the member line they describe.
        if ($0 ~ /"com\.android\.tools\.r8\.synthesized"/ && last_key != "") synth[last_key] = 1
        next
    }
    {
        line = $0
        sub(/^[ \t]+/, "", line)
        arrow = index(line, " -> ")
        if (arrow == 0) next
        residual = substr(line, arrow + 4)
        lhs = substr(line, 1, arrow - 1)
        range = ""
        if (match(lhs, /^[0-9]+(:[0-9]+)?:/)) { range = substr(lhs, 1, RLENGTH); lhs = substr(lhs, RLENGTH + 1) }
        paren = index(lhs, "(")
        if (paren == 0) { close_group(); last_key = ""; next }     # field mapping
        head = substr(lhs, 1, paren - 1)
        n = split(head, words, " ")
        name = words[n]
        owner = section
        for (i = length(name); i > 0; i--) if (substr(name, i, 1) == ".") { owner = substr(name, 1, i - 1); break }
        # Identity of an own (unqualified) residual method: section, signature
        # without original line numbers, residual name.
        sig = lhs
        sub(/\)(:[0-9]+)+$/, ")", sig)
        last_key = (owner == section) ? section "|" sig "|" residual : ""
        caller_frame = (lhs ~ /\):[0-9]+$/)
        if (!(range != "" && g_size > 0 && range == g_range && residual == g_residual && caller_frame)) {
            close_group()
        }
        g_size++
        g_owner[g_size] = owner
        g_key = last_key
        g_range = range; g_residual = residual
        if (range == "") close_group()
    }
    END {
        close_group()
        for (k = 1; k <= groups; k++) {
            eff = (grp_key[k] != "" && (grp_key[k] in synth)) ? grp_prev[k] : grp_last[k]
            if (eff in removed) merged[eff] = 1
        }
        for (i = 1; i <= checked; i++) {
            c = order[i]
            if (c in renamed) { violations++; if (violations <= 20) print "VIOLATION renamed: " line_of[c] }
            else if (c in merged) { violations++; if (violations <= 20) print "VIOLATION merged: " line_of[c] }
            else if (c in removed) shrunk++
        }
        printf "CHECKED %d\nSHRUNK %d\nVIOLATIONS %d\n", checked, shrunk, violations
    }
' "$mapping" "$mapping")"

checked="$(printf '%s\n' "$result" | sed -n 's/^CHECKED //p')"
shrunk="$(printf '%s\n' "$result" | sed -n 's/^SHRUNK //p')"
violations="$(printf '%s\n' "$result" | sed -n 's/^VIOLATIONS //p')"
failed=0

if ! grep -qxF "$anchor" "$mapping"; then
    echo "check-release-mapping: missing identity mapping line:"
    echo "  $anchor"
    failed=1
fi

if [ "$violations" -gt 0 ]; then
    echo "check-release-mapping: $violations PrismSpace class(es) renamed or merged by R8 (showing up to 20):"
    printf '%s\n' "$result" | sed -n 's/^VIOLATION /  /p'
    echo "check-release-mapping: total violations: $violations"
    failed=1
fi

if [ "$failed" -ne 0 ]; then
    exit 1
fi

echo "check-release-mapping: OK, $checked PrismSpace classes keep their original names" \
    "($shrunk removed only by shrinking or inlining)"
