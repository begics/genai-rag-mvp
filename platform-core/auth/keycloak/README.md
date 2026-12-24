# Keycloak (Auth)

Identity and Access Management for the GenAI RAG MVP. Provides OIDC authentication, realm management, and client configuration for `rag-assistant`.

## Files

- `realm/rag-realm.json` — Keycloak realm export imported on startup
- `init/admin-init.sh` — Bootstrap script that creates admin user, roles, and OIDC client config (extracted from inline compose command)
- `Dockerfile` and `provider/` — custom image and authentication-origin protocol mapper
- `testing/integration/` — Tests for realm import, token issuance, and OIDC flow

## Environment Variables

| Variable | Default | Description |
|---|---|---|
| `KEYCLOAK_ADMIN_USERNAME` | `admin` | Bootstrap admin username |
| `KEYCLOAK_ADMIN_PASSWORD` | *(required)* | Bootstrap admin password |
| `KEYCLOAK_REALM_ADMIN_PASSWORD` | *(unset)* | Own password of the application administrator in the `rag` realm; unset, it shares `KEYCLOAK_ADMIN_PASSWORD` |
| `KEYCLOAK_ADMIN_EMAIL` | `admin@localhost` | Admin email |
| `KEYCLOAK_PUBLIC_URL` | `https://auth.localhost` | Public Keycloak URL |
| `KEYCLOAK_TEST_USER_1_USERNAME` / `_PASSWORD` | *(unset)* | Optional first non-admin test account |
| `KEYCLOAK_TEST_USER_2_USERNAME` / `_PASSWORD` | *(unset)* | Optional second non-admin test account |
| `KEYCLOAK_GITHUB_CLIENT_ID` / `KEYCLOAK_GITHUB_CLIENT_SECRET` | *(unset)* | Optional GitHub OAuth app for "Sign in with GitHub" |

Keycloak is the identity provider for the application's OIDC login.
`security-service` owns the browser callback, server-side session, CSRF and
coarse route policy; it relays the authenticated access token to `rag-service`.
Nginx checks application HTML through `security-service`; static assets and
fallback notices are public. `rag-service` independently validates the token
and enforces API and workspace authorization.

The custom image installs a mapper that signs `rag_authentication_origin`
into access tokens as `local` or `broker`. Only a local session with the
Keycloak `ADMIN` role receives full application access. Brokered sessions,
including GitHub identities linked to an administrator, and local non-admin
sessions can use the Assistant and their workspace-scoped document APIs but
cannot access Files, Operations or administrative APIs. Missing
or unrecognized origin claims do not grant full access. The mapper uses a
Keycloak internal SPI: verify broker and local login behavior when upgrading
Keycloak. Existing realms are configured by `admin-init.sh`; build the custom Keycloak
and security images and restart `security-service` and `rag-service` when
deploying this change so old sessions and prior authority mappings cannot be
retained.

## Sign in with GitHub

Local username/password self-registration is disabled for new realms and is
disabled by `init/admin-init.sh` for existing realms on deployment. An
administrator can still create accounts. This setting does not restrict
GitHub identity brokering: first-time GitHub sign-in can still create a
Keycloak account, but the security service then checks GitHub organization membership.

1. On GitHub open Settings > Developer settings > OAuth Apps > New OAuth App. Homepage URL: the
   app URL (for example `https://app.localhost:4443`). Authorization callback URL:
   `<KEYCLOAK_PUBLIC_URL>/realms/rag/broker/github/endpoint` (for example
   `https://auth.localhost:4443/realms/rag/broker/github/endpoint`).
2. Put the client ID and a generated client secret into the ignored `.env` as
   `KEYCLOAK_GITHUB_CLIENT_ID` and `KEYCLOAK_GITHUB_CLIENT_SECRET`, then redeploy.
3. The Keycloak login page now shows a GitHub button. On first sign-in Keycloak creates a local
   account for the GitHub user and may ask for a missing e-mail address or name. That session
   can use the Assistant with its own workspace but cannot open Files or Operations.

A GitHub OAuth app has exactly one callback URL, so each environment needs its own app. Any GitHub
account can sign in this way. Even an account linked to an administrator remains limited when
using GitHub. `init/admin-init.sh` creates or
updates the provider on every deploy while both values are set, and leaves an existing provider
alone when they are not. `sh scripts/testing/test.sh eval github-login` checks that the login page
offers GitHub and hands over to GitHub with the configured client ID and callback URL; completing
a real GitHub sign-in is not automated.

Active membership in `begic-ai` is not checked, and removal from that
organization is not revoked within 15 minutes. Existing application sessions
and issued tokens can remain valid until they expire or are explicitly revoked.

`init/admin-init.sh` runs on every deploy. For each test account whose username and password are
both set it creates the user if missing, sets the configured password, and makes sure the account
does not hold the `ADMIN` role. Setting only one of the two values fails the deploy.

The app uses its own `rag-assistant` OIDC client for sign-in. Keycloak adds the
`rag-api` audience to its access tokens, and `rag-service` requires that
audience for bearer-token API requests; browser OIDC sessions use the same
client and are not subject to the resource-server audience check. The client's
default `basic` scope adds the stable subject (`sub`) to access tokens so
workspace ownership can be resolved. The bootstrap also attaches this scope
to existing realms; users must sign in again to obtain a corrected token.
Other bearer
clients must request an access token with a Keycloak audience mapper for
`rag-api`. The bootstrap adds the mapper idempotently to existing realms.

## Testing

```bash
# Against a running stack: signs in as the administrator and as each configured test account,
# and checks full and limited access. Makes no model calls.
sh scripts/testing/test.sh eval test-users
```