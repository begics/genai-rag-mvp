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

## Testing

```bash
# From platform-core/auth/keycloak/
# Run realm import and OIDC flow tests
```