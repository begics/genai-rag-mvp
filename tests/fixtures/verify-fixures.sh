#!/bin/sh
# Verify SHA-256 hashes of test fixtures against tests/fixtures/manifest.json.
# Usage: sh tests/fixtures/verify-fixures.sh [--update]
#
# --update: Recompute hashes and rewrite manifest.json (use only when fixtures
#           intentionally change).
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"

manifest="tests/fixtures/manifest.json"
update=0

if [ "${1:-}" = "--update" ]; then
  update=1
fi

if ! command -v sha256sum >/dev/null 2>&1 && ! command -v shasum >/dev/null 2>&1; then
  echo "ERROR: neither sha256sum nor shasum found on PATH" >&2
  exit 1
fi

hash_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}

# Use python3 for JSON manipulation (available in CI and dev environments)
# Returns exit code 1 if any mismatches found (when not in --update mode)
python3 - "$manifest" "$update" << 'PYEOF'
import json
import hashlib
import os
import sys

manifest_path = sys.argv[1]
update = sys.argv[2] == "1"

with open(manifest_path, "r") as f:
    manifest = json.load(f)

failures = 0
total = 0

for fixture in manifest["fixtures"]:
    total += 1
    path = fixture["path"]
    expected = fixture.get("sha256", "")

    if not os.path.isfile(path):
        print(f"MISSING: {path}")
        failures += 1
        continue

    with open(path, "rb") as f:
        actual = hashlib.sha256(f.read()).hexdigest()

    if update:
        fixture["sha256"] = actual
        print(f"UPDATED: {path} -> {actual}")
    elif expected and expected != actual:
        print(f"MISMATCH: {path} expected={expected} actual={actual}")
        failures += 1
    elif not expected:
        print(f"UNHASHED: {path} (no expected hash, actual={actual})")
    else:
        print(f"OK: {path}")

if update:
    with open(manifest_path, "w") as f:
        json.dump(manifest, f, indent=2)
        f.write("\n")
    print(f"\nUpdated {total} fixture hashes in {manifest_path}")
else:
    print(f"\nChecked {total} fixtures: {total - failures} OK, {failures} failures")
    if failures > 0:
        sys.exit(1)
PYEOF

if [ "$update" -eq 0 ] && [ $? -ne 0 ]; then
  echo "Fixture integrity check failed. Run 'sh tests/fixtures/verify-fixures.sh --update' to recompute hashes." >&2
  exit 1
fi

echo "All fixture integrity checks passed."