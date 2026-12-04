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

## Progressive Web App

The Assistant and Files pages are installable as a Progressive Web App
(`public/manifest.webmanifest`, icons in `public/icons/`). `public/pwa.js`
registers `public/sw.js`, which precaches only the static app shell (HTML,
CSS, JavaScript, icons, and `offline.html`). Pages and shell files are fetched
network-first, so online users always get the current version; the cache is
used only when the network fails, and pages outside the shell fall back to
`offline.html`. `/api/`, `/oauth2/`, `/login/`, `/logout`, and
`/files/sign-in` are never intercepted or stored, so answers, files, and
session data stay off the device. The public demo page does not link the
manifest or register the worker.

Nginx serves `sw.js` and the manifest with `Cache-Control: no-cache` so
updates reach installed clients. When you change the list of shell files in
`sw.js`, bump its `CACHE` name so old caches are removed on activation.
Installation and service workers require HTTPS (or `localhost`).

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
