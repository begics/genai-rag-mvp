# Traefik (Reverse Proxy)

Edge router and reverse proxy for the platform. Terminates TLS, routes traffic to backend services, and watches dynamic configuration files.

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