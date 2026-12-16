---
name: bmad-qa-generate-e2e-tests
description: Add or improve automated tests for an implemented API or user workflow. Use when asked to generate tests or add test coverage.
---

# Test design

Inspect existing test coverage and follow the project's JUnit 5, Spring test,
Mockito, and Testcontainers conventions. Cover the requested behavior, the
important validation/error paths, and security where applicable. Keep tests
deterministic and avoid live Infomaniak calls.

Use the smallest test layer that verifies the behavior. The class name picks
the lane: `*Test` runs in surefire and must not need Docker, the network, or
environment variables; `*IT` runs in failsafe with Testcontainers. Store tests
take their own database with `SharedPostgres.newDatabase()` and
`MigratedDatabase.reset(...)`; never declare a new PostgreSQL container. Spring
tests extend `AbstractApplicationIT` and add no extra configuration unless they
need it, so they share one cached context. For flows that cross preparation,
retrieval, and generation, extend `RagPipelineContextIT` instead of starting
another full context. Wait with Awaitility or a latch, never `Thread.sleep`.
Keep `./mvnw verify` above the JaCoCo floor in the root `pom.xml`.
For changes to `frontend-service/public` or its Nginx headers, extend
the matching `Frontend*SmokeTest` class (`sh scripts/testing/test.sh frontend`);
`FrontendSmokeSupport` stubs the backend, so keep its JSON in step with `ApiModels`. Do not add browser-test
frameworks or test dependencies unless the user requested end-to-end UI tests
or the existing stack cannot verify the requirement. Run the relevant tests and
report failures plainly; change production code only to fix a demonstrated bug.
