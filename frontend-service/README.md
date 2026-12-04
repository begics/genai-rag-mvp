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
CSS, JavaScript, icons, and `offline.html`). The worker handles requests by
allowlist: only the listed shell files are intercepted and stored. Pages and
shell files are fetched network-first, so online users always get the current
version; the cache is used only when the network fails, and other pages fall
back to `offline.html`. `/api/`, `/oauth2/`, `/login/`, `/logout`, and
`/files/sign-in` are never intercepted, and no other response is stored, so
answers, files, and session data stay off the device. The public demo page does not
link the manifest or register the worker.

`pwa.js` shows a banner while the browser is offline, and when a new worker
version is installed it offers a **Reload** action instead of activating
silently. Nginx serves `sw.js` and the manifest with `Cache-Control: no-cache`
so updates reach installed clients. Whenever a shell file changes, bump
`VERSION` in `sw.js`; that triggers the update notice and removes old caches
on activation.
Installation and service workers require HTTPS (or `localhost`).

Build and run it with the root Compose stack:

```sh
docker compose up -d --build frontend rag-service
```

`FrontendSmokeTest` loads these pages in headless Chromium with the headers
from `nginx/security-headers.conf` and a stubbed backend, and runs a basic
accessibility audit (language, landmarks, heading order, unique ids, image
`alt` text, accessible names). Changing the inline `<style>` or `<script>` in
`index.html` changes its CSP hash: update both `nginx/security-headers.conf`
and rag-service `SecurityConfiguration`. Run it from the
repository root after changing `public/` or the Content-Security-Policy:

```sh
sh scripts/testing/test.sh frontend
```
