#!/bin/sh
set -eu

attempts=0
until /opt/keycloak/bin/kcadm.sh config credentials \
  --server http://keycloak:8080 --realm master \
  --user "$KEYCLOAK_ADMIN_USERNAME" --password "$KEYCLOAK_ADMIN_PASSWORD" \
  >/dev/null 2>&1; do
  attempts=$((attempts + 1))
  if [ "$attempts" -ge 60 ]; then
    if [ -n "$(wget -qO- http://keycloak:8080/realms/rag/.well-known/openid-configuration 2>/dev/null || true)" ]; then
      echo "Keycloak realm exists but bootstrap credentials differ." >&2
      exit 1
    fi
    echo "Unable to authenticate to Keycloak and the rag realm is unavailable." >&2
    exit 1
  fi
  sleep 2
done

/opt/keycloak/bin/kcadm.sh update realms/rag -s registrationAllowed=false -s registrationEmailAsUsername=false
if ! /opt/keycloak/bin/kcadm.sh get users -r rag \
  -q username="$KEYCLOAK_ADMIN_USERNAME" \
  | grep -Fq "\"username\" : \"$KEYCLOAK_ADMIN_USERNAME\""; then
  /opt/keycloak/bin/kcadm.sh create users -r rag \
    -s username="$KEYCLOAK_ADMIN_USERNAME" -s email="$KEYCLOAK_ADMIN_EMAIL" \
    -s firstName="$KEYCLOAK_ADMIN_FIRST_NAME" -s lastName="$KEYCLOAK_ADMIN_LAST_NAME" \
    -s emailVerified=true -s enabled=true
  /opt/keycloak/bin/kcadm.sh set-password -r rag \
    --username "$KEYCLOAK_ADMIN_USERNAME" --new-password "$KEYCLOAK_ADMIN_PASSWORD"
fi

user_id=$(/opt/keycloak/bin/kcadm.sh get users -r rag \
  -q username="$KEYCLOAK_ADMIN_USERNAME" \
  | sed -n 's/.*"id" : "\([^"]*\)".*/\1/p' | head -n 1)
if [ -z "$user_id" ]; then
  echo "Unable to find the configured Keycloak realm admin user." >&2
  exit 1
fi
/opt/keycloak/bin/kcadm.sh update "users/$user_id" -r rag \
  -s firstName="$KEYCLOAK_ADMIN_FIRST_NAME" -s lastName="$KEYCLOAK_ADMIN_LAST_NAME"
/opt/keycloak/bin/kcadm.sh add-roles -r rag \
  --uusername "$KEYCLOAK_ADMIN_USERNAME" --rolename ADMIN
client_id=$(/opt/keycloak/bin/kcadm.sh get clients -r rag -q clientId=rag-assistant \
  | sed -n 's/.*"id" : "\([^"]*\)".*/\1/p' | head -n 1)
if [ -z "$client_id" ]; then
  echo "Unable to find the rag-assistant OIDC client." >&2
  exit 1
fi
next_frontend_url="https://app.localhost:${RAG_NEXT_HTTPS_PORT:-9444}"
redirect_uris="[\"http://localhost:8080/login/oauth2/code/keycloak\",\"https://app.localhost/login/oauth2/code/keycloak\",\"https://app.localhost:4443/login/oauth2/code/keycloak\",\"$next_frontend_url/login/oauth2/code/keycloak\",\"https://ai-rag.begic.ch/login/oauth2/code/keycloak\"]"
web_origins="[\"http://localhost:8080\",\"https://app.localhost\",\"https://app.localhost:4443\",\"$next_frontend_url\",\"https://ai-rag.begic.ch\"]"
logout_redirect_uris="http://localhost:8080/*##https://app.localhost/*##https://app.localhost:4443/*##$next_frontend_url/*##https://ai-rag.begic.ch/*"
/opt/keycloak/bin/kcadm.sh update "clients/$client_id" -r rag \
  -s "redirectUris=$redirect_uris" \
  -s "webOrigins=$web_origins" \
  -s "attributes={\"pkce.code.challenge.method\":\"S256\",\"post.logout.redirect.uris\":\"$logout_redirect_uris\"}"

basic_scope_id=$(/opt/keycloak/bin/kcadm.sh get client-scopes -r rag \
  | sed -n '/"name" : "basic"/ {x;p;x;}; /"id" : /h' \
  | sed -n 's/.*"id" : "\([^"]*\)".*/\1/p')
if [ -z "$basic_scope_id" ]; then
  echo "Unable to find the Keycloak basic client scope." >&2
  exit 1
fi
/opt/keycloak/bin/kcadm.sh update "clients/$client_id/default-client-scopes/$basic_scope_id" \
  -r rag -n -b '{}'

ensure_mapper() {
  name=$1
  mapper=$2
  config=$3
  mapper_id=$(/opt/keycloak/bin/kcadm.sh get "clients/$client_id/protocol-mappers/models" -r rag \
    | sed -n "/\"name\" : \"$name\"/ {x;p;x;}; /\"id\" : /h" \
    | sed -n 's/.*"id" : "\([^"]*\)".*/\1/p')
  if [ -n "$mapper_id" ]; then
    /opt/keycloak/bin/kcadm.sh update "clients/$client_id/protocol-mappers/models/$mapper_id" -r rag \
      -s "name=$name" -s protocol=openid-connect -s "protocolMapper=$mapper" -s "config=$config"
  else
    /opt/keycloak/bin/kcadm.sh create "clients/$client_id/protocol-mappers/models" -r rag \
      -s "name=$name" -s protocol=openid-connect -s "protocolMapper=$mapper" -s consentRequired=false -s "config=$config"
  fi
}
ensure_mapper rag-authentication-origin rag-authentication-origin \
  '{"access.token.claim":"true"}'

if ! /opt/keycloak/bin/kcadm.sh get "clients/$client_id/protocol-mappers/models" -r rag \
  | grep -Fq '"name" : "rag-api-audience"'; then
  /opt/keycloak/bin/kcadm.sh create "clients/$client_id/protocol-mappers/models" -r rag \
    -s name=rag-api-audience -s protocol=openid-connect \
    -s protocolMapper=oidc-audience-mapper -s consentRequired=false \
    -s 'config={"included.client.audience":"rag-api","access.token.claim":"true","id.token.claim":"false"}'
fi

# Optional non-admin accounts for manual and automated testing. Each is created when its username
# and password are both set, keeps only the default USER role, and gets the configured password.
ensure_test_user() {
  number=$1
  username=$2
  password=$3
  if [ -z "$username" ] && [ -z "$password" ]; then
    return 0
  fi
  if [ -z "$username" ] || [ -z "$password" ]; then
    echo "Set both KEYCLOAK_TEST_USER_${number}_USERNAME and KEYCLOAK_TEST_USER_${number}_PASSWORD, or neither." >&2
    exit 1
  fi
  if [ "$username" = "$KEYCLOAK_ADMIN_USERNAME" ]; then
    echo "KEYCLOAK_TEST_USER_${number}_USERNAME must differ from the administrator username." >&2
    exit 1
  fi
  if ! /opt/keycloak/bin/kcadm.sh get users -r rag -q username="$username" -q exact=true \
    | grep -Fq "\"username\" : \"$username\""; then
    /opt/keycloak/bin/kcadm.sh create users -r rag \
      -s username="$username" -s email="$username@example.test" \
      -s firstName="Test" -s lastName="User $number" \
      -s emailVerified=true -s enabled=true
  fi
  /opt/keycloak/bin/kcadm.sh set-password -r rag --username "$username" --new-password "$password"
  /opt/keycloak/bin/kcadm.sh remove-roles -r rag --uusername "$username" --rolename ADMIN >/dev/null 2>&1 || true
}

ensure_test_user 1 "${KEYCLOAK_TEST_USER_1_USERNAME:-}" "${KEYCLOAK_TEST_USER_1_PASSWORD:-}"
ensure_test_user 2 "${KEYCLOAK_TEST_USER_2_USERNAME:-}" "${KEYCLOAK_TEST_USER_2_PASSWORD:-}"

# Optional "Sign in with GitHub". Configured when both values of a GitHub OAuth app are set; the
# app's callback URL must be <KEYCLOAK_PUBLIC_URL>/realms/rag/broker/github/endpoint. When neither
# is set, an existing GitHub provider is left as it is.
github_client_id=${KEYCLOAK_GITHUB_CLIENT_ID:-}
github_client_secret=${KEYCLOAK_GITHUB_CLIENT_SECRET:-}
if [ -n "$github_client_id" ] && [ -n "$github_client_secret" ]; then
  if /opt/keycloak/bin/kcadm.sh get identity-provider/instances/github -r rag >/dev/null 2>&1; then
    /opt/keycloak/bin/kcadm.sh update identity-provider/instances/github -r rag \
      -s enabled=true -s "config.clientId=$github_client_id" -s "config.clientSecret=$github_client_secret" \
      -s storeToken=true -s "config.defaultScope=user:email read:org"
  else
    /opt/keycloak/bin/kcadm.sh create identity-provider/instances -r rag \
      -s alias=github -s providerId=github -s displayName=GitHub -s enabled=true \
      -s "config.clientId=$github_client_id" -s "config.clientSecret=$github_client_secret" \
      -s storeToken=true -s "config.defaultScope=user:email read:org"
  fi
  # The security service reads the stored GitHub token to verify organization membership.
  /opt/keycloak/bin/kcadm.sh add-roles -r rag --rname default-roles-rag \
    --cclientid broker --rolename read-token >/dev/null 2>&1 || true
elif [ -n "$github_client_id" ] || [ -n "$github_client_secret" ]; then
  echo "Set both KEYCLOAK_GITHUB_CLIENT_ID and KEYCLOAK_GITHUB_CLIENT_SECRET, or neither." >&2
  exit 1
fi
