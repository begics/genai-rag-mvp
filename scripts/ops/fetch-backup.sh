#!/bin/sh
# Copies the newest backup (or a named one) from the VM to this workstation, then checks its checksums, so a copy
# exists off the VM. Run restore-drill.sh on the copy to check that it restores.
#
#   fetch-backup.sh [--host ssh-alias] [--dir local-folder] [backup-name]
#
# Defaults: host "infomaniak", folder ~/.local/share/genai-rag-mvp-backups, the newest backup.
set -eu

host=infomaniak
dir="$HOME/.local/share/genai-rag-mvp-backups"
name=""
while [ $# -gt 0 ]; do
  case "$1" in
    --host) host=${2:?--host needs a value}; shift ;;
    --dir) dir=${2:?--dir needs a value}; shift ;;
    -*) echo "Unknown option: $1" >&2; exit 2 ;;
    *) name=$1 ;;
  esac
  shift
done
if [ -z "$name" ]; then
  name=$(ssh -o BatchMode=yes "$host" 'ls -1 ~/backups/genai-rag-mvp 2>/dev/null' \
    | grep -E '^[0-9]{8}T[0-9]{6}Z-' | sort | tail -n 1)
fi
case "$name" in
  ''|*/*|.*) echo "No backup found on $host" >&2; exit 1 ;;
esac
umask 077
mkdir -p "$dir"
[ ! -e "$dir/$name" ] || { echo "$dir/$name already exists" >&2; exit 1; }
ssh -o BatchMode=yes "$host" "tar -C ~/backups/genai-rag-mvp -cf - '$name'" | tar -C "$dir" -xf -
if command -v sha256sum >/dev/null 2>&1; then
  (cd "$dir/$name" && sha256sum -c --quiet SHA256SUMS)
else
  (cd "$dir/$name" && shasum -a 256 -c --quiet SHA256SUMS)
fi
echo "Fetched $name to $dir/$name; checksums match"
