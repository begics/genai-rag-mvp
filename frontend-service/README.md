# Frontend service

The Nginx frontend serves the side-navigation shell: Ask, Library, Admin and How it works from
`public/`. It proxies same-origin `/api/`, OIDC login/callback, logout, and
the Files sign-in shortcut to the private Spring `security-service`. Keeping the
browser and API on one origin preserves the existing session and CSRF-cookie
model without enabling cross-origin requests.

The frontend is a separate Compose service and Docker image; it does not own
authentication, workspace authorization, or application data. Authentication
and browser policy belong to `security-service`; workspace and data
authorization remain in `rag-service`. Nginx checks Ask and Library HTML via `/api/me` (every signed-in user); Admin
HTML requires full access through `/api/page-access`. Anonymous requests go to the allowlisted
sign-in route; backend errors fail closed. Static assets and the offline and
sign-in failure notices remain public. Traefik routes local browser traffic to this frontend. Any
public ingress is deployment-specific and is not included in the Compose
stack. The Nginx proxy passes the original host and forwarded scheme to Spring
so OIDC callbacks retain the HTTPS origin. Large uploads are streamed to
Spring with a 275 MiB proxy request limit, above the API's 250 MiB batch limit.

Ask is the landing page at `/` and `/assistant`; the Library (`/files`) is where every signed-in user adds and
manages their own workspace documents; Admin (`/ops`) is for full-access accounts.

## Frontend coding-agent sessions

[`FRONTEND_AGENT.md`](FRONTEND_AGENT.md) is a portable instruction profile for
frontend-only coding sessions. It is not automatically discovered and does
not register an OpenCode agent. Explicitly load or attach the file in your
preferred coding tool, then start with this prompt:

```text
Read `frontend-service/FRONTEND_AGENT.md`, summarize your edit boundary, then work on: <UI task>.
```

If the tool cannot read repository paths, attach `FRONTEND_AGENT.md` (or paste
its complete contents into the session) before sending the prompt. When the
tool supports writable-path restrictions, limit writes to
`frontend-service/public/`. The profile itself is outside that boundary. If
write restrictions are unavailable, compare the session's complete changed
paths—including newly created and untracked files—with the starting state
before accepting the result. This review can detect scope drift, but cannot
prevent it.

## Progressive Web App

The pages are installable as a Progressive Web App
(`public/manifest.webmanifest`, icons in `public/icons/`). `public/pwa.js`
registers `public/sw.js`, which precaches only static assets and the public
`offline.html`, bypassing the browser HTTP cache
so a new version never stores files from the previous build. The worker handles requests by
allowlist: only the listed shell files are intercepted and stored. Navigations
are network-only with a public offline fallback: protected HTML is never cached
or served offline. `/api/`, `/oauth2/`, `/login/`, `/logout`, and
`/files/sign-in` are never intercepted, and no other response is stored, so
answers, files, and session data stay off the device.

`pwa.js` shows a banner while the browser is offline. New workers activate
immediately, delete older shell caches and reload controlled pages. An already
installed old worker cannot receive this security update until it reconnects;
previously cached pages may remain accessible offline until then. Nginx serves `sw.js` and the manifest with `Cache-Control: no-cache`
so updates reach installed clients. The Docker build stamps `VERSION` in
`sw.js` with a hash of `public/`, so every shell change triggers the update
and removes old caches on activation; no manual bump is needed.
Installation and service workers require HTTPS (or `localhost`).

The image build also ships `.gz` copies of the text assets, which Nginx serves
with `gzip_static`. In Compose the container runs with a read-only root
filesystem, no capabilities, and a `tmpfs` at `/tmp`.
The frontend health check probes the public offline page; backend health is
checked separately by `rag-service`.

Build and run it with the root Compose stack:

```sh
docker compose up -d --build frontend rag-service
```

The `Frontend*Test` classes load these pages in headless Chromium with the headers
from `nginx/security-headers.conf` and a stubbed backend, and run a basic
accessibility audit (language, landmarks, heading order, unique ids, image
`alt` text, accessible names). The Assistant loads its styles and scripts from
same-origin static assets. Run the tests from the
repository root after changing `public/` or the Content-Security-Policy:

```sh
sh scripts/testing/test.sh frontend
sh scripts/testing/test-frontend-auth.sh
```

The build also generates `public/mockups/views.generated.js` (not checked in) from the Ask, Library and Admin pages;
run `node frontend-service/public/mockups/generate-views.mjs frontend-service/public` to create it locally.
