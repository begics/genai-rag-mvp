# RAG Service

Owns retrieval, answer generation, agent planning, embeddings, self-improvement,
and the document/chunk store. The service is private behind file-service; it
shares PostgreSQL/pgvector with file-service, and owns Flyway migrations.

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
