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
| `KEYCLOAK_GITHUB_CLIENT_ID` / `KEYCLOAK_GITHUB_CLIENT_SECRET` | *(unset)* | Optional GitHub OAuth app for "Sign in with GitHub" |

Keycloak is the identity provider for the application's OIDC login. The
frontend shell itself is public; `rag-service` enforces authentication and
workspace authorization for protected API operations. There is no separate
edge proxy login gate in the current Compose configuration.

## Sign in with GitHub

Local username/password self-registration is disabled for new realms and is
disabled by `init/admin-init.sh` for existing realms on deployment. An
administrator can still create accounts. This setting does not restrict
GitHub identity brokering: first-time GitHub sign-in can still create a
Keycloak account, and GitHub organization membership is not checked.

1. On GitHub open Settings > Developer settings > OAuth Apps > New OAuth App. Homepage URL: the
   app URL (for example `https://app.localhost:4443`). Authorization callback URL:
   `<KEYCLOAK_PUBLIC_URL>/realms/rag/broker/github/endpoint` (for example
   `https://auth.localhost:4443/realms/rag/broker/github/endpoint`).
2. Put the client ID and a generated client secret into the ignored `.env` as
   `KEYCLOAK_GITHUB_CLIENT_ID` and `KEYCLOAK_GITHUB_CLIENT_SECRET`, then redeploy.
3. The Keycloak login page now shows a GitHub button. On first sign-in Keycloak creates a local
   account for the GitHub user and may ask for a missing e-mail address or name; the app then gives
   that account its own personal workspace, like any other user.

A GitHub OAuth app has exactly one callback URL, so each environment needs its own app. Any GitHub
account can sign in this way; GitHub users get no `ADMIN` role. `init/admin-init.sh` creates or
updates the provider on every deploy while both values are set, and leaves an existing provider
alone when they are not. `sh scripts/testing/test.sh eval github-login` checks that the login page
offers GitHub and hands over to GitHub with the configured client ID and callback URL; completing
a real GitHub sign-in is not automated.

`init/admin-init.sh` runs on every deploy. For each test account whose username and password are
both set it creates the user if missing, sets the configured password, and makes sure the account
does not hold the `ADMIN` role. Setting only one of the two values fails the deploy.

The app uses its own `rag-assistant` OIDC client for sign-in. Keycloak adds the
`rag-api` audience to its access tokens, and `rag-service` requires that
audience for bearer-token API requests; browser OIDC sessions use the same
client and are not subject to the resource-server audience check. Other bearer
clients must request an access token with a Keycloak audience mapper for
`rag-api`. The bootstrap adds the mapper idempotently to existing realms.

## Testing

```bash
# Against a running stack: signs in as the administrator and as each configured test account,
# and checks roles, the personal workspace and workspace isolation. Makes no model calls.
sh scripts/testing/test.sh eval test-users
```