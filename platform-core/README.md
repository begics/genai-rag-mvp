# Platform Core

Shared infrastructure configuration and local development assets used by the
RAG services. Service definitions live in the root `compose.yaml`, which is the
single source of truth for the full stack; root-level Compose overlays select
local or pre-production settings.

## Layout

- `auth/keycloak/` — Keycloak realm and admin initialization
- `certs/` — local TLS assets generated for development; never commit keys
- `data/` — PostgreSQL and Redis configuration
- `models/` — local Whisper, Infomaniak RAGAS, and llama.cpp setup/configuration
- Tracing configuration and the Langfuse stack live in root-level
  `compose.langfuse.yaml`; credentials stay in ignored environment files.
- `processing/docling/` — local document parser configuration
- `proxy/traefik/` — reverse-proxy configuration
- `security/clamav/` — malware scanner configuration
- `storage/rustfs/` — object-store bucket setup
- `tools/portainer/` — container-management configuration

These are shared platform dependencies, not application code. The complete
topology, network bindings, volumes, and health ordering are maintained in
`../compose.yaml`; host-published ports remain loopback-bound by default.
