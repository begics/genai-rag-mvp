# Traefik (Reverse Proxy)

Edge router and reverse proxy for the platform. Terminates TLS, routes traffic to backend services, and watches dynamic configuration files.

Traefik terminates TLS and routes `app.localhost` directly to the frontend, while `auth.localhost` routes to Keycloak. It provides routing and TLS, not an authentication gate. The app handles OIDC sign-in and authorization; static frontend assets can be loaded before sign-in, and protected API access remains enforced by `rag-service`. The `/internal/` path is blocked at the edge.

For local `dev_test` and `dev_test_2`, run `scripts/local-development/setup-local-tls.sh` and keep `KEYCLOAK_PUBLIC_URL` aligned with the configured public port.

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