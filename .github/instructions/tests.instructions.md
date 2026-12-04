---
description: Project conventions for automated tests
applyTo: "**/src/test/java/**/*.java"
---

- Follow the repository's JUnit 5, Spring test, Mockito, and Testcontainers
  patterns.
- Keep unit tests deterministic and avoid live Infomaniak requests.
- Use Testcontainers for PostgreSQL/pgvector integration behavior when needed.
- Cover success paths plus relevant validation, security, and failure cases.
- `./mvnw verify` enforces JaCoCo coverage floors from the root `pom.xml`;
  raise them when coverage rises, never lower them to make a change pass.
- Run the smallest relevant test selector, then the full `./mvnw test` suite
  when the change warrants it.
