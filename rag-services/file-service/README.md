# File Service

Owns upload and document APIs, malware scanning, parsing/transcription,
screening and review, indexing-job orchestration, and chunking after approval.
It stages extracted text for review and then ordered chunks in RustFS, keeping
only artifact references in the job row. It sends rag-service a private
workspace/job reference; rag-service retrieves the approved chunks through a
token-protected endpoint and owns embeddings and indexed persistence. Upload
batches allow up to 100 files, 100 MiB per file, and 500 MiB total. Extracted
content is limited to 5 million characters per document.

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
./mvnw -pl rag-services/file-service -am -Pintegration test
docker compose build file-service
```

The integration profile starts a disposable PostgreSQL Testcontainer for the
File-Service upload and indexing-job stores. Its test schema covers the
workspace-scoped upload/idempotency and job review/retry state used by those
stores. The schema fixture is kept in `src/test/resources/db/`; update it when
the corresponding shared tables or constraints change. Production Flyway
migrations remain owned by `rag-service`.
