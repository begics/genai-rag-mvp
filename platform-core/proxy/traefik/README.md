# Traefik (Reverse Proxy)

Edge router and reverse proxy for the platform. Terminates TLS, routes traffic to backend services, and watches dynamic configuration files.

The `app.localhost` router requires an `oauth2-proxy` session before forwarding requests to the frontend. The proxy uses the Keycloak `rag-proxy` OIDC client; after proxy sign-in, the application's existing Keycloak login uses the same Keycloak SSO session. This proxy check is an additional access gate, not a replacement for application authentication or workspace authorization. Traefik sends each request to the proxy's root handler with `forwardAuth`: a valid session gets 200, a browser without one is redirected to Keycloak, and requests under `/api/` (or with `Accept: application/json`) get a JSON 401 so the frontend can show its sign-in prompt.

Set `KEYCLOAK_PROXY_CLIENT_SECRET` and `OAUTH2_PROXY_COOKIE_SECRET` in each environment's ignored environment file. Generate the cookie secret as URL-safe base64 for 32 random bytes. The Keycloak bootstrap creates or reconciles the confidential client and its audience mapper, using `RAG_APP_URL` for the callback. For local `dev_test` and `dev_test_2`, run `scripts/local-development/setup-local-tls.sh` and keep `KEYCLOAK_PUBLIC_URL` and `RAG_APP_URL` aligned with their configured public ports; the local and preprod Compose overrides trust the generated mkcert CA through `OAUTH2_PROXY_PROVIDER_CA_FILES`. Production should use the normal system CA trust store.

## Files

- `config/dynamic.yml` — Dynamic Traefik configuration (routers, middlewares, services)
- `testing/integration/` — Tests for route resolution, HTTP→HTTPS redirect, TLS termination

## Ports

| Port | Service |
|---|---|
| 80 | HTTP (redirects to 443) |
| 443 | HTTPS (TLS terminated) |

## Testing

```bash
# From platform-core/proxy/traefik/
# Validate dynamic config reload and routing
```