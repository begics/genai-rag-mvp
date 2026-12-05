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
      echo "Keycloak realm exists but bootstrap credentials differ; cannot verify the rag-proxy client." >&2
      exit 1
    fi
    echo "Unable to authenticate to Keycloak and the rag realm is unavailable." >&2
    exit 1
  fi
  sleep 2
done

/opt/keycloak/bin/kcadm.sh update realms/rag -s registrationEmailAsUsername=false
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
/opt/keycloak/bin/kcadm.sh update "clients/$client_id" -r rag \
  -s 'redirectUris=["http://localhost:8080/login/oauth2/code/keycloak","https://app.localhost/login/oauth2/code/keycloak","https://app.localhost:4443/login/oauth2/code/keycloak","https://ai-rag.begic.ch/login/oauth2/code/keycloak"]' \
  -s 'webOrigins=["http://localhost:8080","https://app.localhost","https://app.localhost:4443","https://ai-rag.begic.ch"]' \
  -s 'attributes={"pkce.code.challenge.method":"S256","post.logout.redirect.uris":"http://localhost:8080/*##https://app.localhost/*##https://app.localhost:4443/*##https://ai-rag.begic.ch/*"}'

proxy_redirect_uri="${RAG_APP_URL%/}/proxy-auth/callback"
proxy_client_id=$(/opt/keycloak/bin/kcadm.sh get clients -r rag -q clientId=rag-proxy \
  | sed -n 's/.*"id" : "\([^"]*\)".*/\1/p' | head -n 1)
if [ -z "$proxy_client_id" ]; then
  /opt/keycloak/bin/kcadm.sh create clients -r rag \
    -s clientId=rag-proxy -s name="RAG Proxy Authentication" \
    -s enabled=true -s protocol=openid-connect -s publicClient=false \
    -s standardFlowEnabled=true -s implicitFlowEnabled=false \
    -s directAccessGrantsEnabled=false -s serviceAccountsEnabled=false \
    -s "secret=$KEYCLOAK_PROXY_CLIENT_SECRET" \
    -s "redirectUris=[\"$proxy_redirect_uri\"]" \
    -s "webOrigins=[\"${RAG_APP_URL%/}\"]" >/dev/null
  proxy_client_id=$(/opt/keycloak/bin/kcadm.sh get clients -r rag -q clientId=rag-proxy \
    | sed -n 's/.*"id" : "\([^"]*\)".*/\1/p' | head -n 1)
fi
if [ -z "$proxy_client_id" ]; then
  echo "Unable to create or find the rag-proxy OIDC client." >&2
  exit 1
fi
/opt/keycloak/bin/kcadm.sh update "clients/$proxy_client_id" -r rag \
  -s enabled=true -s protocol=openid-connect -s publicClient=false \
  -s standardFlowEnabled=true -s implicitFlowEnabled=false \
  -s directAccessGrantsEnabled=false -s serviceAccountsEnabled=false \
  -s "secret=$KEYCLOAK_PROXY_CLIENT_SECRET" \
  -s "redirectUris=[\"$proxy_redirect_uri\"]" \
  -s "webOrigins=[\"${RAG_APP_URL%/}\"]" >/dev/null
if ! /opt/keycloak/bin/kcadm.sh get "clients/$proxy_client_id/protocol-mappers/models" -r rag \
  | grep -Fq '"name" : "rag-proxy-audience"'; then
  /opt/keycloak/bin/kcadm.sh create "clients/$proxy_client_id/protocol-mappers/models" -r rag \
    -s name=rag-proxy-audience -s protocol=openid-connect \
    -s protocolMapper=oidc-audience-mapper -s consentRequired=false \
    -s 'config.included.client.audience=rag-proxy' \
    -s 'config.id.token.claim=true' -s 'config.access.token.claim=true' \
    -s 'config.userinfo.token.claim=false' >/dev/null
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
      -s enabled=true -s "config.clientId=$github_client_id" -s "config.clientSecret=$github_client_secret"
  else
    /opt/keycloak/bin/kcadm.sh create identity-provider/instances -r rag \
      -s alias=github -s providerId=github -s displayName=GitHub -s enabled=true \
      -s "config.clientId=$github_client_id" -s "config.clientSecret=$github_client_secret"
  fi
elif [ -n "$github_client_id" ] || [ -n "$github_client_secret" ]; then
  echo "Set both KEYCLOAK_GITHUB_CLIENT_ID and KEYCLOAK_GITHUB_CLIENT_SECRET, or neither." >&2
  exit 1
fi
