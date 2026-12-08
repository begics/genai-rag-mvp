# Security service

Private Spring Cloud Gateway MVC service for the Keycloak-backed browser and API
security boundary. It owns authorization-code OIDC login with PKCE, the
server-side browser session, CSRF, logout, coarse route authorization,
per-instance rate limits, and access-token relay to `rag-service`.

The Nginx frontends proxy same-origin OIDC and API traffic here. Browser access
tokens remain in the gateway session (`SECURITYSESSION`); JavaScript receives
only the CSRF cookie and token. External clients send an audience-validated
bearer token. Mixed browser-session and bearer requests are rejected.

The gateway never issues trusted user-identity headers. `rag-service`
independently validates the relayed token, maps the Keycloak origin and realm
roles, and enforces workspace and document ownership with its own data. A
gateway outage makes authenticated traffic unavailable and must fail closed.
Single-instance sessions are in memory: a gateway restart requires browser
reauthentication, and multiple replicas require an explicitly designed shared
session store before being enabled.

GitHub organization admission: brokered logins are accepted only for active
members of `rag.security.github-org.name` (checked through the Keycloak stored
GitHub token, scope `read:org`). `GithubOrganizationRecheckFilter` re-checks at
most every 15 minutes and invalidates the session of removed members. Any
failure denies access.

## Verify

```sh
./mvnw -pl rag-services/security-service -am test
docker compose build security-service
```
