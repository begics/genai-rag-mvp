# Traefik (Reverse Proxy)

Edge router and reverse proxy for the platform. Terminates TLS, routes traffic to backend services, and watches dynamic configuration files.

Traefik terminates TLS and routes `app.localhost` directly to the frontend, while `auth.localhost` routes to Keycloak. It provides routing and TLS, not an authentication gate. Nginx checks application HTML requests against `rag-service` before serving them; static assets and offline/sign-in failure notices remain public. The app handles OIDC sign-in and API authorization. The `/internal/` path is blocked at the edge.

For the maintained local `dev_test_2` stack, run `scripts/local-development/setup-local-tls.sh` and keep `KEYCLOAK_PUBLIC_URL` aligned with the configured public port.

## Files

- `config/dynamic.yml` — Dynamic Traefik configuration (routers and services)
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