# Frontend service

The Nginx frontend serves the Assistant, Files library, and public demo from
`public/`. It proxies same-origin `/api/`, OIDC login/callback, logout, and
the Files sign-in shortcut to the private Spring `rag-service`. Keeping the
browser and API on one origin preserves the existing session and CSRF-cookie
model without enabling cross-origin requests.

The frontend is a separate Compose service and Docker image; it does not own
authentication, workspace authorization, or application data. Those remain in
`rag-service`. Traefik routes local browser traffic to this frontend. Any
public ingress is deployment-specific and is not included in the Compose
stack. The Nginx proxy passes the original host and forwarded scheme to Spring
so OIDC callbacks retain the HTTPS origin. Large uploads are streamed to
Spring with a 550 MiB proxy request limit, above the API's 500 MiB batch limit.

Build and run it with the root Compose stack:

```sh
docker compose up -d --build frontend rag-service
```

`FrontendSmokeTest` loads these pages in headless Chromium with the headers
from `nginx/security-headers.conf` and a stubbed backend. Run it from the
repository root after changing `public/` or the Content-Security-Policy:

```sh
sh scripts/testing/test.sh frontend
```
