#!/usr/bin/env bash
# Fake `apksigner verify --print-certs FILE`: prints the certdigest= value of a fixture APK.
set -uo pipefail
[[ "${1:-}" == "verify" && "${2:-}" == "--print-certs" && -f "${3:-}" ]] || exit 2
digest="$(sed -n 's/^certdigest=//p' "$3" | sed -n '1p')"
[[ -n "$digest" ]] || { echo "ERROR: APK is not signed" >&2; exit 1; }
printf 'Signer #1 certificate DN: CN=Fixture\n'
printf 'Signer #1 certificate SHA-256 digest: %s\n' "$digest"
printf 'Signer #1 certificate SHA-1 digest: %040d\n' 0
