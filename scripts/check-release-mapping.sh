#!/usr/bin/env bash
# Verify that a release R8 mapping keeps every named PrismSpace class under its
# original name (not renamed, not merged into another class).
#
# Usage: scripts/check-release-mapping.sh <path/to/mapping.txt>
#
# Exits non-zero when:
#   - the mapping file is missing or empty;
#   - BridgeExecutionException is not mapped to itself;
#   - any non-synthetic com.yzddmr6.prismspace.* class maps to a different name
#     (including R8$$REMOVED$$CLASS$$*).
# Compiler-synthesized classes ($$ExternalSynthetic, $$Lambda, $r8$) are exempt.
set -euo pipefail

if [ "$#" -ne 1 ]; then
    echo "usage: $0 <mapping.txt>" >&2
    exit 2
fi

mapping="$1"
if [ ! -s "$mapping" ]; then
    echo "check-release-mapping: mapping file missing or empty: $mapping" >&2
    exit 1
fi

anchor='com.yzddmr6.prismspace.bridge.BridgeExecutionException -> com.yzddmr6.prismspace.bridge.BridgeExecutionException:'

# Class mapping lines are the unindented "<original> -> <target>:" lines.
result="$(awk '
    /^[ \t#]/ { next }
    {
        line = $0
        if (line !~ / -> .*:$/) next
        split(line, parts, " -> ")
        orig = parts[1]
        target = substr(parts[2], 1, length(parts[2]) - 1)
        if (index(orig, "com.yzddmr6.prismspace.") != 1) next
        if (orig ~ /\$\$ExternalSynthetic/ || orig ~ /\$\$Lambda/ || orig ~ /\$r8\$/) next
        checked++
        if (orig != target) {
            violations++
            if (violations <= 20) print "VIOLATION " line
        }
    }
    END { printf "CHECKED %d\nVIOLATIONS %d\n", checked, violations }
' "$mapping")"

checked="$(printf '%s\n' "$result" | sed -n 's/^CHECKED //p')"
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

echo "check-release-mapping: OK, $checked PrismSpace classes keep their original names"
