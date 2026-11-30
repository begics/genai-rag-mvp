# File Service

Owns upload and document APIs, malware scanning, parsing/transcription,
screening and review, chunking, and indexing-job orchestration. It calls
`rag-service` through private, token-protected endpoints.

## Layout

- `src/main/java` — application, API, workflow, storage, and persistence code
- `src/main/resources` — configuration and static UI assets
- `src/test/java` — unit, MVC/security, and PostgreSQL integration tests
- `docker/Dockerfile` — image definition; build context is the repository root
- `scripts/` — module-specific test helpers

## Verify

Run commands from the repository root:

```sh
./mvnw -pl rag-services/file-service -am test
./mvnw -pl rag-services/file-service -am verify -Pintegration
docker compose build file-service
```

`rag-service`'s PostgreSQL integration suite uses Testcontainers to exercise
the shared schema and both services' persistence boundaries. Its test-only
dependency does not add runtime coupling between the applications.
