# Shared Libraries and API

Shared module for API DTOs, pure domain types, and service ports used by
`file-service` and `rag-service`. It contains no Spring Boot application and
has no dependency on either service module.

Run its tests from the repository root with:

```sh
./mvnw -pl rag-services/shared-libs-and-api test
```
