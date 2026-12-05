# GenAI RAG MVP

The assistant's advanced options support per-question answer and agent-planner
model selection from an authenticated, operator-curated catalog. Other users
and document indexes are unaffected. See
[request-scoped model selection](docs/architecture.md#request-scoped-model-selection)
for configuration, compatibility checks, and fixed pipeline roles.

**Deployment and verification:** see the [handoff](HANDOFF.md) for the latest
recorded preprod state, pending rollout and cost-accounting limitations.
Testing remains preprod-only.

This repository builds one Spring Boot 4.2 application, `rag-service`, from a Maven reactor with shared libraries and a standalone JUnit evaluation module, plus a separate Nginx frontend. `rag-service` follows the three RAG stages in one process: Data Preparation (`preparation` package: uploads, malware scanning, extraction/transcription, screening, review, indexing-job orchestration, chunking, embedding, and writing chunks/vectors to pgvector), Retrieval (query preparation, embedding, hybrid search with metadata filters, dedup, rerank), and Generation (context augmentation, answer, grounding, sources), plus agent planning and the Flyway-owned schema. The former `file-service` was merged into it (Phase 4A), so there is no service-to-service token or internal API. The `shared-libs-and-api` module contains shared API DTOs, service ports, and pure domain types; `shared-spring-common` contains common Spring HTTP, security, observability, and workspace components; `shared-docling-client` contains the shared, auto-configured Docling client used by rag-service and extractor-service. Traefik routes browser traffic to the frontend, which serves the Assistant and Files pages and proxies same-origin API/OIDC requests to rag-service, the authentication and workspace-authorization edge. RAG has no published host port. Compose host ports remain loopback-bound.

## Repository layout

```text
platform-core/                 Shared infrastructure configuration and assets
  auth/ proxy/ data/ storage/  Keycloak, Traefik, PostgreSQL, Redis, RustFS
  processing/ security/        Docling and ClamAV
  models/                       Local model configuration (Ollama, Whisper, and llama.cpp run as Compose containers)
frontend-service/              Nginx image, installable Assistant/Files PWA, and same-origin API/OIDC proxy
rag-services/
  shared-libs-and-api/         Shared API DTOs, service ports, and domain types
  shared-spring-common/        Shared Spring HTTP, security, tracing, and workspace components
  shared-docling-client/       Shared auto-configured Docling HTTP client
  rag-service/                 Data preparation, retrieval, generation, agent, and model application
  extractor-service/           Private RustFS-to-Docling Markdown extraction service
compose*.yaml                  Shared stack and environment/component overlays
docs/                          Architecture and test guidance
scripts/
  testing/                     Test profiles, CI gates, browser checks, smoke tests
  local-models/                Whisper container, legacy host MLX Whisper, and RAGAS setup/runtime
  local-development/           TLS, Langfuse, and model-inspection helpers
tests/
  rag-evaluation/              JUnit and Playwright evaluation suites
  evaluation-cases/            Synthetic RAG/agent evaluation fixtures
  evaluation-documents/        RAG quality-check documents and expected answers
    synthetic-epstein/         Fictional, upload-ready court-record demo data
  load/                         k6 load-test scenarios
  upload-validation/           Intentionally invalid files for upload tests
  results/                     Ignored generated evaluation results
```

For a source-citation demo without real case records, use the standalone
[synthetic Epstein-files demo corpus](tests/evaluation-documents/synthetic-epstein/README.md).
Its clearly labeled fictional PDFs are not part of the standard evaluation suites.
The directory is currently untracked and is not included in application images
or automatically uploaded/indexed. These are not actual Epstein records.

Live RAG and browser evaluations use JUnit through
`sh scripts/testing/test.sh eval <suite>`; see the test-environment section
below for available suites. The root `compose.yaml` defines shared services;
the application defaults to offline
unless the environment configuration selects a provider.
`compose.dev_test.yaml` selects the containerized Ollama, Whisper, and llama.cpp models,
`compose.preprod_test.yaml` selects Infomaniak, and `compose.langfuse.yaml`
adds the tracing stack used by both environments.
Combine the base with the relevant overlays as shown below. Service
configuration and supporting assets live under `platform-core/`,
`frontend-service/`, and `rag-services/`. Maven modules and tests are run from the repository root with
`./mvnw`; see [docs/architecture.md](docs/architecture.md) for ownership and
service boundaries.

For release inventory and recovery checklists, see
[docs/operations.md](docs/operations.md). These are manual procedures;
backup automation and end-to-end restore verification remain outstanding.

The system ingests text, PDF, DOCX/XLSX/PPTX, PNG/JPEG, and supported audio/video files from RustFS, retrieves stored chunks with hybrid PostgreSQL full-text and pgvector search, and returns answers with source passages. Docling locally parses PDF, Office, and image uploads; Infomaniak AI Services provides chat, embeddings, reranking, and Whisper transcription through its APIs, while local Ollama mode (`dev_test`) uses the containerized faster-whisper service for transcription.

The Files library supports individual checkboxes and **Select all visible**
(respecting search/status/type filters), including folder-uploaded files.
**Screen selected** submits eligible files without automatically approving them.
**Review and approve selected** shows completed screening results together and
requires explicit acknowledgement before starting indexing. Unready/unreadable
items are skipped; partial failures are reported and failed files stay selected.

The Files page can show word, letter and character counts for newly indexed documents. Counts are calculated from the complete approved extracted text before chunking, including Markdown syntax where present. Characters are Unicode code points, letters use Unicode letter categories, and words are Unicode word segments containing letters or digits. For PDF conversion it also shows the page count, and for PowerPoint PPTX the slide count, reported by Docling when its respective map is contiguous. These are converter-reported counts; slide numbers are not PDF page numbers. For supported Docling formats it shows detected pictures and tables when supplied. These are converter detections, not guaranteed counts of every graphic or table. OCR and transcription may miss or misrecognize content, so text counts are not guaranteed counts of the original. Non-PDF page counts, comprehensive graphic counts and citation or quotation counts are not available. Existing indexed documents are not backfilled and show unknown counts.

The assistant receives these statistics for documents whose passages were retrieved, and displays the same evidence in each source disclosure. Newly indexed PDFs may also show a source page when the approved text can be unambiguously matched to Docling's structured page provenance; ambiguous, changed or unmapped passages have no page reference. Page numbers depend on the converter and OCR and are not independently guaranteed. An unknown value is not zero. Metadata answers remain model-generated and depend on retrieval and grounding, so verify them against the displayed statistics; retrieval can omit the document the question intended. The optional source filter matches an exact filename or full source key within the workspace. An exact filename may match multiple uploads with the same name; use the full key to distinguish them.

## Local document extraction with Docling

PDFBox and Tesseract have been removed. The private CPU-only `docling-serve` service converts PDF (including scanned pages), DOCX, XLSX, PPTX, and PNG/JPEG uploads to Markdown locally. It receives original bytes only after ClamAV approves them; the application sends the returned text to its configured document-screening provider, then still requires explicit workspace-owner approval before indexing. This does not change chat, embedding, reranking, or screening provider selection.

Start Docling with `docker compose --profile docling up -d`. Before storing a PDF, Office, or image upload, rag-service probes Docling's `/health` endpoint; an unconfigured or unavailable service returns `503` without storing the file. The Compose service has no published host port, runs one conversion worker, and limits input to 100 MiB and 200 PDF pages. Callback and remote-service features are disabled. The CPU image is about 4.4 GB and may download model artifacts on first startup; allow extra startup time and local disk/RAM. The first PDF conversion can also take several minutes while CPU models initialize; Compose allows 300 seconds for synchronous conversion and the application allows 310 seconds. When running Spring Boot outside Compose, set `DOCLING_BASE_URL=http://localhost:5001`. The app accepts up to 5 million extracted characters and caps the Docling JSON response at 40 MiB. Parsing still occurs in a service container, not a hardened per-document sandbox; resource limits should be added for production deployments.

## Local audio/video transcription on Apple Silicon

With `RAG_PROVIDER=ollama`, set `RAG_OLLAMA_TRANSCRIPTION_PROVIDER=mlx-whisper` to use the Whisper-compatible local route. `dev_test` points it at the `whisper` container (`http://whisper:18766`, `local-models` profile), which serves the same API with faster-whisper on CPU; set `RAG_MLX_WHISPER_API_TOKEN` (at least 32 characters) in `.env`. The host-side MLX helper below remains an optional alternative for natively run setups at `http://host.docker.internal:18766`. To use it, run `./scripts/local-models/setup-mlx-whisper.sh` once, then start `./scripts/local-models/run-mlx-whisper.sh` in a separate terminal before submitting audio/video. The setup creates a Python 3.12 virtual environment, installs FFmpeg and `mlx-whisper`, generates an API token in the ignored `.env`, and pre-downloads the default `mlx-community/whisper-large-v3-turbo` checkpoint into the ignored `.mlx-whisper-cache`. Set `RAG_MLX_WHISPER_MODEL` before setup to choose another MLX checkpoint, or set `RAG_MLX_WHISPER_LANGUAGE=de` to pin German. Transcription supports the same audio/video extensions as the upload flow and accepts files up to 100 MiB; the five-minute duration ceiling remains.

The helper binds only to Mac loopback, requires the generated bearer token, writes temporary media to a temporary file, does not persist transcripts, and handles one inference at a time. MLX frees its temporary Metal cache after each request to reduce competition with the Ollama chat, embedding, and vision models. The default Turbo checkpoint is selected to keep transcription practical alongside the other local models on this 24 GB Apple Silicon notebook; local model workloads still share unified memory, so avoid simultaneous large vision/chat requests during long transcriptions. Video support here means extracting and transcribing its audio track, not interpreting video frames. If `RAG_PROVIDER=infomaniak` is selected, the existing Infomaniak Whisper integration remains in effect instead.

## Local RAGAS evaluation with MLX Qwen3

The separate host-side evaluator uses `mlx-community/Qwen3-8B-4bit` through MLX-LM and RAGAS; it does not change the application's Ollama or Infomaniak routing. Run `./scripts/local-models/setup-mlx-ragas.sh` once to create an isolated Python 3.12 environment and download the model into ignored `.mlx-ragas-cache`. Run `./scripts/local-models/run-mlx-ragas-eval.sh` to start the OpenAI-compatible MLX-LM server on `127.0.0.1:18800`, evaluate the synthetic fixture, write metric-only scores to ignored `tests/results/ragas/evaluation.json`, and stop the server. RAGAS telemetry and model-hub telemetry are disabled for the run. The initial setup downloads packages and model weights; evaluation requests are local.

To evaluate your own RAG runs, pass a local JSON file with a non-empty array of records containing `user_input`, `response`, `retrieved_contexts` (a non-empty array of passage strings), and `reference`, for example: `./scripts/local-models/run-mlx-ragas-eval.sh --dataset path/to/eval.json --output tests/results/ragas/my-run.json`. The evaluator reports faithfulness, context recall, context precision, and factual correctness. This evaluates the supplied records; it does not itself query the application or collect its retrieved passages. Use synthetic data for the initial check and keep private document contents in ignored local files. The 8B model shares the notebook's 24 GB unified memory with Ollama and Whisper, so avoid running large local model workloads concurrently.

The authenticated JUnit/Playwright flow is run with
`sh scripts/testing/test.sh eval local-model-browser`. The HSLU RAGAS suite
collects real local application responses and retrieved passages into the
ignored `tests/results/ragas/hslu-live-dataset.json`; score it with
`sh scripts/testing/run-local-hslu-ragas.sh`. Both require the local app stack
and local Ollama routing; the separate RAGAS evaluator runs on loopback.

## IntelliJ and local startup

The project targets JDK 27, and IntelliJ's project language level and SDK reference are set to 27. If IntelliJ reports that SDK `27` is missing, add the JDK home reported by `/usr/libexec/java_home -v 27` under **Project Structure → SDKs**, then select it as the project SDK and Maven runner JRE. New zsh terminals use JDK 27 through `JAVA_HOME`; apply the shell configuration to the current terminal with `source ~/.zshrc`, or open a new terminal. Confirm with `java -version` and `./mvnw -version`.

## Test environments: `dev_test`, `dev_test_2`, and `preprod_test`

Keep local development and VM pre-production configuration separate. The
`.env.*.example` files are templates with placeholders, not ready-to-use
credentials. Copy `.env.example` to the ignored common `.env`, then copy the
matching environment template to `.env.dev_test`, `.env.dev_test_2`, or `.env.preprod_test`. Never
commit populated environment files.

| File | Purpose |
|---|---|
| `compose.yaml` | Shared infrastructure and both application services; provider defaults to offline. |
| `compose.dev_test.yaml` | Local development overrides: Ollama and local model routing. |
| `compose.dev_test_2.yaml` | Isolated local Docker project with Infomaniak model routing and separate data volumes. |
| `compose.preprod_test.yaml` | Pre-production overrides: Infomaniak routing, required model settings, and Keycloak in production mode (`start`, 2 GiB limit) with its own PostgreSQL database (`keycloak-db`, `KEYCLOAK_DB_PASSWORD`). |
| `compose.langfuse.yaml` | Langfuse tracing services and app exporter settings, combined with either environment. |
| `.env.example` → `.env` | Template for common configuration and local shared secrets. |
| `.env.dev_test.example` → `.env.dev_test` | Local-only provider/model settings. |
| `.env.dev_test_2.example` → `.env.dev_test_2` | Local Infomaniak test credentials and model settings; this environment can incur provider charges. |
| `.env.preprod_test.example` → `.env.preprod_test` | Pre-production VM settings; do not copy to a developer machine. |

Compose combines the base with the environment overlay and Langfuse layer using
the `-f` options below. Keep populated `.env` files ignored and use separate
Langfuse credentials for each environment.

`dev_test_2` is the working local environment: Docker on the developer Mac with Infomaniak for every model call and no local model. Create `.env.dev_test_2` from `.env.dev_test_2.example`, then deploy it and run all live suites (paid Infomaniak calls) with:

```sh
sh scripts/local-development/deploy-dev-test-2.sh   # build and start the stack
sh scripts/testing/live-gate.sh                     # deploy, then rag/agent/extraction/browser/hslu live suites
```

The deploy script starts the `docling` profile, routes PDF, Office and image conversion through extractor-service (`EXTRACTOR_BASE_URL=` empty calls Docling directly), sets the denied-topic marker the `agent-live` guardrail check uses, and turns trace sampling off because this stack has no Langfuse. It refuses to start while the `dev_test` stack is running, because both bind the same loopback ports.

`dev_test` (local models in Docker) is deactivated: its gate scripts and the `*-local` evaluation suites stop with a message unless `RAG_ALLOW_DEV_TEST=1` is set. To start it anyway, create `.env.dev_test` from `.env.dev_test.example`, then run:

```sh
docker compose --env-file .env --env-file .env.dev_test \
  --profile docling \
  --profile llama-reranker \
  --profile local-models \
  -f compose.yaml -f compose.langfuse.yaml -f compose.dev_test.yaml \
  up -d --build
```

The local override forces Ollama for chat, embeddings, planner, screening, and grounding; llama.cpp for reranking; and faster-whisper for transcription. All three run as Docker containers; nothing runs on the host OS. The `local-models` profile starts `ollama` (`ollama/ollama`, models in the `ollama-models` volume), the one-shot `ollama-init` that pulls `gemma4:e2b-it-qat` and `embeddinggemma:300m`, and `whisper` (faster-whisper `small`, int8, CPU, port 18766 on the internal network only, bearer token `RAG_MLX_WHISPER_API_TOKEN` required, 60-second socket timeout per request). The `llama-reranker` profile must be enabled for the local reranker service. Inference is CPU-only inside Docker Desktop, so it is slower than the former Metal/MLX host route. Give Docker Desktop about 16 GB of memory. The `docling` profile also starts `extractor-service` (see below). It does not select Infomaniak models, even if Infomaniak credentials exist in `.env`. Use the local browser E2E and RAGAS commands documented above. Local services, `.env`, the dev profile, and local model endpoints belong on the developer machine only.

#### Extractor service

`rag-services/extractor-service` is a standalone, private service (Compose profile `docling`, no published port). `POST /api/extractions` with JSON `{"key":"<object key>"}` reads the object from the configured RustFS bucket, converts it with Docling, writes the Markdown to `extracted/<key>.md` in the same bucket, and returns it. Calls require `Authorization: Bearer $EXTRACTOR_API_TOKEN` (at least 32 characters, set in `.env`); `/actuator/health` is exempt. Objects are limited to 100 MiB, and more than `EXTRACTOR_MAX_CONCURRENT` (default 2) parallel extractions get `503`; retry later. It does not run ClamAV, so pass only objects that were already scanned. Optional request fields: `"store": false` returns the Markdown without writing it, and `"etag"` makes the extraction fail with `409` unless the object still has that ETag.

When `EXTRACTOR_BASE_URL` is set (`dev_test` sets `http://extractor-service:8080`), rag-service scans each PDF, Office, or image object with ClamAV and then asks the extractor to convert it, sending `store:false` and the ETag it scanned, so the original is not sent to Docling from rag-service. A busy extractor (`503`) is retried by the indexing job like other transient failures. Without `EXTRACTOR_BASE_URL`, rag-service calls Docling directly as before.

#### Ordered environment test runner

`scripts/testing/environment-test.sh` runs the bounded RAG evaluation against
one environment or in sequence:

```sh
sh scripts/testing/environment-test.sh dev_test
sh scripts/testing/environment-test.sh dev_test_2
sh scripts/testing/environment-test.sh preprod_test
sh scripts/testing/environment-test.sh all
```

`dev_test` is deactivated and only runs with `RAG_ALLOW_DEV_TEST=1`; `all`
skips it otherwise. When allowed, it starts the local-model Compose overlay,
runs the small synthetic JUnit evaluation, then stops the stack.
Before `dev_test_2` starts, the runner always tears down the `dev_test` Compose
project and verifies Ollama has no loaded models, including when `dev_test`
was started outside the runner. `dev_test_2` uses its own Compose project and
PostgreSQL/RustFS volumes, validates Infomaniak routes before making provider
calls, and removes its temporary upload and workspace records on completion.
It runs `scripts/testing/live-gate.sh`, so every live suite is executed.
These requests may incur provider charges. The runner stops that stack after
the evaluation.

`preprod_test` only checks and tests an already deployed VM; it never deploys
or changes the remote stack. It requires the SSH alias and remote Compose
directory, a running preprod Traefik service, and the designated preprod
Keycloak test-user credentials exported as `KEYCLOAK_ADMIN_USERNAME` and
`KEYCLOAK_ADMIN_PASSWORD` in the invoking shell. The runner opens an
SSH-forwarded loopback HTTPS tunnel on `RAG_PREPROD_LOCAL_HTTPS_PORT` (default
`8443`; configurable to another unprivileged port), verifies the app responds,
then runs the bounded synthetic provider smoke. For the duration of the test,
the runner allows the exact tunnel callback URI in Keycloak and restores the
original redirect allow-list on exit. The remote smoke removes the temporary
S3 object and workspace records. Keep the provider and login credentials out
of command arguments and logs. If the VM is not deployed/configured, the test fails closed
before provider calls.

#### Optional local `dev_test` gate

The local gate is a manual check, not a Git pre-push hook. Run
`./scripts/testing/pre-push-dev-test.sh` when you want tiered local checks
before pushing. It selects Tier 0 for docs/tests-only changes, Tier 1 for
application or prompt changes, and Tier 2 for ingestion, RAG/retrieval, or
agent paths. It runs the opt-in load regression and installs Playwright's
Chromium browser only when a browser tier requires it. Tier 2 runs the matching
HSLU, RAGAS, or agent evaluation. No Infomaniak live
evaluation is part of this gate. GitHub Actions and repository rules are the
remote checks; configure them separately if pushes or merges must be gated.

The local gate requires `.env`, `.env.dev_test`, Docker Desktop,
an empty owner workspace for browser cleanup-safe tests, and the MLX RAGAS
setup/model cache from `./scripts/local-models/setup-mlx-ragas.sh`. It may take a long time
on first run while Docker images and Docling model artifacts are downloaded.
Local evaluation queries run one at a time to avoid overloading the CPU-based
llama.cpp reranker. The local screening and reranking request timeouts are 10
minutes for slower model workloads. When needed, the gate temporarily stops
Langfuse during HSLU ingestion and RAGAS scoring to leave Docker memory for Docling, then
restores Langfuse even when an evaluation fails.

`preprod_test` is for the designated pre-production VM, not the developer's local Docker stack or the production VM. On that VM, create `.env.preprod_test` from `.env.preprod_test.example`, configure its Infomaniak key/product/models and matching embedding dimension, then validate and update the application service:

```sh
docker compose --env-file .env --env-file .env.preprod_test \
  -f compose.yaml -f compose.langfuse.yaml -f compose.preprod_test.yaml config --quiet
docker compose --env-file .env --env-file .env.preprod_test \
  -f compose.yaml -f compose.langfuse.yaml -f compose.preprod_test.yaml \
  up -d --build rag-service
```

This profile explicitly selects Infomaniak on `rag-service` and requires the provider and Langfuse settings from the VM-only file. Provider credentials use `PREPROD_`-prefixed names so they cannot silently fall back to similarly named values in the VM's common `.env`; Langfuse credentials are also set in `.env.preprod_test` and should be unique to this environment. It can incur provider charges and changes the application service on that VM; run it only against the designated pre-production VM after confirming the target and credentials. Do not copy `.env.preprod_test` to the local machine or commit either populated profile file. The existing VM's current provider configuration is unchanged until this profile is deliberately applied there.

After a confirmed pre-production deploy, set the SSH alias and absolute Compose
checkout path (the SSH alias defaults to `infomaniak`) and export the
preprod-only Keycloak test-user credentials in the invoking shell. Then run:

```sh
sh scripts/testing/environment-test.sh preprod_test
```

Set `RAG_PREPROD_REMOTE_DIR` to the remote Compose checkout and, if needed,
`RAG_PREPROD_SSH_TARGET`/`RAG_PREPROD_SSH_PORT` before running. The smoke
verifies Infomaniak chat, embedding and rerank routing, uploads and indexes one
synthetic text file, asks one answerable and one no-evidence question, then
deletes the temporary uploaded object and workspace records. It is not part of
the manual local gate and can incur provider charges.

### Keycloak test accounts

Besides the administrator, Compose can create up to two non-admin accounts for testing. Set `KEYCLOAK_TEST_USER_1_USERNAME`/`KEYCLOAK_TEST_USER_1_PASSWORD` (and optionally the `_2_` pair) in the ignored `.env`; `keycloak-admin-init` creates them on the next deploy, sets the configured password and makes sure they do not hold the `ADMIN` role. Setting only one value of a pair fails the deploy. `sh scripts/testing/test.sh eval test-users` signs in as the administrator and each test account and checks roles, the personal workspace and that one account cannot reach another's workspace; it makes no model calls and is part of `live-gate.sh`.

### Sign in with GitHub

Keycloak can offer GitHub on its login page. Create a GitHub OAuth app whose callback URL is `<KEYCLOAK_PUBLIC_URL>/realms/rag/broker/github/endpoint`, set `KEYCLOAK_GITHUB_CLIENT_ID` and `KEYCLOAK_GITHUB_CLIENT_SECRET` in the ignored `.env`, and redeploy; details are in `platform-core/auth/keycloak/README.md`. Each environment needs its own OAuth app. Any GitHub account can then sign in and gets a personal workspace without admin rights. `sh scripts/testing/test.sh eval github-login` checks the handover to GitHub.

### Storing preprod settings without editing files on the VM

`scripts/preprod/set-env.sh` writes settings into the `.env` of the preprod release over SSH. It asks for each value with hidden input, sends it on standard input and keeps nothing on the developer machine:

```sh
RAG_PREPROD_REMOTE_DIR=/home/ubuntu/releases/<release>/genai-rag-mvp \
  sh scripts/preprod/set-env.sh KEYCLOAK_GITHUB_CLIENT_ID KEYCLOAK_GITHUB_CLIENT_SECRET
```

Each name replaces its existing line; the file stays private (mode 600). Redeploy preprod afterwards.

### Code quality with SonarQube

A local SonarQube Community server runs as its own Compose project (`compose.sonarqube.yaml`, loopback port 19000, about 3 GB of memory) and does not touch the application stacks:

```sh
sh scripts/quality/sonarqube-up.sh   # start; first run sets the admin password and creates a token
sh scripts/quality/sonar-scan.sh     # ./mvnw verify + analysis of the Java modules and the frontend
```

Generated secrets are stored in the ignored `.env.sonarqube` (mode 600); sign in at `http://127.0.0.1:19000` as `admin` with `SONARQUBE_ADMIN_PASSWORD` from that file. Results appear as two projects, `genai-rag-mvp` (Java, with JaCoCo coverage) and `genai-rag-mvp-frontend` (JavaScript, CSS, HTML, analysed by a scanner container, so no Node.js is needed). `SONAR_SKIP_TESTS=1` reuses existing coverage. It is not part of CI, because the server is local. Stop it with `docker compose --env-file .env.sonarqube -f compose.sonarqube.yaml stop`.

### GitHub CI and deployment

The `CI` workflow runs on pull requests and pushes to `main`. Three jobs run in
parallel: `maven` validates the Compose configuration of every profile and
overlay combination (base, `dev_test`, `preprod_test`, Langfuse) and runs the Maven suite
(including the integration and load test tags), `frontend smoke` runs the
Playwright smoke test with cached browsers, and `build images` builds the
`rag-service` and `frontend` images with Buildx and the GitHub Actions layer
cache. The `verify` job passes only when all three succeed, so it remains the
single required check. CI does not publish images or deploy to
a VM. As of 2026-12-02, the `main` ruleset requires the CI `verify` check and the
three available GitHub Advanced Security CodeQL checks (`Analyze (java-kotlin)`,
`Analyze (javascript-typescript)`, and `Analyze (python)`). An approving
review is not currently required. Keep this summary synchronized with the
GitHub ruleset if its requirements change.

Pre-production remains an operator-managed deployment. Do not configure a
GitHub deployment environment or add deployment credentials until an
automated deployment workflow is explicitly introduced and reviewed. Keep
VM environment files and registry credentials on the VM; never place provider
credentials in workflow inputs or logs.

Each user has a 1 GB (1,000,000,000-byte) S3 object quota and a separate 1 GB indexed-data quota, aggregated across all owned workspaces. The UI shows both totals and lets users delete stored files (including their index) or submit supported files for AI screening and human approval before indexing. Indexed-data usage counts persisted chunk text, embeddings, and full-text search vectors; it does not include PostgreSQL table, WAL, or vector-index overhead.

Copy `.env.example` to `.env` for local development and replace its placeholder credentials. Langfuse is part of both `dev_test` and `preprod_test` through `compose.langfuse.yaml`; it runs Langfuse with dedicated PostgreSQL, Redis, and ClickHouse storage, and stores event/media objects in separate buckets on the existing RustFS service. Keep Langfuse credentials unique to each environment: use `.env` for local `dev_test`, and `.env.preprod_test` on the pre-production VM. The project API keys and their Basic authorization header must match; the encryption key must be 64 hex characters. In local development, start the `dev_test` stack as documented above, then open `http://localhost:3000` and sign in with the local `LANGFUSE_INIT_USER_EMAIL` and `LANGFUSE_INIT_USER_PASSWORD`. On preprod, include `compose.langfuse.yaml` in the Compose commands shown above and reach the Langfuse UI through an SSH tunnel to loopback port 3000. The Langfuse UI remains loopback-bound in both environments. Langfuse does not select or override the AI provider; `compose.dev_test.yaml` selects local Ollama, while `compose.preprod_test.yaml` selects Infomaniak.

Install `mkcert` (`brew install mkcert` on macOS), then run `./scripts/local-development/setup-local-tls.sh` once to create a locally trusted certificate for `app.localhost` and `auth.localhost`. Open `https://app.localhost:4443/` on `dev_test_2` or `dev_test`; sign-in uses `https://auth.localhost:4443/`. The local stacks publish the app on loopback ports 4443 (HTTPS) and 4080 (HTTP, redirects to HTTPS), set by `RAG_HTTPS_PORT`/`RAG_HTTP_PORT` in their env files; `preprod_test` keeps 443/80, so an SSH tunnel to preprod can use 443 on the same machine. Examples below that use `https://app.localhost` without a port apply to preprod; add `:4443` locally. Traefik is the only published app/identity entry point and binds HTTPS on loopback; the app and Keycloak have no direct host-published ports. Local certificates and private keys live under ignored `platform-core/certs/`. Keycloak self-registration is enabled for local development. Compose seeds a `ROLE_ADMIN` account in the `rag` realm using `KEYCLOAK_ADMIN_USERNAME` (default `admin`), `KEYCLOAK_ADMIN_PASSWORD`, `KEYCLOAK_ADMIN_EMAIL`, `KEYCLOAK_ADMIN_FIRST_NAME`, and `KEYCLOAK_ADMIN_LAST_NAME`; use the configured username and password to sign in to the app and Keycloak's admin console. The realm admin account is created on first startup and is not reset when its password is changed later.

The local HTTPS hostnames and proxy topology are intended to mirror a TLS-terminating production reverse proxy; the local `mkcert` certificate is not a production certificate or a production TLS configuration. Trusting mkcert's local CA may require macOS administrator approval; if setup is run non-interactively, run `mkcert -install` in a user Terminal and approve the prompt. Keep production certificate issuance, trusted proxy/firewall rules, Keycloak production mode, and the public issuer/redirect URLs configured for the actual deployment. PostgreSQL, RustFS, and the operational UIs remain loopback-only; Redis, ClamAV, and the model reranker are private to the Compose network.

Set your Infomaniak AI Services API token, product ID, available chat model ID, embedding model, and reranker in `.env`. The selected BGE Multilingual Gemma2 embedding model uses 3,584 dimensions. Chunks store these embeddings as `halfvec(3584)` with the model ID recorded per chunk; retrieval excludes vectors produced by other models. Search combines PostgreSQL full-text and vector results, then reranks up to 20 candidates with the Cohere-compatible reranking endpoint. Infomaniak documents `GET /1/ai` to find the product ID and `GET /2/ai/{product_id}/openai/v1/models` to list chat and embedding models, plus `/2/ai/{product_id}/cohere/v1/models` to list rerankers.

The configured embedding dimension must match both the selected model's vector output and the PostgreSQL `halfvec` column. This pgvector halfvec HNSW index supports at most 4,000 dimensions. Changing dimensions requires a compatible schema migration, followed by re-embedding indexed chunks; changing the embedding model also makes vectors recorded under the previous model stale. Embedding reindex updates vectors without changing chunk boundaries. Approved-text chunking is configurable in `.env` with `RAG_CHUNK_SIZE` (default 800 estimated CL100K tokens) and `RAG_CHUNK_OVERLAP` (default 100); overlap must be smaller than chunk size. Choose values within the selected embedding provider's per-input token limit. RAG also enforces at most 10,000 chunks, 10 million total chunk characters, and a 32 MiB staged chunk-artifact limit, so high overlap or unusually large chunks can still make a document exceed indexing limits. Changes apply to newly processed documents; reprocess existing documents to change their chunk boundaries.

The private GUI keeps a workflow-grouped **Models in use** disclosure above the separate **System details** map. It lists configured provider/model routing for indexing, search and answer, agent planning, and audio/video transcription; local Ollama chat and planner entries also show the configured context-token limit. Its expanded/collapsed state is remembered for the browser session. Signed-out, loading, and error states are explicit, and a failed configuration load offers retry instead of leaving stale model values visible. A single note clarifies that availability is not live-checked. Data-destination and privacy details remain in **System details**. The system map explains the full text path: extracted text is screened before approval; rag-service splits approved text into chunks using the configured CL100K token limit and overlap and stages the ordered chunk artifact in RustFS, then embeds each chunk in-process and stores its text, vector, and model ID in PostgreSQL/pgvector and the full-text index, while the original upload remains in RustFS. At query time the same embedding model vectorizes the question, PostgreSQL combines lexical and vector retrieval, a reranker receives the question and candidate passage text, and the answer model receives the question plus selected passages. The grounding checker receives the question, draft answer, and passages. Agent planning receives the question and up to 100 workspace document IDs/names/types, not document contents. Optional invoice extraction receives the selected document text.

The same GUI section identifies the configured provider and its data destination. Infomaniak text-provider calls use limited pattern masking for detected emails, phone numbers, and Luhn-valid payment-card numbers; this is not comprehensive anonymization, and media sent to Infomaniak Whisper is not redacted. Local Ollama requests go to the configured Ollama URL; most text inputs (including embeddings and answers) are sent without PII masking, while document screening applies only the same limited pattern masking. When `RAG_OLLAMA_TRANSCRIPTION_PROVIDER=mlx-whisper`, original media is sent to the local MLX Whisper service on the Mac host, not Infomaniak. If `RAG_OLLAMA_RERANK_PROVIDER=infomaniak`, reranking questions and passages are sent to Infomaniak with the same limited pattern masking. Offline mode uses deterministic demo components and makes no model calls for ordinary indexing, search, or chat; if the optional local Ollama planner is enabled, it receives the question and document metadata only.

With `RAG_PROVIDER=infomaniak`, agent planning uses the separately configurable `INFOMANIAK_AI_AGENT_PLANNER_MODEL` (default `google/gemma-4-31B-it`); answer generation and invoice extraction continue using `INFOMANIAK_AI_CHAT_MODEL`. The planner model must be available to the AI product and support JSON Schema structured output. Change the planner model independently if needed; the application does not silently fall back to the answer model if planning fails.

Infomaniak provider calls have configurable bounded concurrency and timeouts: `RAG_PROVIDER_MAX_CONCURRENT_CALLS` defaults to 8 per application process across chat, structured chat, embeddings, reranking, and transcription HTTP requests; saturation fails fast with HTTP 503 rather than queueing more provider work. `INFOMANIAK_AI_REQUEST_TIMEOUT_MS` (60,000), `INFOMANIAK_AI_CONNECT_TIMEOUT_MS` (10,000), and `INFOMANIAK_AI_READ_TIMEOUT_MS` (60,000) bound provider requests; `INFOMANIAK_AI_MAX_RETRIES` defaults to 1 (allowed 0–5). OpenAI-compatible chat/embedding use the request timeout for connect/read/write/call; reranking and transcription use the separate connect/read limits. Whisper's `INFOMANIAK_AI_TRANSCRIPTION_TIMEOUT_MS` (300,000) is an overall deadline for submit, polling, and download; each transcription HTTP request is capped by the remaining time. Authenticated users can inspect low-cardinality provider and indexing executor metrics at `/actuator/metrics`, including call latency/counts, provider errors/rejections, worker queue depth/capacity, and completed queries by outcome (`rag.query.outcomes` tagged `no_evidence`, `ungrounded`, `answered`, `cached`). The JDBC pool is sized explicitly with `RAG_DB_POOL_MAX_SIZE` (default 20 per replica) to cover parallel retrieval searches, the indexing workers, and uploads that hold a connection while writing to S3; keep replicas × pool size below PostgreSQL `max_connections`. The indexing executor remains bounded at two workers and 100 queued tasks; when full, a newly submitted job is recorded as failed and the API returns `503 Service Unavailable` instead of claiming acceptance. Persisted queued jobs that do not fit during startup recovery remain queued and are retried as executor capacity becomes available. Recovery fetches bounded batches while excluding already-dispatched job IDs, avoiding a full-backlog load or repeated scans of accepted tasks. Synchronized dispatch reservations serialize concurrent recovery and API submissions so an API request cannot mistake an in-progress rejected dispatch for acceptance.

Compose exports OpenTelemetry traces over authenticated OTLP/HTTP to `http://langfuse-web:3000/api/public/otel/v1/traces` in both `dev_test` and `preprod_test`. Traces include HTTP requests and nested agent planning, retrieval, reranking, answer/grounding, and indexing spans. Indexing jobs persist their W3C trace context so asynchronous reading/parsing, screening, owner approval, and post-approval indexing remain in the originating trace, including after application restarts. Custom span attributes contain operation names, outcomes, and counts, not query/document text or workspace IDs; do not add sensitive content to spans. Langfuse persists data in its dedicated PostgreSQL and ClickHouse volumes and uses separate event/media buckets in RustFS. Its self-hosted services add resource overhead and may compete for memory with Ollama and MLX models in local development. Sampling defaults to 100%; adjust `RAG_TRACING_SAMPLING_PROBABILITY` between 0 and 1 for higher-volume deployments. A natively run application should enable the `langfuse` Spring profile, set `LANGFUSE_OTEL_AUTHORIZATION` to its Langfuse project authorization value, and use `RAG_OTLP_TRACING_ENDPOINT=http://localhost:3000/api/public/otel/v1/traces`.

LangSmith is an optional cloud OTLP destination. To use it instead of the
self-hosted stack, set `LANGSMITH_API_KEY` (and optionally `LANGSMITH_PROJECT`)
in the ignored `.env` file, then start `dev_test` with the LangSmith overlay
instead of the Langfuse overlay:

```sh
docker compose --env-file .env --env-file .env.dev_test \
  -f compose.yaml -f compose.langsmith.yaml -f compose.dev_test.yaml \
  up -d --build
```

The overlay routes both application services to LangSmith's OTLP endpoint and
enables the `langsmith` Spring profile; do not combine the two tracing
overlays. Traces include operational span metadata, not prompts, answers, or
document excerpts. The standard Maven/CI tests and default Compose setup remain
offline from LangSmith and do not require a key.

RAG query caching uses private Redis as a shared L2 cache across application replicas, with a bounded in-process L1 cache. `RAG_CACHE_MAX_ENTRIES` (default 1,000) bounds each local cache; `RAG_CACHE_TTL_SECONDS` (default 300, maximum 3,600) sets expiry in both layers. Redis memory is capped by `RAG_CACHE_REDIS_MAX_MEMORY` (default 128 MiB) and evicts least-recently-used entries when full. Query embeddings are keyed by model ID and exact search text. Grounded answers are keyed by workspace, effective question/profile, the exact ordered source citations, and generation context including document statistics; retrieval and reranking still run for every request, so changed evidence cannot reuse an old answer. Only answers that pass grounding verification are cached; empty retrieval, failed provider calls, and ungrounded answers are not. Cache contents are shared across app replicas but are not persisted across Redis restarts; entries can contain query text, source excerpts, embeddings, and answers in memory until expiration or eviction. App-to-Redis connection and command timeouts default to 500 ms (`RAG_CACHE_REDIS_CONNECT_TIMEOUT`, `RAG_CACHE_REDIS_TIMEOUT`). If Redis is unavailable, the app logs and counts the cache failure, continues with its local cache, and still performs normal retrieval/answer generation. Cache hit/miss/eviction/error counters and local entry gauges are exposed through authenticated `/actuator/metrics`. Provider-side prompt caching is not explicitly configurable through the documented Infomaniak API; any automatic model/provider caching is opportunistic and not guaranteed.

The GitHub Actions `CI` workflow runs the Maven suite and image build for pull requests and pushes to `main`; it does not call external model providers, publish images, or deploy. Optional live Infomaniak evaluations are available through the JUnit commands documented above and may incur provider charges.

The upload API accepts batches of up to 100 files, with a maximum of 100 MiB per file and 500 MiB total per batch. PDF, Office, and image uploads require a healthy local Docling service; upload validation probes `/health` and returns `503` before storing the file if Docling is unconfigured or unavailable. Before extracting or transcribing an uploaded file, the indexing worker scans its original bytes with the private ClamAV service. Malware detections and scanner outages both block the job; detected files remain stored but are not sent to AI or indexed, and an administrator should restore scanning before retrying. Files that pass the scan are extracted (and supported audio/video is transcribed by the configured service), screened with the configured provider's screening model, and placed in a workspace review queue. Extracted text or transcripts may contain up to 5 million characters. Every document requires explicit approval by the workspace owner. Screening returns indicator categories, exact source quotations, extracted-text locations where available, and uncertainty or missing context. It does not classify a document as fraudulent or safe; inspect the original and verify important claims with a trusted source before approval. Antivirus reduces malware risk but does not detect every threat, and approved text may still contain false claims.

Extracted text/transcripts are sent to the configured screening provider in overlapping windows of at most 100,000 characters; this permits screening up to the 5-million-character document cap while retaining source-relative finding offsets. Large documents may require about 50 model requests, increasing cost and processing time. Provider PII masking applies to Infomaniak text requests. A screening response that fails strict validation or a transient 502/503 provider response is retried once within the screening attempt; repeated invalid output still fails closed. Durable indexing-job retries apply only to transient network/provider failures as described below. The model returns evidence but not locations; the application matches quotations against each submitted window, allowing PDF line-wrap hyphenation and whitespace normalization while retaining the exact source span and an excerpt-relative location before approval. Supported audio/video uploads (AAC, FLAC, M4A, MP3, MP4, OGG/Opus, WAV, WebM, and WMA) are sent to the configured transcription service only after ClamAV accepts the original file. With `RAG_PROVIDER=infomaniak`, media is sent to Infomaniak's asynchronous Whisper endpoint; with `RAG_PROVIDER=ollama` and `RAG_OLLAMA_TRANSCRIPTION_PROVIDER=mlx-whisper`, it is sent to the local MLX Whisper service on the Mac host. Original media sent for transcription is not redacted. Docling is restricted to 100 MiB inputs and 200 PDF pages with one worker; synchronous conversion can wait up to 300 seconds, and the app allows 310 seconds for the response. Its response is capped at 40 MiB and the app enforces the extracted-text limit. This limits common resource use but is not an OS-level parser sandbox or a strict CPU-time limit. In offline mode AI screening and transcription are unavailable, and screening fails closed; ClamAV scanning remains active. MOV/M4V are not accepted because they are unsupported by the transcription flow. Antivirus is an additional malware check, not a guarantee that a file is safe.

The review queue records upload identity/time for files uploaded through the app, screening time and findings, the user who submitted the screening request, the approving/rejecting user and time, and the resulting indexed document ID/time. Extracted text is retained only while awaiting review or processing, and is cleared after completion, rejection, or failure. Screening jobs resume after restart; a job interrupted during Whisper transcription fails rather than resubmitting media automatically. Each processing attempt holds a PostgreSQL lease (`RAG_INDEXING_LEASE_DURATION`, default 2 minutes) that its instance renews every `RAG_INDEXING_LEASE_RENEWAL_INTERVAL` (30 seconds). Startup and a periodic sweep (`RAG_INDEXING_LEASE_RECOVERY_INTERVAL`, 30 seconds) reclaim only jobs whose lease has expired, so a rolling restart never takes over another instance's in-flight job; a crashed instance's jobs resume after the lease expires. The attempt number fences every job-state write, so a worker that lost its lease stops without failing the job or deleting artifacts the newer attempt needs.

Indexing retries are persisted in PostgreSQL. Transient network failures and provider HTTP 429/5xx responses retry with a 5, 10, and 20 second exponential delay, for at most four processing attempts; exhausted transient failures enter `DEAD_LETTER`, while permanent failures remain `FAILED`. Malware detections, validation errors, and other non-transient failures are not retried. Whisper-stage failures are not automatically resubmitted to avoid duplicate media transcription. The files and indexing-job views show retry-wait and dead-letter status; job responses include the attempt count and next scheduled retry.

Uploads and text/S3 indexing endpoints accept an optional `Idempotency-Key` header (1–200 visible ASCII characters). Keys are scoped to workspace and caller; a repeated key with the same request replays the prior upload/job, while reusing it for different input returns `409 Conflict`. Only a SHA-256 hash of the key and a request fingerprint are stored. If S3 accepts an upload but its database registration or surrounding transaction fails, the app attempts to delete the newly written object and preserves the original database error; a cleanup failure is logged and attached to that error.

The local model provider defaults to `offline` when no `.env` is loaded, so automated tests need no credentials or provider calls. Its hash-based embeddings, pass-through reranker, and canned chat response are a smoke-test fallback, not semantic retrieval. With the example `.env` configured, `RAG_PROVIDER=infomaniak` selects Infomaniak for chat, embeddings, and reranking. Offline mode keeps deterministic planning unless `RAG_OFFLINE_AGENT_PLANNER=ollama` explicitly enables a local Ollama model for agent planning only; chat, embeddings, and reranking remain deterministic. Configure `RAG_OFFLINE_AGENT_PLANNER_BASE_URL` (default `http://host.docker.internal:11434` for the Compose app), `RAG_OFFLINE_AGENT_PLANNER_MODEL` (default `gemma4:31b`), and `RAG_OFFLINE_AGENT_PLANNER_TIMEOUT_MS` (default `180000`). Planner generation is capped at 512 tokens. Pull that model in Ollama first. For a natively run app, set the base URL to `http://localhost:11434`; in Docker, use an address reachable from the app container and ensure Ollama accepts connections from it. The planner sends the question and indexed filenames/types—not document contents—to the configured Ollama endpoint. A selected Ollama endpoint failure returns `503 Service Unavailable`; it never silently falls back to deterministic planning.

For local chat, embeddings, and reranking, `dev_test` sets `RAG_PROVIDER=ollama`, `RAG_OLLAMA_CHAT_MODEL=gemma4:e2b-it-qat`, `RAG_OLLAMA_EMBEDDING_MODEL=embeddinggemma:300m`, `RAG_OLLAMA_RERANK_PROVIDER=llamacpp`, and `RAG_EMBEDDING_DIMENSIONS=768`. Reranking uses the Hugging Face `paulalesius/Qwen3-Reranker-0.6B-GGUF` Q6_K GGUF served locally by the private `llama.cpp` Compose service; no reranking query or passage is sent to Infomaniak. Gemma handles local chat generation, agent planning, document screening, invoice extraction, and evidence-grounding checks. The local Ollama Qwen tag is not supported by the `/api/generate` scoring implementation; do not download or use it for reranking. Both models run on CPU in the `ollama` container; dev_test sets `RAG_OLLAMA_CONTEXT_TOKENS=8192` to bound memory. EmbeddingGemma produces 768-dimensional vectors. Ollama chat, grounding, screening, and planning requests use `RAG_OLLAMA_CONTEXT_TOKENS` (default 32,768; allowed 1,024–131,072); actual usable context depends on the selected model and available system memory. The app caps answer generation at 1,024 tokens and structured planner output at 512 tokens. In `dev_test`, the app uses `http://ollama:11434`; for a natively run app use `http://localhost:11434`. Changing embedding models or dimensions invalidates existing vectors; submit the workspace's embedding-reindex job before expecting existing documents in semantic search. Existing chunk boundaries are retained by embedding reindex; to apply the 800-token limit to already indexed content, reprocess those documents. In `dev_test`, audio/video uses the `whisper` container (`http://whisper:18766`); other Ollama configurations can disable transcription, in which case media uploads requiring transcription fail explicitly.

After signing in, each user receives a private personal workspace. Create additional private workspaces in the UI; workspaces are accessible only to their owner. Indexed documents are listed persistently for the selected workspace, including each document’s indexed chunk count. All document retrieval, embedding reindexing, uploads, and job status lookups are scoped to the selected workspace. The UI handles browser session security and CSRF automatically. API clients can authenticate with Keycloak-issued Bearer access tokens and select a workspace with `X-Workspace-ID`; workspace ownership is checked on every request.

The API accepts OIDC login sessions for the browser and JWT Bearer tokens for API clients; Basic authentication is not enabled. Keycloak maps realm roles to Spring authorities (`USER` and `ADMIN`), while PostgreSQL workspace membership remains the authorization source for tenant data. Admins use their personal workspace by default, like other users. Security protections include a same-site CSRF cookie/token for browser POST requests, a restrictive Content Security Policy, anti-framing and MIME-sniffing headers, and rate limits. Uploads are checked against file signatures or strict UTF-8 before being written to object storage; the supplied MIME type is not trusted. The in-memory rate limiter is intended for this single-instance deployment. Compose ports bind to loopback; before exposing the service, configure TLS at a trusted reverse proxy, restrict proxy access to the app, and configure Keycloak's hostname, redirect URIs, and secrets for that deployment.

For non-browser API use, obtain a Keycloak access token through an OAuth2 Authorization Code + PKCE flow (direct password grants are disabled), and set `ACCESS_TOKEN` and `WORKSPACE_ID` to the token and an assigned workspace UUID. Uploads must use a workspace-prefixed S3 key such as `uploads/$WORKSPACE_ID/notes/notes.pdf`. Then request screening with `POST /api/indexing-jobs/s3` (the bucket comes from `S3_BUCKET`):

```json
{"key":"uploads/$WORKSPACE_ID/notes/notes.pdf"}
```

The endpoint returns `202 Accepted` and a job ID. Check progress with `GET /api/indexing-jobs/{id}`. Once the job reaches `AWAITING_APPROVAL`, inspect the quoted indicators, category, source location, and uncertainty or missing information, then call `POST /api/indexing-jobs/{id}/approve` or `/reject`. The result is not a fraud/safety verdict. Only approval starts indexing; all ingestion endpoints (`POST /api/indexing-jobs` for text and `POST /api/indexing-jobs/s3` for stored files) use this same review gate. The former `POST /api/documents` and `POST /api/documents/s3` aliases have been removed. Original S3 files are scanned with ClamAV before extraction or transcription; detections and scanner outages block the job before AI screening. Completed jobs include the indexed chunk count and document ID; failed jobs expose an error message. Jobs are persisted in PostgreSQL and resumed after an app restart. PDF, Office, and image extraction use the local Docling service.

The UI separates asking questions from document operations. The private `/files` Document library provides workspace-scoped upload, search and status/type filters, bulk screening and deletion, review/approve/reject, retry of failed jobs, invoice extraction, exact-paragraph document comparison, and deletion. It shows original/index storage usage, durable indexing status, retry timing, screening evidence and uncertainty, activity timestamps, and paged access to indexed text chunks. Text/Markdown/CSV, PDF, Office documents, images, and supported audio/video expose only relevant actions; PDF, Office, and image extraction use Docling, while audio/video transcription uses the configured service, which is shown in **Models in use**. The page shell is public to present a helpful sign-in state, but file data and actions use authenticated, workspace-scoped APIs. Its sign-in action returns the user to `/files` after login. The library does not yet preview or play original binary files; it shows indexed extracted text where available. The chat page keeps a small navigation route to the library while retaining its current knowledge panel for convenience. The system map shows sign-in and workspace authorization, the ClamAV scan before extraction/transcription, evidence-only AI screening and its configured model, required owner approval, question answering, agent orchestration, optional document workflows, and the application, storage, AI, and operations components. The demo and private UI share an original, responsive RAG diagram that places token-by-token model generation between evidence retrieval and application-level grounding/source checks; it is conceptual, not a live token trace, and credits the LinkedIn post that inspired the topic. Empty-chat guidance changes based on whether files are uploaded, being processed, awaiting approval, or indexed; source-less answers explicitly state that no supporting passages were returned. After sign-in the UI displays configured provider/model IDs. The demo and private workspace adapt to mobile screens, with touch-sized controls and safe-area spacing for iPhone.

The `/how-it-works` page is a one-screen map of both flows: indexing (upload, virus scan, text extraction, screening, review, chunking, embedding, index) and answering (sign-in and workspace, optional planner, search, rerank, answer, grounding check, answer with sources). Selecting a step shows what happens there, what can go wrong and how you would notice. Signed-in users see the configured models and services from `/api/pipeline-info`; anonymous visitors see the general map. The public demo uses the same map with a prepared path and one prepared failure. Its Ops figures are fictional examples, not application measurements. The map shows configuration, not recorded events or live service health. Step texts live once in `frontend-service/public/how-map.js`.

The `/ops` page reports helpful feedback, median and p95 execution time, and the share of recorded query attempts that complete in the selected workspace over a rolling 7, 30 or 90 days, including sample sizes. Feedback is not a correctness measurement; completion includes refusals and cached answers and is not uptime. Measurements begin after the feature is enabled, exclude requests rejected before execution and may be incomplete if recording fails. Cost per query is an estimate from the provider price table, not an invoice: every provider call made while a query runs is tagged with that query. The median and mean cover only queries whose calls all succeeded once with known tokens and prices; the note shows how many calls lack a price, in which case the true cost is higher. Queries recorded before this attribution existed are not counted. The page also shows current retrieval settings, prompt versions and up to 50 recorded improvement events; this is not a complete change history. Workspace members can triage down-votes and recorded failures, maintain incident notes and select known stages for the debrief map. Newly recorded generation failures link to their diagnostic while it is retained; failures before generation and older failures may not have one. Notes persist until the workspace is deleted and may outlive their source signals; do not put secrets or sensitive excerpts in them. See the limitations and manual incident workflow in `docs/operations.md`.

The assistant puts chat before the explanatory sections and shows browser-observed
duration, source count and available model/cache metadata with each answer.
When an answer has a diagnostic ID, its diagnostic view highlights only
recorded generation and grounding information on the shared map. Unmarked steps
are unknown rather than necessarily skipped. New diagnostics measure search
(including preparation, embeddings and deduplication), reranking, answer and
grounding durations when recorded; older records and other stages lack timings.

LLM safeguards are layered and intentionally scoped: question sizes are bounded; an optional comma-separated `RAG_GUARDRAILS_DENIED_TOPICS` policy rejects matching questions before agent planning or retrieval; Infomaniak text-provider requests redact detected email addresses, formatted phone numbers, and Luhn-valid payment-card numbers from embedding, reranking, planner, answer, and structured-extraction inputs, and the same patterns are masked in generated answers. This is pattern-based masking, not comprehensive PII detection; original documents remain stored and may be shown in workspace source excerpts, and media sent for Whisper transcription is not redacted. Retrieved passages are marked untrusted; planner and invoice output are strictly validated; agent tools are read-only and workspace-scoped, with at most three searches per run. Infomaniak chat completions have a configurable `RAG_GUARDRAILS_MAX_COMPLETION_TOKENS` limit (default 512), and a second structured model call checks answer grounding, abstaining when support is not confirmed. These controls do not provide general-purpose moderation or guarantee factuality; a model-based verifier can still make mistakes. Request limits are in-memory (30 direct queries and a configurable agent-run limit, default 30 per minute per client address, each counting plain and streamed requests together, plus a 300-request global-per-client window), not distributed. Set `RAG_AGENT_QUERY_RATE_LIMIT_PER_MINUTE` to tune the agent route. Completion-token limits do not cap prompt, embedding, reranking, or transcription usage and are not a monetary spending cap. The offline provider uses a deterministic passage-membership check instead of a model verifier. Agent tool approval is not needed for the current read-only tools; add it before introducing write-capable or high-impact actions.

The demo and private UI explain model-based extraction as a pattern for returning typed fields, computing values from supplied facts, and estimating or forecasting outcomes. This application does not currently use a separate extraction-model service: its document workflow extracts text, indexes passages, retrieves evidence, and generates answers with the configured provider. Typed output and constraints are not correctness guarantees; validate extracted values against source evidence, especially before consequential actions.

The private UI also offers optional invoice-field extraction for stored text, Markdown, CSV, and readable PDF files. It returns supplier, invoice number, invoice/due dates, currency, and total together with a source quotation for each non-null value. Extraction uses the configured Infomaniak chat model with strict JSON Schema output and does not change the RAG index; the selected model must support JSON Schema output. Offline mode reports that the feature is unavailable. Each document is limited to 100,000 extracted characters. The API endpoint is `POST /api/documents/extract-invoice` with `{"key":"uploads/<workspace-id>/<file>"}` and the usual authenticated workspace context. Provider output is validated for exact fields, types, dates, decimal values, quoted evidence, duplicate keys, and trailing JSON. Review results before using them; this is not accounting advice or an approval workflow.

The private UI also supports workspace-scoped folder uploads, opening the indexed passage for a retrieved quotation, and comparing two stored text, Markdown, CSV, or readable PDF files. Source context is read from the workspace-scoped index, so opening a transcript does not submit its media for transcription again. Folder structure below the selected root is retained in object keys. Document comparison reports exact added and removed paragraphs; it is not a semantic or line-by-line diff, and files must contain extractable text. The chat UI offers general, support, procedure, and summary answer profiles; profiles guide answer phrasing but do not alter retrieval or guarantee correctness. Invoice extraction flags an earlier due date or a missing total/currency pair for review, but it does not reconcile tax or line-item arithmetic. Answer feedback is summarized within the active workspace as helpful/not-helpful submissions; this user sentiment is not a measure of factual accuracy.

Agentic research is enabled by default in the private chat UI and can be changed in the collapsible search options. The application developer—not the LLM—selects the model and defines the harness: prompts, available actions, validation, and execution. The planner can propose only a bounded plan; backend code validates it, enforces workspace authorization, and executes the allowed read-only actions. With Infomaniak, the planner uses the separately configurable Gemma 4 31B IT model by default and structured output to select up to three focused searches or request an exact comparison of two indexed text, Markdown, CSV, or PDF documents; final answers continue using the configured chat model. For offline mode, set `RAG_OFFLINE_AGENT_PLANNER=ollama` to use local Ollama (default model `gemma4:31b`) for planning only; this setting does not enable AI chat, embeddings, or reranking. Ollama receives the question and the active workspace's indexed document IDs, filenames, and types, but not document contents. Its JSON-schema output is validated by the same strict planner checks. A local planner request failure returns `503 Service Unavailable`, and there is no silent fallback. Otherwise offline planning remains deterministic and uses one fixed search query without a model-provider call. Regular chat bypasses the agent planner. Planner JSON is checked server-side for exactly the required fields, valid JSON types and bounds; duplicate fields, trailing values, unknown/missing fields, and malformed JSON are rejected. The backend verifies comparison IDs refer to two different, indexed, comparable documents in the active workspace before invoking any search or comparison; invalid plans fail with `502 Bad Gateway`. It receives metadata for at most 100 indexed documents in the active workspace. Search results are deduplicated and reranked against the original question; answers include source passages and a collapsed trace of planning, tools, comparison, and answering. The UI's trace now adds a concise, deterministic summary of the planned searches and returned source count before the detailed tool trace and source cards. This explains observable application actions, not the model's private reasoning or reasoning tokens. This first agent is read-only: it cannot modify/delete documents, run SQL, or trigger invoice extraction/transcription. The run is bounded to one planning call, at most three searches, one optional comparison, and one answer. The authenticated endpoint is `POST /api/agent/query` with the same `question`, `source`, `documentType`, and `assistantMode` fields as `POST /api/query`; it returns `answer`, `sources`, `steps`, optional `comparison`, and `maxSteps`. `POST /api/agent/query/stream` and `POST /api/query/stream` take the same bodies and answer with server-sent events: `step` (a completed agent step), `draft` (`{"text":...}`, answer text as it is generated, before the grounding check), then one `result` (the same JSON as the non-streaming endpoint) or `error` (`{"status","message"}`). The draft is not the answer: if grounding fails, `result` carries the abstention text instead, and the UI replaces the draft with it. A query that fails before any event is sent returns its normal HTTP error. Ollama and Infomaniak produce the draft piece by piece; offline mode sends it in one piece. Infomaniak output is redacted as it streams: text is released word by word, and anything that could still become part of an e-mail address, phone number or card number is held back until it is complete, so the pieces add up to exactly the redacted answer. A cached answer has no draft. The chat UI uses the streaming endpoints. Structured planner failures are surfaced rather than silently replaced by an unsafe fallback.

The public demo is a self-contained showcase with fictional documents and prepared example answers matched by keywords; it makes no API or model-provider calls, stores nothing, and is separate from authenticated workspaces. The frontend selects the demo page for its configured demo hostname. Public hostname routing is deployment-specific and is not included in the Compose stack; the private application continues to require sign-in for workspace APIs.

Alternatively, enqueue text directly with `POST /api/indexing-jobs`:

```json
{"source":"notes.txt","text":"PostgreSQL stores relational data and supports extensions."}
```

For API requests, send the bearer token and workspace header. Browser clients using the OIDC session instead must preserve the `XSRF-TOKEN` cookie and send its value in `X-XSRF-TOKEN` for state-changing requests; the built-in UI does this automatically.

```sh
curl -H "Authorization: Bearer $ACCESS_TOKEN" -H "X-Workspace-ID: $WORKSPACE_ID" \
  -H 'Content-Type: application/json' \
  -d '{"source":"notes.txt","text":"PostgreSQL stores relational data and supports extensions."}' \
  https://app.localhost/api/indexing-jobs
```

After owner approval, rag-service splits text into ordered chunks using `RAG_CHUNK_SIZE` (default 800) and `RAG_CHUNK_OVERLAP` (default 100) estimated CL100K tokens, then stages them in RustFS. It then completes Data Preparation in-process: it embeds chunks in batches of at most 100 with the configured embedding model and writes the chunk text and vectors to pgvector. Retrieval is handled (`retrieval` package) and Generation (`generation` package: context augmentation, LLM answer, grounding check, answer cache, and sources); `RagService` only orchestrates the two stages. Token counts are estimates using the CL100K encoding and may differ from the embedding model's tokenizer. Hybrid search reranks up to 20 candidates and passes up to five passages to answer generation.

Search query strings and document filters are passed to PostgreSQL as bound values, not interpolated into SQL. Query with `POST /api/query`: `{"question":"What stores relational data?"}`. PostgreSQL full-text search (`simple` configuration and GIN index) retrieves exact terms, while pgvector retrieves semantically similar chunks; reciprocal rank fusion combines their rankings, then the reranker orders candidates using the question and passage text. Up to five passages become answer context. The reranker selects candidates but does not write or fact-check the answer; deterministic offline mode keeps the retrieval order. Separately, before indexing approval, the structured-output document-screening classifier can flag quoted text for review (for example, impersonation, payment redirection, credential requests, suspicious links, or malware/executable delivery) and state uncertainty. The app validates each quote against the screened text and derives its location. These are review cues, not a fraud/safety verdict; no findings do not establish safety, and owner approval remains required. Screening is unavailable in offline mode and fails closed. To generate embeddings for chunks whose recorded model differs from the active model, call the authenticated endpoint:

```sh
curl -X POST -H "Authorization: Bearer $ACCESS_TOKEN" \
  -H "X-Workspace-ID: $WORKSPACE_ID" \
  https://app.localhost/api/documents/reindex-embeddings
```

The response contains a job ID; poll `GET /api/indexing-jobs/{id}` with the same Bearer and workspace headers until `COMPLETED` or `FAILED`. Reindex jobs only process chunks in the selected workspace with missing or stale model versions and are safe to retry. Reindexing can switch models only at the same vector size. The `chunks.embedding` `halfvec` column gets its dimension from `RAG_EMBEDDING_DIMENSIONS` at the first Flyway migration (default 3584 for Infomaniak BGE; set 768 for Ollama EmbeddingGemma before the first start). At startup, rag-service compares the stored dimension with the active provider (`RAG_OLLAMA_EMBEDDING_DIMENSIONS` for Ollama, otherwise `RAG_EMBEDDING_DIMENSIONS`). If they differ, it refuses to start. To change the dimension, recreate the database volume and reindex. Requests are validated; blank and oversized input is rejected.

Run tests with `./mvnw test`, or use the friendly wrapper `./scripts/testing/test.sh` to
select a suite by tag. Tests are grouped with JUnit 5 `@Tag` annotations and
selected through Maven profiles:

| Command | Runs |
| --- | --- |
| `./mvnw test` (default) | Everything except `integration` and `load` |
| `./scripts/testing/test.sh unit` / `./mvnw -Punit test` | Fast unit tests only |
| `./scripts/testing/test.sh integration` / `./mvnw -Pintegration test` | Testcontainers-backed store, storage-quota, and full-context pipeline tests (needs Docker) |
| `./scripts/testing/test.sh security` / `./mvnw -Psecurity test` | OIDC/CSRF/authorization tests |
| `./scripts/testing/test.sh error` / `./mvnw -Perror test` | Fail-closed and error-propagation tests |
| `./scripts/testing/test.sh negative` / `./mvnw -Pnegative test` | Rejection/validation tests |
| `./scripts/testing/test.sh load` / `./mvnw -Pload test` | Concurrent RAG load regression |
| `./scripts/testing/test.sh all` / `./mvnw -Pall test` | Every suite, including load |
| `./scripts/testing/test.sh frontend` | Browser smoke test of the static frontend against a stubbed backend (needs a Playwright Chromium) |

`./scripts/testing/test.sh` forwards any extra arguments to Maven (for example
`./scripts/testing/test.sh unit -Dtest=RagServiceTest`). ArchUnit enforces package
dependency boundaries, cycle-free slices, and the RAG stage direction
(`preparation` → `retrieval` → `generation`, with no backward dependencies).
Application code outside the stages is grouped by feature: `service` holds the
query and agent orchestration, `improvement` the feedback and self-improvement
loop, and `document` the read-side document features (content, comparison,
invoice extraction); the stages must not depend on the two feature packages. PostgreSQL integration tests use a
disposable Testcontainer and are skipped when Docker is unavailable.
`RagPipelineContextIntegrationTest` starts the whole application with the
offline models, real Flyway migrations, and in-memory object storage, then
walks one document through upload text, screening, approval, indexing,
retrieval, and a cited answer, and checks workspace isolation.

`./mvnw verify` writes a JaCoCo report to
`rag-services/rag-service/target/site/jacoco/` and fails below the coverage
floors set in the root `pom.xml`: 73 % lines / 56 % branches for the default
run and 85 % / 65 % with `-Pall` (the CI run, which uploads the report as the
`jacoco-report` artifact). The floors cover `rag-service` only; raise them when
coverage rises. Each run is measured on its own. Profiles that select a single
test group (`unit`, `integration`, `security`, `load`, `error`, `negative`)
write the report but do not enforce the floors.

The `Frontend*SmokeTest` classes (in `tests/rag-evaluation`, tag `frontend`) load the
demo, Files, and Assistant pages in headless Chromium. A loopback server
serves `frontend-service/public` with the response headers from
`frontend-service/nginx/security-headers.conf` and answers `/api/` with fixed
JSON, so an inline script or style that the deployed Content-Security-Policy
would block fails the tests. They check rendering, the anonymous sign-in state,
and that state-changing calls carry the CSRF token and workspace header. It
also runs a dependency-free accessibility audit on each page, signed in and
anonymous: document language and title, one `main` landmark, an `h1` without
skipped heading levels, unique ids, image `alt` text, and accessible names for
visible form controls, buttons, links, and summaries. This is a subset of
WCAG, not a full axe-core audit. It does not start the application, so it cannot detect a mismatch between the
stubbed JSON and the real API. Install the browser once with
`sh scripts/testing/install-playwright-browser.sh`; CI runs the test after the
Maven suite.

The upload and indexing-job store integration tests exercise persisted
upload/idempotency metadata, workspace-scoped job review/approval/completion,
and retry/recovery against PostgreSQL. All PostgreSQL integration tests build
their schema by running the real Flyway migrations. The small
deterministic retrieval evaluation corpus is in
`src/test/resources/retrieval-evaluation.json`; its integration test checks
Recall@5 ≥ 1.0 and MRR ≥ 0.75. It exercises lexical and vector retrieval only,
not live model answer quality.

For an end-to-end evaluation with **local models only** (deactivated; prefix
the commands with `RAG_ALLOW_DEV_TEST=1`), start the local
`dev_test` Compose stack as documented above. Install the Playwright browser
once with `sh scripts/testing/install-playwright-browser.sh` when running
browser suites, then invoke JUnit through the test wrapper:

```sh
sh scripts/testing/test.sh eval rag-local
sh scripts/testing/test.sh eval agent-local
sh scripts/testing/test.sh eval local-model-browser
sh scripts/testing/test.sh eval extraction-local
```

`extraction-local` (and `extraction-live` on `dev_test_2`) indexes a generated one-page PDF, which goes through extractor-service when `EXTRACTOR_BASE_URL` is set. `browser-live` runs the same browser workflow as `local-model-browser` against `dev_test_2`. Add `-Drag.evaluation.agentic=false` to `local-model-browser` to ask without the agent planner. The `agent-live` guardrail check needs rag-service started with `RAG_GUARDRAILS_DENIED_TOPICS="synthetic blocked marker"` in the shell environment.

The runner checks the API pipeline before creating evaluation data and aborts
if any route is Infomaniak or offline demo mode. It requires
`KEYCLOAK_ADMIN_PASSWORD` in `.env`, cleans up temporary workspaces and uploads,
and does not require Infomaniak credentials. This local Ollama path is distinct
from deterministic `RAG_PROVIDER=offline` mode, which makes no model calls.

The local agent evaluation checks answer/source grounding, abstention, avoiding
an unnecessary comparison, and comparing two synthetic policy versions. It is
available as `sh scripts/testing/test.sh eval agent-local` but is not part of
the manual local gate because inference can take several minutes. Infomaniak
backed RAG and agent evaluations are opt-in as `rag-live` and `agent-live` and
may incur provider usage. To evaluate the curated multi-format HSLU course
corpus using local models, start Docling and the reranker with
`docker compose --profile docling --profile llama-reranker up -d`, then run
`sh scripts/testing/test.sh eval hslu-local`. No external HSLU checkout or path
is needed; the checked-in manifest uploads the corpus through the normal upload
and indexing workflow.

To run the HSLU reference cases through the app and score their actual
responses and retrieved passages with local RAGAS, start Docling and the
reranker with `docker compose --profile docling --profile llama-reranker up -d`,
then use `sh scripts/testing/run-local-hslu-ragas.sh`. It checks local
Ollama/llama.cpp routing, indexes the manifested HSLU and error-case documents,
captures answers and retrieved excerpts, cleans up the temporary workspace and
uploaded objects, then starts the loopback-only MLX Qwen3 RAGAS evaluator.
Results are saved under ignored `tests/results/ragas/`; both app calls and
scoring use local models only. This requires the local `dev_test` app stack and
the MLX RAGAS model setup described above.

The same RAGAS command also indexes four synthetic error-case documents from `tests/evaluation-documents/rag-error-cases/`: conflicting approved values, a superseded policy version, a missing response deadline, and an ambiguous OCR amount. Their reference cases expect conflict recognition, current-version selection, abstention, and explicit uncertainty respectively. Deliberately malformed PDF/PNG/JPEG files live separately under `tests/upload-validation/invalid-files/`; the upload unit test checks they are rejected before storage, since malformed binary files cannot be meaningfully evaluated by RAGAS.

Six additional observatory QA cases were generated with Meta's [Synthetic Data Kit](https://github.com/meta-llama/synthetic-data-kit) from `tests/evaluation-cases/synthetic-planner-seed.txt`, manually checked against that fictional source, and included in the JUnit agent evaluation. See `tests/evaluation-cases/synthetic-planner-qa.json` for the expected facts. These cases are held-out quality checks, not training data.

The Infomaniak-backed HSLU suite is available through
`sh scripts/testing/test.sh eval hslu-live` and requires the Infomaniak
configuration described above. It is optional and may incur provider usage.
Both local and live HSLU suites create a temporary workspace, ingest only
files listed in `tests/evaluation-documents/hslu/manifest.json`, and remove
uploaded objects and workspace records afterward.

GitHub Actions runs the Maven test suite, validates the base Compose file, and
builds the `rag-service` and `frontend` images on pull requests
and pushes to `main`. The Maven suite includes a deterministic
document-ingestion pipeline test for UTF-8 text, PDFs, Office files, images,
and synthetic audio. It controls the Docling, scanner, transcription,
screening, and indexing boundaries; owner approval is required before the
synthetic document is indexed. CI uses disposable template credentials, makes
no external model-provider calls, and does not publish images or deploy.
GitHub Advanced Security CodeQL scans are configured separately.
Copilot path-specific rules are in `.github/instructions/`; reusable task
prompts are in `.github/prompts/`.

The automated tests also exercise fail-closed behavior at extraction, screening,
embedding, retrieval, reranking, answer generation, grounding, and indexing
boundaries, including provider error propagation, incomplete embedding batches,
unverified-answer cache prevention, and the rule that failed indexing jobs are
not marked complete. Run the opt-in concurrent RAG service load regression with
`./mvnw -Pload test` (or `./scripts/testing/test.sh load`). It sends 256
unique synthetic queries through embedding, retrieval, reranking, answer
generation, and grounding with 16 concurrent workers, checks every response and
requires completion within 20 seconds. This is a deterministic application
concurrency regression with stubbed providers and storage, not a production
capacity benchmark; it makes no network or paid AI calls.

For a full local-only browser smoke test against the running Mac/Docker stack,
run `sh scripts/testing/test.sh eval local-model-browser`. It requires the
Playwright Chromium browser, Keycloak admin credentials in the ignored `.env`,
`RAG_PROVIDER=ollama`, and the local MLX Whisper route. The test refuses Infomaniak model routing,
requires an existing empty owner workspace, uploads a unique synthetic text
file, screens and approves only that test file, verifies a cited local RAG
answer, and removes the test file and index after waiting for any active job.
It does not delete workspaces or volumes and does not make Infomaniak calls.

Local RustFS stores original files; the application reads UTF-8 text and sends PDF, Office, and PNG/JPEG originals to the private Docling service for Markdown extraction. Other binary formats, distributed workers, ingress/DNS/TLS and backup automation are intentionally deferred from this MVP. Configure TLS at the ingress or reverse proxy before exposing the API beyond a trusted private network.

The Compose stack also includes Portainer CE at `https://localhost:9443` for Docker management. Its port is bound to loopback; connect to the VM through SSH port forwarding rather than exposing the UI publicly. Portainer has access to the Docker socket and therefore effectively has host-level control.

Host firewall rules are managed outside this repository; keep inbound access restricted to the intended ingress and administration paths, and retain the Infomaniak/OpenStack ingress firewall. The supported application deployment uses Docker Compose.
