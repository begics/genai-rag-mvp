# Parallel frontend

`frontend-next` is a separate container served at `https://app.localhost:9444`; the existing frontend remains available at `https://app.localhost`. Both frontends proxy authentication and API calls to the same `rag-service` and share the browser's host-scoped sign-in session.

The image starts from the current frontend assets, then overlays the redesigned pages and assets owned by this service. Identical shared assets are maintained only in `frontend-service/public`, so serving `frontend-next-service/public` directly is not equivalent to the built image. Keep new GUI-specific assets in `frontend-next-service/public` rather than changing the legacy frontend.

`RAG_NEXT_HTTPS_PORT` changes the published port. If it is changed, the same port must be allowed by the `rag-assistant` client's redirect URI, web origin, and logout redirect lists; `keycloak-admin-init` applies those entries at startup.