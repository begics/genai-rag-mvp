#!/bin/sh
# Starts the local SonarQube server and, on first use, replaces the default administrator password
# and creates an analysis token. Secrets are generated into the ignored .env.sonarqube (mode 600).
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"
env_file=.env.sonarqube
umask 077

read_value() {
  [ -f "$env_file" ] || return 0
  awk -F= -v key="$1" '$1 == key {sub(/^[^=]*=/, ""); print; exit}' "$env_file"
}

ensure_secret() {
  if [ -z "$(read_value "$1")" ]; then
    printf '%s=%s\n' "$1" "$(openssl rand -hex 24)" >>"$env_file"
  fi
}

ensure_secret SONARQUBE_DB_PASSWORD
# SonarQube requires upper case, lower case, a digit and a special character in passwords.
if [ -z "$(read_value SONARQUBE_ADMIN_PASSWORD)" ]; then
  printf 'SONARQUBE_ADMIN_PASSWORD=Sq-%s-A1\n' "$(openssl rand -hex 16)" >>"$env_file"
fi
chmod 600 "$env_file"

docker compose --env-file "$env_file" -f compose.sonarqube.yaml up -d --wait --wait-timeout 600

port=$(read_value SONARQUBE_PORT)
url="http://127.0.0.1:${port:-19000}"
admin_password=$(read_value SONARQUBE_ADMIN_PASSWORD)

# Credentials go to curl on standard input so they do not appear in the process list.
api() {
  user=$1
  shift
  printf 'user = "%s"\n' "$user" | curl --silent --show-error --fail --config - "$@"
}

if api "admin:admin" "$url/api/authentication/validate" | grep -q '"valid":true'; then
  echo "Replacing the default SonarQube administrator password."
  printf 'user = "admin:admin"\ndata-urlencode = "password=%s"\n' "$admin_password" |
    curl --silent --show-error --fail --config - -X POST \
      --data-urlencode "login=admin" --data-urlencode "previousPassword=admin" \
      "$url/api/users/change_password"
fi

if [ -z "$(read_value SONARQUBE_TOKEN)" ]; then
  echo "Creating an analysis token."
  token=$(api "admin:$admin_password" -X POST \
    --data-urlencode "name=local-analysis-$(date +%Y%m%d%H%M%S)" \
    --data-urlencode "type=GLOBAL_ANALYSIS_TOKEN" \
    "$url/api/user_tokens/generate" | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
  if [ -z "$token" ]; then
    echo "SonarQube did not return an analysis token." >&2
    exit 1
  fi
  printf 'SONARQUBE_TOKEN=%s\n' "$token" >>"$env_file"
fi

echo "SonarQube is running at $url (user admin; the password is SONARQUBE_ADMIN_PASSWORD in $env_file)."
