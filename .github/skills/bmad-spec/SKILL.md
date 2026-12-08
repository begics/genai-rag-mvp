---
name: bmad-spec
description: Turn an idea or product brief into a concise, implementable feature specification for this RAG application. Use when asked to write, update, validate, or split a spec into stories.
---

# Feature specification

Inspect the existing API, data model, configuration, tests, Compose stack, and
documentation relevant to the request. Name the owning service for each change:
`security-service`, `rag-service`, `extractor-service`, a shared module,
`frontend-service`, `frontend-next-service`, or `platform-core`; inside `rag-service`, also name the stage
package (`preparation`, `retrieval`, `generation`). Specify user-visible behavior, API and
inter-service contract changes, schema changes with their Flyway owner,
validation and error cases, security implications, acceptance criteria, and
focused tests per module. Identify assumptions and unresolved decisions instead
of inventing project capabilities.

Stay within the current Spring Boot / PostgreSQL / pgvector / RustFS / Compose
architecture. Do not prescribe Kubernetes, a new service, or a new framework
unless requested. Create or modify a specification file only when the user asks
for an artifact.
