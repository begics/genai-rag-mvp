# RAG Service

The private RAG backend. It owns data preparation (uploads, screening, review,
heading-aware chunking, optional two-/three-pass Q/A enrichment, embedding,
indexing), retrieval, answer generation, agent planning,
self-improvement, workspace authorization, and the document/chunk store. It is
an OAuth resource server behind `security-service`; it independently validates
issuer, signature, expiry and `rag-api` audience, then enforces roles and
workspace ownership against its data. It does not own OIDC login, browser
sessions, or browser CSRF. It owns the PostgreSQL/pgvector schema through
Flyway migrations.

## Layout

- `src/main/java` — APIs, RAG workflow, models, stores, and database migrations
- `src/test/java` — unit, MVC/security, and PostgreSQL integration tests
- `docker/Dockerfile` — image definition; build context is the repository root
- `scripts/` — module-specific test helpers

## Verify

Run commands from the repository root:

```sh
./mvnw -pl rag-services/rag-service -am test
./mvnw -pl rag-services/rag-service -am verify -Pintegration
docker compose build rag-service
```
