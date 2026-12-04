#!/bin/sh
# Stores settings in the .env file of the preprod release on the VM, so they do not have to be
# edited there by hand. Values are asked for without echo, sent over SSH on standard input (never
# as a command-line argument) and are not kept on this machine.
#
#   RAG_PREPROD_REMOTE_DIR=/home/ubuntu/releases/<release>/genai-rag-mvp \
#     sh scripts/preprod/set-env.sh KEYCLOAK_GITHUB_CLIENT_ID KEYCLOAK_GITHUB_CLIENT_SECRET
#
# Redeploy preprod afterwards so the services pick the values up.
set -eu

target=${RAG_PREPROD_SSH_TARGET:-infomaniak}
port=${RAG_PREPROD_SSH_PORT:-22}
remote_dir=${RAG_PREPROD_REMOTE_DIR:-}

if [ "$#" -eq 0 ]; then
  echo "Usage: RAG_PREPROD_REMOTE_DIR=<release directory on the VM> $0 NAME [NAME ...]" >&2
  exit 2
fi
case "$target" in
  *[!A-Za-z0-9_.@-]*|'') echo "RAG_PREPROD_SSH_TARGET contains unsupported characters." >&2; exit 2 ;;
esac
case "$port" in
  *[!0-9]*|'') echo "RAG_PREPROD_SSH_PORT must be a number." >&2; exit 2 ;;
esac
case "$remote_dir" in
  /*) ;;
  *) echo "Set RAG_PREPROD_REMOTE_DIR to the absolute release directory on the VM." >&2; exit 2 ;;
esac
case "$remote_dir" in
  *[!A-Za-z0-9_./-]*) echo "RAG_PREPROD_REMOTE_DIR contains unsupported characters." >&2; exit 2 ;;
esac
for name in "$@"; do
  case "$name" in
    [A-Z]*) ;;
    *) echo "Not a setting name: $name" >&2; exit 2 ;;
  esac
  case "$name" in
    *[!A-Z0-9_]*) echo "Not a setting name: $name" >&2; exit 2 ;;
  esac
done

restore_echo() {
  if [ -t 0 ]; then stty echo 2>/dev/null || true; fi
}
trap restore_echo EXIT HUP INT TERM

for name in "$@"; do
  if [ -t 0 ]; then
    printf '%s for preprod (input hidden): ' "$name" >&2
    stty -echo
    IFS= read -r value
    stty echo
    printf '\n' >&2
  else
    IFS= read -r value
  fi
  if [ -z "$value" ]; then
    echo "No value entered for $name; nothing changed." >&2
    exit 1
  fi
  case "$value" in
    *[!A-Za-z0-9_.:/@%+=,-]*)
      echo "The value for $name contains characters that are not safe in an env file; nothing changed." >&2
      exit 1 ;;
  esac
  # The remote side replaces the one line for this name and keeps the file private.
  printf '%s\n' "$value" | ssh -o BatchMode=yes -p "$port" "$target" "
    set -eu
    umask 077
    file='$remote_dir/.env'
    [ -f \"\$file\" ] || { echo 'No .env in the release directory.' >&2; exit 1; }
    IFS= read -r value
    tmp=\$(mktemp \"\$file.XXXXXX\")
    grep -v '^$name=' \"\$file\" > \"\$tmp\" || true
    printf '%s=%s\n' '$name' \"\$value\" >> \"\$tmp\"
    chmod 600 \"\$tmp\"
    mv \"\$tmp\" \"\$file\"
  "
  echo "Stored $name on preprod." >&2
  value=
done
echo "Redeploy preprod to apply the new values." >&2
