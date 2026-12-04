# Keycloak (Auth)

Identity and Access Management for the GenAI RAG MVP. Provides OIDC authentication, realm management, and client configuration for `rag-assistant`.

## Files

- `realm/rag-realm.json` — Keycloak realm export imported on startup
- `init/admin-init.sh` — Bootstrap script that creates admin user, roles, and OIDC client config (extracted from inline compose command)
- `testing/integration/` — Tests for realm import, token issuance, and OIDC flow

## Environment Variables

| Variable | Default | Description |
|---|---|---|
| `KEYCLOAK_ADMIN_USERNAME` | `admin` | Bootstrap admin username |
| `KEYCLOAK_ADMIN_PASSWORD` | *(required)* | Bootstrap admin password |
| `KEYCLOAK_ADMIN_EMAIL` | `admin@localhost` | Admin email |
| `KEYCLOAK_PUBLIC_URL` | `https://auth.localhost` | Public Keycloak URL |
| `KEYCLOAK_TEST_USER_1_USERNAME` / `_PASSWORD` | *(unset)* | Optional first non-admin test account |
| `KEYCLOAK_TEST_USER_2_USERNAME` / `_PASSWORD` | *(unset)* | Optional second non-admin test account |

`init/admin-init.sh` runs on every deploy. For each test account whose username and password are
both set it creates the user if missing, sets the configured password, and makes sure the account
does not hold the `ADMIN` role. Setting only one of the two values fails the deploy.

## Testing

```bash
# Against a running stack: signs in as the administrator and as each configured test account,
# and checks roles, the personal workspace and workspace isolation. Makes no model calls.
sh scripts/testing/test.sh eval test-users
```