# Parallel frontend

`frontend-next` is a separate container served at `https://app.localhost:9444`; the existing frontend remains available at `https://app.localhost`. Both frontends proxy authentication and API calls to the same `rag-service` and share the browser's host-scoped sign-in session.

The image owns its pages and GUI-specific assets in `frontend-next-service/public`. It copies only the runtime support files explicitly listed in `shared-assets.txt` from `frontend-service/public`; the Docker build fails if a listed source is missing or if a copied file is already owned by this service. Do not add an implicit fallback to the legacy asset directory.

The Docker build generates `mockups/views.generated.js` from this service's Ask, Files, and Operations pages before packaging the image. The generated bundle is not checked in; to develop the static mockups from a clean checkout, run `node frontend-next-service/public/mockups/generate-views.mjs frontend-next-service/public` to create it locally.

`RAG_NEXT_HTTPS_PORT` changes the published port. If it is changed, the same port must be allowed by the `rag-assistant` client's redirect URI, web origin, and logout redirect lists; `keycloak-admin-init` applies those entries at startup.