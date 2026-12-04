#!/bin/sh
# Analyses the Java modules (with test coverage) and the static frontend on the local SonarQube
# server. Extra arguments are passed to Maven. Set SONAR_SKIP_TESTS=1 to reuse existing coverage.
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"
env_file=.env.sonarqube

sh scripts/quality/sonarqube-up.sh

read_value() {
  awk -F= -v key="$1" '$1 == key {sub(/^[^=]*=/, ""); print; exit}' "$env_file"
}
port=$(read_value SONARQUBE_PORT)
url="http://127.0.0.1:${port:-19000}"
SONAR_TOKEN=$(read_value SONARQUBE_TOKEN)
export SONAR_TOKEN

if [ "${SONAR_SKIP_TESTS:-}" = "1" ]; then
  goals="compile test-compile"
else
  goals="verify"
fi
echo "Analysing the Java modules."
# shellcheck disable=SC2086
./mvnw -B $goals sonar:sonar -Dsonar.host.url="$url" "$@"

echo "Analysing the frontend."
docker compose --env-file "$env_file" -f compose.sonarqube.yaml --profile scan run --rm frontend-scan

echo "Results: $url/projects"
