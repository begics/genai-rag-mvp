# RAG Service

The single backend application. It owns data preparation (uploads, screening,
review, chunking, embedding, indexing), retrieval, answer generation, agent
planning, self-improvement, OIDC login, workspace authorization, and the
document/chunk store. It is private behind the Nginx frontend and owns the
PostgreSQL/pgvector schema through Flyway migrations.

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
