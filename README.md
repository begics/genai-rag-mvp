# GenAI RAG MVP

## Can I rely on this answer?

Choose a workspace, review the source files and verify the cited passage. Use **Compare previous versions** in Ask to prepare an editable comparison question.

![Customer journey](docs/assets/customer-journey.svg)

[Customer guide](docs/customer-journey.md) · [Two-page PDF](docs/customer-guide.pdf) · [Presentation](docs/walkthrough.html) · [Pilot measurements](docs/pilot-metrics.md)

Model and provider assignments are deployment-fixed: production uses Infomaniak
for each model role, and query requests cannot select a model or provider. The
assistant continues to show configured model IDs in response diagnostics.

**Deployment and verification:** see the [handoff](HANDOFF.md) for the latest
recorded local deployment and its verification status. Paid end-to-end tests
run only when explicitly requested against the local `dev_test_2` stack.

For the current [architecture and UML component diagram](docs/architecture.md)
and user-oriented workflows, see [business use cases](docs/business-use-cases.md).

## What it does

A private, workspace-based assistant that answers questions from your own documents, with sources, and says so when
they do not hold the answer.

- **Add documents** of many kinds (PDF, Office, EPUB, RTF, HTML, JSON, text, images, audio and video); each is
  scanned for malware, screened by a model with quoted findings and indexed only after a person approves it.
- **Ask** in chats with follow-ups (chats are kept in this browser): hybrid keyword and vector search, reranking, a corrective second search when the
  passages do not fit, and a grounding check (with one stricter retry) before an answer is shown. Presets Fast,
  Balanced and Deep; with **Auto**, the default, a rule-based router chooses one per question.
- **Search inside files** from the Library: the best passages without an answer.
- **Check every answer** against its passages and the original PDF page; collect answers in a memo (kept in this browser), compare documents
  side by side, check a draft claim by claim, export BibTeX.
- **Find and import** from 31 public catalogs (papers, data, books, code, law, medicine, filings, security), including
  a "RAG and IR research" choice; open texts such as EU and Swiss federal acts import through the same review.
- **Connect AI agents** through MCP (`/api/mcp`): search, ask and catalog search on a member's workspace.
- **Operate safely**: separate workspaces, Keycloak and GitHub sign-in, a hash-chained audit trail without content,
  erasure across stores on delete, a kill switch (read-only or suspended), and provider outages answered as "try
  again" rather than errors.
- **Measure it**: paid live suites for answer quality, fairness, MCP and Fedlex import, and a pipeline ablation with
  repeated runs and paired tests.

How to use each of these: [HOWTO](docs/HOWTO.md). All documentation: [docs index](docs/README.md).

## How it is built

This repository builds the RAG backend, a dedicated Spring Cloud security
gateway, a private extractor, shared libraries, and a standalone JUnit
evaluation module. `rag-service` follows the three RAG stages in one process:
Data Preparation, Retrieval, and Generation, plus agent planning and the
Flyway-owned schema. `security-service` handles Keycloak OIDC callbacks,
browser sessions, CSRF, logout, coarse route policy and access-token relay.
`rag-service` remains an independent OAuth resource server and owns workspace
and document authorization. The former `file-service` remains merged into it,
so no internal file-service token exists. Traefik routes browser traffic to
the Nginx frontend, which proxies same-origin API and OIDC traffic to the
private security gateway. RAG and security services have no published host
ports. Compose host ports remain loopback-bound.

## Authentication and access model

Traefik terminates TLS and routes `app.localhost` to the frontend. Nginx serves
the static UI and forwards same-origin API and OIDC requests to
`security-service`. It uses Keycloak for sign-in and owns the server-side
browser session and CSRF protection. It relays a validated access token to the
private `rag-service`, which independently validates it and enforces roles and
workspace ownership on protected operations. Application HTML requires sign-in;
static assets and fallback notices remain public. Only a local Keycloak
administrator has full access; GitHub/brokered and local non-admin sessions
can use the Assistant and their own workspaces but not Files, Operations, or
administrative APIs. Keycloak's `auth.localhost` route remains separate from the app
route. See the [Keycloak setup](platform-core/auth/keycloak/README.md) and
[Traefik configuration](platform-core/proxy/traefik/README.md).

## Repository layout

```text
platform-core/                 Shared infrastructure configuration and assets
  auth/ proxy/ data/ storage/  Keycloak, Traefik, PostgreSQL, Redis, RustFS
  processing/ security/        Docling and ClamAV
  models/                       Optional local model infrastructure (not wired as an application provider)
frontend-service/              Nginx image, installable Ask/Library/Admin PWA with side navigation, and same-origin API/OIDC proxy
rag-services/
  shared-libs-and-api/         Shared API DTOs, service ports, and domain types
  shared-spring-common/        Shared Spring HTTP, security, tracing, and workspace components
  shared-docling-client/       Shared auto-configured Docling HTTP client
  security-service/            Keycloak BFF: OIDC, sessions, CSRF, route policy, and token relay
  rag-service/                 Data preparation, retrieval, generation, agent, and model application
  extractor-service/           Private RustFS-to-Docling Markdown extraction service
compose*.yaml                  Shared stack and optional component/tracing overlays
docs/                          Architecture and test guidance
scripts/
  testing/                     Test profiles, CI gates, browser checks, smoke tests
  local-models/                Whisper container, legacy host MLX Whisper, and RAGAS setup/runtime
  local-development/           TLS, Langfuse, and model-inspection helpers
tests/
  rag-evaluation/              JUnit and Playwright evaluation suites
  evaluation-cases/            Synthetic RAG/agent evaluation fixtures
  evaluation-documents/        RAG quality-check documents and expected answers
  upload-validation/           Intentionally invalid files for upload tests
  results/                     Ignored generated evaluation results
```

To try a separate Google ADK Web agent against one authenticated RAG workspace,
see the [standalone ADK RAG demo](examples/adk-rag-agent/README.md). It uses the
Infomaniak model settings from `dev_test_2` for ADK orchestration and leaves the
RAG service's model assignments and authorization behavior unchanged.

The local `hslu-cas-pdf/` and `synthetic-epstein/` corpora and generated
`tests/results/` and `tests/rag-evaluation/tests/` outputs are ignored. Other
local datasets are not necessarily ignored; check before adding files to Git.

Live RAG and browser evaluations use JUnit through
`sh scripts/testing/test.sh eval <suite>` against the local `dev_test_2`
stack. The root `compose.yaml` defines shared services, while
`compose.dev_test_2.yaml` selects the local Infomaniak test configuration.
Optional tracing overlays remain separate. Service
configuration and supporting assets live under `platform-core/`,
`frontend-service/`, and `rag-services/`. Maven modules and tests are run from the repository root with
`./mvnw`; see [docs/architecture.md](docs/architecture.md) for ownership and
service boundaries.

For release inventory and recovery checklists, see
[docs/operations.md](docs/operations.md). These are manual procedures;
backup automation and end-to-end restore verification remain outstanding.

The system ingests text, PDF, DOCX/XLSX/PPTX, PNG/JPEG, and supported audio/video files from RustFS, retrieves stored chunks with hybrid PostgreSQL full-text and pgvector search, and returns answers with source passages. Docling locally parses PDF, Office, and image uploads; production model roles (chat, planning, embeddings, reranking, screening, grounding, and transcription) use deployment-assigned Infomaniak AI Services models. The offline provider is reserved for tests and local verification only.

The Files library supports individual checkboxes and **Select all matching files**
(every file that matches the search/status/type filters, including files beyond the first 100 rows
shown), including folder-uploaded files.
New uploads and imports are sent to screening automatically (switch this off with the checkbox under the drop zone;
the choice is kept in the browser). Approval always stays with a person. **Screen selected** submits other eligible files without automatically approving them.
**Review and approve selected** shows completed screening results together and
requires explicit acknowledgement before starting indexing. Unready/unreadable
items are skipped; partial failures are reported and failed files stay selected.

The Library can show word, letter and character counts for newly indexed documents. Counts are calculated from the complete approved extracted text before chunking, including Markdown syntax where present. Characters are Unicode code points, letters use Unicode letter categories, and words are Unicode word segments containing letters or digits. For PDF conversion it also shows the page count, and for PowerPoint PPTX the slide count, reported by Docling when its respective map is contiguous. These are converter-reported counts; slide numbers are not PDF page numbers. For supported Docling formats it shows detected pictures and tables when supplied. These are converter detections, not guaranteed counts of every graphic or table. OCR and transcription may miss or misrecognize content, so text counts are not guaranteed counts of the original. Non-PDF page counts, comprehensive graphic counts and citation or quotation counts are not available. Existing indexed documents are not backfilled and show unknown counts.

The assistant receives these statistics for documents whose passages were retrieved, and displays the same evidence in each source disclosure. Newly indexed PDFs may also show a source page when the approved text can be unambiguously matched to Docling's structured page provenance; ambiguous, changed or unmapped passages have no page reference. Page numbers depend on the converter and OCR and are not independently guaranteed. An unknown value is not zero. Metadata answers remain model-generated and depend on retrieval and grounding, so verify them against the displayed statistics; retrieval can omit the document the question intended. In Ask, files are chosen by name and shown as removable chips; the API also accepts an optional `source` filter that matches an exact filename or full source key within the workspace. An exact filename may match multiple uploads with the same name; use the full key to distinguish them.

## Local document extraction with Docling

PDFBox and Tesseract have been removed. The private CPU-only `docling-serve` service converts PDF (including scanned pages), DOCX, XLSX, PPTX, and PNG/JPEG uploads to Markdown locally. It receives original bytes only after ClamAV approves them; the application sends the returned text to the deployment-assigned Infomaniak screening model, then still requires explicit workspace-owner approval before indexing. Model assignments are not request-selectable.

The main Compose stack starts Docling and the private extractor as required services; start it with `docker compose up -d` after configuring `.env`. Before storing a PDF, Office, or image upload, rag-service uses the private extractor, which probes Docling's `/health`; an unconfigured or unavailable service returns `503` without storing the file. Neither service publishes a host port. Docling runs one conversion worker and limits input to 50 MiB and 100 PDF pages. Callback and remote-service features are disabled. The CPU image is about 4.4 GB and may download model artifacts on first startup; allow extra startup time and local disk/RAM. The first PDF conversion can also take several minutes while CPU models initialize; Compose allows 300 seconds for synchronous conversion and the application allows 310 seconds. When running rag-service outside Compose, set `EXTRACTOR_BASE_URL` to the reachable private extractor; configure `DOCLING_BASE_URL=http://localhost:5001` in the extractor service if running that service natively. The app accepts up to 2.5 million extracted characters. Parsing occurs in a service container, not a hardened per-document sandbox; resource limits should be added for production deployments.

## Local audio/video transcription on Apple Silicon

Production audio/video transcription uses the deployment-assigned Infomaniak Whisper API. The offline test provider does not transcribe audio or video. The standalone host-side MLX helper is not wired into application model selection; to use that helper independently, run `./scripts/local-models/setup-mlx-whisper.sh` once, then start `./scripts/local-models/run-mlx-whisper.sh`. The setup creates a Python 3.12 virtual environment, installs FFmpeg and `mlx-whisper`, generates an API token in the ignored `.env`, and pre-downloads the default `mlx-community/whisper-large-v3-turbo` checkpoint into the ignored `.mlx-whisper-cache`.

The helper binds only to Mac loopback, requires the generated bearer token, writes temporary media to a temporary file, does not persist transcripts, and handles one inference at a time. Video support here means extracting and transcribing its audio track, not interpreting video frames; this standalone helper does not affect application provider configuration.

## RAGAS evaluation with Infomaniak

Registered `all` evaluations use one temporary workspace per dataset. The run
fingerprint covers the sorted dataset IDs and SHA-256 digests; each digest
includes the documents, questions, expected answers and assertions. Negative
golden cases require `NO_EVIDENCE`; an ungrounded draft is a failure, not a
successful refusal. Reports count live query outcomes separately from prepared
records. For cases with an expected source, Ops displays the hit count and
mean reciprocal rank of the first matching returned citation (zero on a miss).
This measures the final source list, not every internal search candidate.
The worker accepts ten waiting runs per replica. Runs without a
heartbeat for five minutes fail as `InterruptedRun` without replaying paid
calls. A submitted judge job may still finish independently. Cleanup is retried
separately from scoring; `COMPLETED` does not guarantee physical object removal.

Both maintained Compose overlays require Infomaniak and inherit the 512-token
completion default. Set `RAG_GUARDRAILS_MAX_COMPLETION_TOKENS=2048` explicitly
to retain the previous overlay fallback. `RAG_RELEASE_SHA` identifies the
source revision when supplied, not uncommitted changes.
The database pool must exceed the configured indexing worker count.
The grounding model ID participates in the answer cache key.

RAGAS now uses an Infomaniak-hosted judge model for both command-line and Ops
evaluations; no MLX model, Python host setup, or local inference server is
required. Configure
`INFOMANIAK_AI_API_KEY`, `INFOMANIAK_AI_PRODUCT_ID`, and
`INFOMANIAK_AI_RAGAS_MODEL` (falling back to `INFOMANIAK_AI_CHAT_MODEL`), then
run `RAG_CONFIRM_PAID_EVALUATION=YES
./scripts/local-models/run-infomaniak-ragas-eval.sh`. This submits the
dataset to the running private `ragas-service` container. RAGAS telemetry is
disabled. The default synthetic fixture writes metric-only scores to ignored
`tests/results/ragas/evaluation.json`.

The optional `ragas-service` Compose profile runs the same evaluator as a
persistent private job service. It has no published port and stores job state
in `ragas-data`. The Operations UI submits prepared records through the
authenticated `/api/ops/ragas/jobs` endpoints; `rag-service` relays to the
private service with an independent `RAGAS_API_TOKEN`. Each record requires
`user_input`, `response`, `retrieved_contexts`, and `reference`. Reports expose
status, sanitized events, evaluator/model identity, and RAGAS mean scores.
Provider credentials, records, and reports are never returned in frontend
configuration.

The Operations page also exposes a registered-dataset runner. It lists HSLU,
synthetic planner, synthetic Epstein, ready synthetic RAGAS, synthetic grounding
golden, DOJ grounding golden, and HSLU CAS grounding datasets. “All” creates a
temporary admin-owned workspace, collects real RAG answers and passages where
needed, keeps golden checks as pass/fail regressions, submits live RAGAS
records to the persistent evaluator, and persists a combined run report.
Starting a registered run requires explicit paid-run confirmation; malformed
upload and seed/generation files remain test tooling rather than Ops datasets.

The authenticated browser evaluation runs against `dev_test_2` with
`sh scripts/testing/test.sh eval browser-live` (paid Infomaniak calls). The
separate HSLU RAGAS workflow uses the legacy five-file fixture and collects
Infomaniak-backed answers and retrieved passages into the ignored
`tests/results/ragas/hslu-live-dataset.json`; score it with
`sh scripts/testing/run-infomaniak-hslu-ragas.sh`. Both application answers and
RAGAS judgments use Infomaniak. The old
`hslu-live` evaluation suite has been retired; the course golden JSONL exports
are staged separately under `tests/results/hslu-course-upload/golden-data/`.

## Continuous answer-quality sampling

Compose includes an optional `rag-quality-agent` sidecar, disabled by default.
When enabled, rag-service selects a deterministic sample of successful,
grounded, non-cached query diagnostics from the explicitly allowlisted workspace
IDs. Defaults are 1% sampling and a hard limit of 10 judge calls per day across
all allowed workspaces; polling runs once per minute. Configure
`RAG_QUALITY_AGENT_ENABLED=true`, `RAG_QUALITY_AGENT_WORKSPACE_IDS`, and a
random `RAG_QUALITY_AGENT_INTERNAL_TOKEN` in the ignored `.env`; keep the same
secret in both Compose services (for example, generate it locally with
`openssl rand -hex 32`). The agent has no database credentials and its private
internal API enforces the workspace allowlist.

The judge sends the question, answer, retrieved passages, and returned source
identifiers to the existing Infomaniak chat model. Common email, phone, and
payment-card patterns are masked and inputs are truncated, but this is not
comprehensive anonymization; enable it only when the affected users and data
are authorized for this additional provider processing. Provider calls may
incur charges. Completed evaluations persist only three 0–4 scores, a fixed
concern category, model name, and reported token counts—no free-text judge
explanation. Evaluation rows are deleted with their seven-day query diagnostics.

Scores and judge-token totals appear in the workspace Operations metrics. The
judge is a heuristic signal, not a correctness guarantee, and does not tune
prompts or retrieval automatically. Judge tokens are separate from the RAG
per-query cost estimate; use the existing golden/abstention evaluation suites
to validate quality changes against known cases.

## IntelliJ and local startup

The project targets JDK 27, and IntelliJ's project language level and SDK reference are set to 27. If IntelliJ reports that SDK `27` is missing, add the JDK home reported by `/usr/libexec/java_home -v 27` under **Project Structure → SDKs**, then select it as the project SDK and Maven runner JRE. New zsh terminals use JDK 27 through `JAVA_HOME`; apply the shell configuration to the current terminal with `source ~/.zshrc`, or open a new terminal. Confirm with `java -version` and `./mvnw -version`.

## Local test environment: `dev_test_2`

The repository keeps one local test stack. Copy `.env.example` to the ignored
`.env` and `.env.dev_test_2.example` to `.env.dev_test_2`; replace the
placeholders and never commit populated environment files. The separate
`compose.dev_test_2.yaml` overlay configures Infomaniak model routing and
isolated application data volumes. `compose.langfuse.yaml` and
`compose.langsmith.yaml` remain optional tracing layers.

Deploy the local stack and run authenticated live suites (which may incur
provider charges) with:

```sh
sh scripts/local-development/deploy-dev-test-2.sh   # build and start the stack
sh scripts/testing/live-gate.sh                     # deploy, then test-users/rag/agent/extraction/browser live suites
```

The deploy script starts Docling and the private extractor as required
services, sets the denied-topic marker used by `agent-live`, and disables trace
sampling because this stack has no Langfuse.

#### Extractor service

`rag-services/extractor-service` is a required, standalone private service (no published port). `POST /api/extractions` with JSON `{"key":"<object key>"}` reads the object from the configured RustFS bucket, converts it with Docling, writes the Markdown to `extracted/<key>.md` in the same bucket, and returns it. Calls require `Authorization: Bearer $EXTRACTOR_API_TOKEN` (at least 32 characters, set in `.env`); `/actuator/health` is exempt. Objects are limited to 50 MiB, and more than `EXTRACTOR_MAX_CONCURRENT` (default 2) parallel extractions get `503`; retry later. It does not run ClamAV, so pass only objects that were already scanned. Optional request fields: `"store": false` returns the Markdown without writing it, and `"etag"` makes the extraction fail with `409` unless the object still has that ETag.

`rag-service` scans each PDF, Office, or image object with ClamAV and asks the
required extractor to convert it, sending `store:false` and the scanned ETag so
the original is not sent to Docling from `rag-service`. Startup requires
`EXTRACTOR_BASE_URL` and `EXTRACTOR_API_TOKEN`; Compose starts the private
extractor and Docling services and waits for them to become healthy. A busy or
unavailable extractor fails the job safely for retry; there is no in-process
parsing fallback.

#### Running the environment test gate

The optional `scripts/testing/environment-test.sh dev_test_2` wrapper runs the
live gate and stops the local stack afterward. Use
`scripts/testing/live-gate.sh` when the stack should remain running. Both run
authenticated Infomaniak-backed suites and may incur provider charges; only
the environment-test wrapper tears down the local stack on completion.

### Keycloak test accounts

Besides the administrator, Compose can create up to two limited non-admin accounts for testing. Set `KEYCLOAK_TEST_USER_1_USERNAME`/`KEYCLOAK_TEST_USER_1_PASSWORD` (and optionally the `_2_` pair) in the ignored `.env`; `keycloak-admin-init` creates them on the next deploy, sets the configured password and makes sure they do not hold the `ADMIN` role. Setting only one value of a pair fails the deploy. `sh scripts/testing/test.sh eval test-users` checks administrator and limited-account access without model calls.

### Sign in with GitHub

Keycloak can offer GitHub on its login page. Create a GitHub OAuth app whose callback URL is `<KEYCLOAK_PUBLIC_URL>/realms/rag/broker/github/endpoint`, set `KEYCLOAK_GITHUB_CLIENT_ID` and `KEYCLOAK_GITHUB_CLIENT_SECRET` in the ignored `.env`, and redeploy; details are in `platform-core/auth/keycloak/README.md`. Each environment needs its own OAuth app. GitHub users can use the Assistant and workspace-scoped document workflows but cannot access Files, Operations, or admin APIs, even if linked to an admin. GitHub sign-in and brokered bearer-token API requests require active membership in the GitHub organization `begic-ai` (`RAG_GITHUB_ORG`, check toggle `RAG_GITHUB_ORG_CHECK_ENABLED`). Browser sessions and bearer-token checks are revalidated at most every 15 minutes; a removed member is denied after the current check window. Membership lookup failures deny access. `sh scripts/testing/test.sh eval github-login` checks the handover to GitHub, not a complete sign-in.

### Code quality with SonarQube

A local SonarQube Community server runs as its own Compose project (`compose.sonarqube.yaml`, loopback port 19000, about 3 GB of memory) and does not touch the application stacks:

```sh
sh scripts/quality/sonarqube-up.sh   # start; first run sets the admin password and creates a token
sh scripts/quality/sonar-scan.sh     # ./mvnw verify + analysis of the Java modules and the frontend
```

Generated secrets are stored in the ignored `.env.sonarqube` (mode 600); sign in at `http://127.0.0.1:19000` as `admin` with `SONARQUBE_ADMIN_PASSWORD` from that file. Results appear as two projects, `genai-rag-mvp` (Java, with JaCoCo coverage) and `genai-rag-mvp-frontend` (JavaScript, CSS, HTML, analysed by a scanner container, so no Node.js is needed). `SONAR_SKIP_TESTS=1` reuses existing coverage. It is not part of CI, because the server is local. Stop it with `docker compose --env-file .env.sonarqube -f compose.sonarqube.yaml stop`.

### GitHub CI and deployment

The `CI` workflow runs on pull requests and pushes to `main`. Three jobs run in
parallel: `maven` validates the base, `dev_test_2`, and optional tracing Compose
configurations and runs the Maven suite (including integration and load test
tags), `frontend smoke` runs the Playwright smoke test, and `build images` builds
the `rag-service`, `rag-quality-agent`, `frontend`,
`extractor-service`, and custom `keycloak` images.
The `verify` job passes only when all three succeed, so it remains the
single required check. CI does not publish images or deploy to
a VM. As of 2026-12-02, the `main` ruleset requires the CI `verify` check and the
three available GitHub Advanced Security CodeQL checks (`Analyze (java-kotlin)`,
`Analyze (javascript-typescript)`, and `Analyze (python)`). An approving
review is not currently required. Keep this summary synchronized with the
GitHub ruleset if its requirements change.

CI does not publish images or deploy to external environments. Any deployment
outside the maintained local Compose stack requires a separately reviewed
operator configuration; never place provider credentials in workflow inputs
or logs.

The synthetic `rag-live` suite is run manually against an already-running
`dev_test_2` stack; no GitHub workflow or self-hosted runner is involved. It
creates and cleans up its own synthetic workspace, checks grounded answers,
citations, and abstention, and makes paid Infomaniak calls. It does not
evaluate user conversations. Start it with
`RAG_CONFIRM_PAID_EVALUATION=YES RAG_EVAL_ENV_FILE=.env.dev_test_2 sh scripts/testing/test.sh eval rag-live`.

Each user has a 1 GB (1,000,000,000-byte) S3 object quota and a separate 1 GB indexed-data quota, aggregated across all owned workspaces. The UI shows both totals and lets users delete stored files (including their index) or submit supported files for AI screening and human approval before indexing. Indexed-data usage counts persisted chunk text, embeddings, and full-text search vectors; it does not include PostgreSQL table, WAL, or vector-index overhead.

Copy `.env.example` to `.env` for local development. Langfuse and LangSmith are optional tracing integrations for the maintained `dev_test_2` stack; their settings belong in ignored environment files. The self-hosted Langfuse services use dedicated PostgreSQL, Redis, ClickHouse, and RustFS event/media storage. Keep the project API keys, Basic authorization header, and 64-hex-character encryption key aligned.

Install `mkcert` (`brew install mkcert` on macOS), then run `./scripts/local-development/setup-local-tls.sh` once to create a locally trusted certificate for `app.localhost` and `auth.localhost`. The maintained local `dev_test_2` stack serves HTTPS on loopback port 4443 and HTTP on 4080; `RAG_HTTPS_PORT` and `RAG_HTTP_PORT` can override them. Traefik is the only published app/identity entry point; application and Keycloak services have no direct host-published ports. Local certificates and private keys live under ignored `platform-core/certs/`.

For an Infomaniak Cloud integration VM, copy `.env.integration_test.example` to
the ignored `.env.integration_test` file and deploy with
`scripts/local-development/deploy-integration-test.sh`. `integration_test` keeps
the same loopback ports and public hostnames as `dev_test_2`, but uses the
`genai-rag-mvp-integration` Compose project and starts Keycloak in production
mode. Access the VM only through SSH port 22 and forward the loopback service
ports through that connection. From your workstation,
`scripts/local-development/release-integration-test.sh [--reset] [--host alias] [git-ref]`
uploads a git ref (default `main`) as a new `~/releases/integration-<date>-<sha>` folder on the
VM, copies the ignored env files from the current release, validates the Compose configuration
and deploys the images CI tested for that commit from `ghcr.io` (`--build` builds them on the VM instead). The previous release stays for rollback. `--reset` first removes the running stack
with its volumes and images, which deletes all indexed data and Keycloak data. The deploy and
live-gate scripts locate the project from their own path, so they also run in the VM's release
folders, which have no `.git`.

The local HTTPS hostnames and proxy topology are intended to mirror a TLS-terminating production reverse proxy; the local `mkcert` certificate is not a production certificate or a production TLS configuration. Trusting mkcert's local CA may require macOS administrator approval; if setup is run non-interactively, run `mkcert -install` in a user Terminal and approve the prompt. Keep production certificate issuance, trusted proxy/firewall rules, Keycloak production mode, and the public issuer/redirect URLs configured for the actual deployment. PostgreSQL, RustFS, and the operational UIs remain loopback-only; Redis, ClamAV, and the model reranker are private to the Compose network.

Set your Infomaniak AI Services API token, product ID, available chat model ID, embedding model, and reranker in `.env`. The example configurations select `Qwen/Qwen3-Embedding-8B` with 800 dimensions; for this model the application sends the configured dimensions in the embedding request. Other models use their provider-default dimensions; Infomaniak rejects the dimensions parameter for `bge_multilingual_gemma2`. Chunks store vectors in a dimensioned `halfvec` column with the model ID recorded per chunk; retrieval excludes vectors produced by other models. Search combines PostgreSQL full-text and vector results, then reranks up to 20 candidates with the Cohere-compatible reranking endpoint. Infomaniak documents `GET /1/ai` to find the product ID and `GET /2/ai/{product_id}/openai/v1/models` to list chat and embedding models, plus `/2/ai/{product_id}/cohere/v1/models` to list rerankers.

The configured embedding dimension must match both the selected model's vector output and the PostgreSQL `halfvec` column. This pgvector halfvec HNSW index supports at most 4,000 dimensions. Changing dimensions requires a compatible schema migration or a fresh database, followed by re-embedding indexed chunks; changing the embedding model also makes vectors recorded under the previous model stale. If the same model was previously used at a different width, stop all replicas and allow the shared cache's configured TTL to expire before restarting. Embedding reindex updates vectors without changing chunk boundaries. Approved-text chunking is configurable in `.env` with `RAG_CHUNK_SIZE` (default 800 estimated CL100K tokens) and `RAG_CHUNK_OVERLAP` (default 100); overlap must be smaller than chunk size. Choose values within the selected embedding provider's per-input token limit. RAG also enforces at most 10,000 chunks, 10 million total chunk characters, and a 32 MiB staged chunk-artifact limit, so high overlap or unusually large chunks can still make a document exceed indexing limits. Changes apply to newly processed documents; reprocess existing documents to change their chunk boundaries.

The private GUI provides a workflow-grouped **Models in use** disclosure listing deployment-configured model roles for indexing, search and answer, agent planning, and audio/video transcription; no per-request model controls are offered. Its expanded/collapsed state is remembered for the browser session. Signed-out, loading, and error states are explicit, and a failed configuration load offers retry instead of leaving stale model values visible. Model availability is not live-checked. Data-destination and privacy details appear with the document upload information.

Extracted text is screened before approval; rag-service splits approved text into chunks using Markdown heading boundaries at the highest level that fits, falling back to the configured CL100K token limit and overlap within oversized leaf sections. It stages the ordered chunk artifact in RustFS, then embeds each chunk in-process and stores its text, vector, and model ID in PostgreSQL/pgvector and the full-text index, while the original upload remains in RustFS. At query time the same embedding model vectorizes the question, PostgreSQL combines lexical and vector retrieval, a reranker receives the question and candidate passage text, and the answer model receives the question plus selected passages. The grounding checker receives the question, draft answer, and passages. Agent planning receives the question and up to 100 workspace document IDs/names/types, not document contents.

Optional context enrichment is controlled by `RAG_ENRICHMENT_ENABLED` (default
`false`). When enabled with a structured-output provider, approved chunks receive
up to four generated question/answer pairs in a first inference pass; one or two
additional verification passes remove unsupported pairs. `RAG_ENRICHMENT_PASSES`
selects two or three total passes (default 2). Each pass can see adjacent chunks
(`RAG_ENRICHMENT_CONTEXT_CHUNKS`, default 1) so terminology and relationships
across page boundaries can become searchable. `RAG_ENRICHMENT_MAX_CHUNKS`
(default 100) bounds provider cost per document. Enrichment is stored separately
from the original passage and is used for embeddings, full-text search, and
reranking; cited source passages and answer evidence remain the original
extracted text. Reprocess existing documents to add enrichment.

The same GUI section identifies the configured provider and its data destination. Infomaniak text-provider calls use limited pattern masking for detected emails, phone numbers, and Luhn-valid payment-card numbers; this is not comprehensive anonymization, and media sent to Infomaniak Whisper is not redacted. Offline mode uses deterministic test doubles and makes no external model calls.

Agent planning uses the deployment-configured `INFOMANIAK_AI_AGENT_PLANNER_MODEL` (default `google/gemma-4-31B-it`); answer generation uses `INFOMANIAK_AI_CHAT_MODEL`. Both assignments are deployment-fixed and may be changed only by operators through deployment configuration. The planner model must be available to the AI product and support JSON Schema structured output; the application does not silently fall back to the answer model if planning fails.

The per-address request limiter applies a separate 10-per-minute budget to batch uploads. When a request is rate-limited, the API returns HTTP 429 with a JSON explanation and a `Retry-After` header. These in-memory budgets are not a concurrent-user limit and are not shared across replicas.

The former shared demo admission and `compose.demo.yaml` overlay have been removed. Deployments that used the overlay must configure any desired provider, worker, document and extraction limits explicitly. Existing per-address limits still apply, but they are not shared across replicas. Stop old demo-enabled application replicas before applying migration V36, which removes their admission tables.

Document limits can be configured independently with `RAG_LIMITS_FILE_BYTES`, `RAG_LIMITS_BATCH_FILES`, `RAG_LIMITS_BATCH_BYTES`, `RAG_LIMITS_STORAGE_BYTES`, `RAG_LIMITS_INDEX_BYTES`, and `RAG_LIMITS_EXTRACTED_CHARACTERS`. The authenticated `/api/limits` endpoint exposes the effective values to the user interfaces. Values above the existing upload and extraction safety ceilings are rejected at startup; changing these settings does not raise infrastructure limits.

Infomaniak provider calls have configurable bounded concurrency and timeouts: `RAG_PROVIDER_MAX_CONCURRENT_CALLS` defaults to 20 per application process across chat, structured chat, embeddings, reranking, and transcription HTTP requests; saturation fails fast with HTTP 503 rather than queueing more provider work. A provider refusal (429), a provider
5xx answer and a provider I/O failure or timeout are also answered with a retryable HTTP 503 and `Retry-After`, not an
internal error; they are counted as `rag.provider.rate_limited` and `rag.provider.unavailable`. This application-side limit is not Infomaniak's own rate limit and applies independently to each replica. `INFOMANIAK_AI_REQUEST_TIMEOUT_MS` (60,000), `INFOMANIAK_AI_CONNECT_TIMEOUT_MS` (10,000), and `INFOMANIAK_AI_READ_TIMEOUT_MS` (60,000) bound provider requests; `INFOMANIAK_AI_MAX_RETRIES` defaults to 1 (allowed 0–5). The short calls of a query have lower limits of their own, never above the request timeout: `INFOMANIAK_AI_EMBEDDING_TIMEOUT_MS` (10,000), `INFOMANIAK_AI_RERANK_TIMEOUT_MS` (10,000) and `INFOMANIAK_AI_STRUCTURED_TIMEOUT_MS` (30,000: planning, evidence grading and the grounding check). Written answers and document screening keep the request timeout. A limit applies to each attempt. Reranking and transcription also respect the separate connect/read limits. Whisper's `INFOMANIAK_AI_TRANSCRIPTION_TIMEOUT_MS` (300,000) is an overall deadline for submit, polling, and download; each transcription HTTP request is capped by the remaining time. Authenticated users can inspect low-cardinality provider and indexing executor metrics at `/actuator/metrics`, including call latency/counts, provider errors/rejections, worker queue depth/capacity, and completed queries by outcome (`rag.query.outcomes` tagged `no_evidence`, `ungrounded`, `answered`, `cached`). The application connects to PostgreSQL as the restricted role `rag_app` and only Flyway uses the configured account (see [Operations](docs/operations.md#database-accounts-and-networks)). The JDBC pool is sized explicitly with `RAG_DB_POOL_MAX_SIZE` (default 20 per replica) to cover parallel retrieval searches, the indexing workers, and uploads that hold a connection while writing to S3; keep replicas × pool size below PostgreSQL `max_connections`. The indexing executor is bounded by `RAG_INDEXING_WORKER_THREADS` (default 2) and `RAG_INDEXING_QUEUE_CAPACITY` (default 100) per process; when full, a newly submitted job is recorded as failed and the API returns `503 Service Unavailable` instead of claiming acceptance. Persisted queued jobs that do not fit during startup recovery remain queued and are retried as executor capacity becomes available. Recovery fetches bounded batches while excluding already-dispatched job IDs, avoiding a full-backlog load or repeated scans of accepted tasks. Synchronized dispatch reservations serialize concurrent recovery and API submissions so an API request cannot mistake an in-progress rejected dispatch for acceptance.

The optional local tracing overlay exports OpenTelemetry spans over authenticated OTLP/HTTP to Langfuse. Traces include HTTP requests and nested agent planning, retrieval, reranking, answer/grounding, and indexing spans. Indexing jobs persist W3C trace context so asynchronous work remains in the originating trace across restarts. Custom span attributes contain operation names, outcomes, and counts, not query/document text or workspace IDs; do not add sensitive content. Langfuse stores telemetry separately from application data. Sampling defaults to 100%; set `RAG_TRACING_SAMPLING_PROBABILITY` between 0 and 1 for higher-volume deployments. A natively run application must enable the `langfuse` Spring profile and set `LANGFUSE_OTEL_AUTHORIZATION` and `RAG_OTLP_TRACING_ENDPOINT`.

LangSmith is an optional cloud OTLP destination. Set `LANGSMITH_API_KEY` (and optionally `LANGSMITH_PROJECT`) in an ignored environment file and use `compose.langsmith.yaml` with the base and `dev_test_2` Compose files. Do not combine the LangSmith and Langfuse tracing overlays. Traces contain operational span metadata, not prompts, answers, or document excerpts. Standard Maven/CI tests do not require a LangSmith key.

RAG query caching uses private Redis as a shared L2 cache across application replicas, with a bounded in-process L1 cache. `RAG_CACHE_MAX_ENTRIES` (default 1,000) bounds each local cache; `RAG_CACHE_TTL_SECONDS` (default and maximum 3,600) sets how long answers are kept in both layers, and `RAG_CACHE_EMBEDDING_TTL_SECONDS` (default 604,800, maximum 30 days) how long query embeddings are. Redis memory is capped by `RAG_CACHE_REDIS_MAX_MEMORY` (default 128 MiB) and evicts least-recently-used entries when full. Query embeddings are keyed by model ID and exact search text. Grounded answers are keyed by workspace, effective question/profile, the exact ordered source citations, and generation context including document statistics; retrieval and reranking still run for every request, so changed evidence cannot reuse an old answer. Only answers that pass grounding verification are cached; empty retrieval, failed provider calls, and ungrounded answers are not. Cache contents are shared across app replicas but are not persisted across Redis restarts; entries can contain query text, source excerpts, embeddings, and answers in memory until expiration or eviction. App-to-Redis connection and command timeouts default to 500 ms (`RAG_CACHE_REDIS_CONNECT_TIMEOUT`, `RAG_CACHE_REDIS_TIMEOUT`). If Redis is unavailable, the app logs and counts the cache failure, continues with its local cache, and still performs normal retrieval/answer generation. After three failures in a row, reads and writes skip Redis for 30 seconds at a time, so an outage does not add its timeout to every query; deletions are always tried. Cache hit/miss/eviction/error counters and local entry gauges are exposed through authenticated `/actuator/metrics`. Provider-side prompt caching is not explicitly configurable through the documented Infomaniak API; any automatic model/provider caching is opportunistic and not guaranteed.

The GitHub Actions `CI` workflow runs the Maven suite and image build for pull requests and pushes to `main`; it does not call external model providers, publish images, or deploy. Optional live Infomaniak evaluations are available through the JUnit commands documented above and may incur provider charges.

The upload API accepts batches of up to 50 files, with a maximum of 50 MiB per file and 250 MiB total per batch. The required private extractor and Docling services are checked at application startup; indexing jobs never switch to in-process parsing. Before extracting or transcribing an uploaded file, the indexing worker scans its original bytes with the private ClamAV service. Malware detections and scanner outages both block the job; detected files remain stored but are not sent to AI or indexed, and an administrator should restore scanning before retrying. Files that pass the scan are extracted (and supported audio/video is transcribed by the configured service), screened with the configured provider's screening model, and placed in a workspace review queue. Extracted text or transcripts may contain up to 2.5 million characters. Every document requires explicit approval by the workspace owner. Screening returns indicator categories, exact source quotations, extracted-text locations where available, and uncertainty or missing context. It does not classify a document as fraudulent or safe; inspect the original and verify important claims with a trusted source before approval. Antivirus reduces malware risk but does not detect every threat, and approved text may still contain false claims.

Existing indexed chunks remain searchable after the limits are reduced. Previously stored originals that exceed the new file or extracted-text limits cannot be reprocessed through the shared document reader; PDF and Office reprocessing is also subject to Docling's new limits. Storage quotas are unchanged.

Extracted text/transcripts are sent to the configured screening provider in overlapping windows of at most 100,000 characters; this permits screening up to the 2.5-million-character document cap while retaining source-relative finding offsets. Large documents may require at least 25 model requests, increasing cost and processing time. Provider PII masking applies to Infomaniak text requests. A screening response that fails strict validation or a transient 502/503 provider response is retried once within the screening attempt; repeated invalid output still fails closed. Durable indexing-job retries apply only to transient network/provider failures as described below. The model returns evidence but not locations; the application matches quotations against each submitted window, allowing PDF line-wrap hyphenation and whitespace normalization while retaining the exact source span and an excerpt-relative location before approval. Supported audio/video uploads (AAC, FLAC, M4A, MP3, MP4, OGG/Opus, WAV, WebM, and WMA) are sent to the configured transcription service only after ClamAV accepts the original file. With `RAG_PROVIDER=infomaniak`, media is sent to Infomaniak's asynchronous Whisper endpoint; with `RAG_PROVIDER=ollama` and `RAG_OLLAMA_TRANSCRIPTION_PROVIDER=mlx-whisper`, it is sent to the local MLX Whisper service on the Mac host. Original media sent for transcription is not redacted. Docling is restricted to 50 MiB inputs and 100 PDF pages with one worker; synchronous conversion can wait up to 300 seconds, and the app allows 310 seconds for the response. Its response is capped at 40 MiB and the app enforces the extracted-text limit. This limits common resource use but is not an OS-level parser sandbox or a strict CPU-time limit. In offline mode AI screening and transcription are unavailable, and screening fails closed; ClamAV scanning remains active. MOV/M4V are not accepted because they are unsupported by the transcription flow. Antivirus is an additional malware check, not a guarantee that a file is safe.

The review queue records upload identity/time for files uploaded through the app, screening time and findings, the user who submitted the screening request, the approving/rejecting user and time, and the resulting indexed document ID/time. Extracted text is retained only while awaiting review or processing, and is cleared after completion, rejection, or failure. Screening jobs resume after restart; a job interrupted during Whisper transcription fails rather than resubmitting media automatically. Each processing attempt holds a PostgreSQL lease (`RAG_INDEXING_LEASE_DURATION`, default 2 minutes) that its instance renews every `RAG_INDEXING_LEASE_RENEWAL_INTERVAL` (30 seconds). Startup and a periodic sweep (`RAG_INDEXING_LEASE_RECOVERY_INTERVAL`, 30 seconds) reclaim only jobs whose lease has expired, so a rolling restart never takes over another instance's in-flight job; a crashed instance's jobs resume after the lease expires. The attempt number fences every job-state write, so a worker that lost its lease stops without failing the job or deleting artifacts the newer attempt needs.

Indexing retries are persisted in PostgreSQL. Transient network failures and provider HTTP 429/5xx responses retry with a 5, 10, and 20 second exponential delay, for at most four processing attempts; exhausted transient failures enter `DEAD_LETTER`, while permanent failures remain `FAILED`. Malware detections, validation errors, and other non-transient failures are not retried. Whisper-stage failures are not automatically resubmitted to avoid duplicate media transcription. The files and indexing-job views show retry-wait and dead-letter status; job responses include the attempt count and next scheduled retry.

Uploads and text/S3 indexing endpoints accept an optional `Idempotency-Key` header (1–200 visible ASCII characters). Keys are scoped to workspace and caller; a repeated key with the same request replays the prior upload/job, while reusing it for different input returns `409 Conflict`. Only a SHA-256 hash of the key and a request fingerprint are stored. If S3 accepts an upload but its database registration or surrounding transaction fails, the app attempts to delete the newly written object and preserves the original database error; a cleanup failure is logged and attached to that error.

The application defaults to the Infomaniak provider and requires its product ID and API key at startup. Tests can explicitly select the offline double; its hash-based embeddings, pass-through reranker, and canned chat response are for smoke checks, not semantic retrieval. `RAG_EMBEDDING_DIMENSIONS` defaults to 800 for the Qwen model in the example environments. Changing dimensions requires a schema migration or a fresh database and re-embedding; changing the embedding model also makes existing vectors stale. Embedding reindex updates vectors without changing chunk boundaries; reprocess documents to apply different chunking settings.

Signed-in users receive a private personal workspace. Create additional private workspaces in the UI; workspaces are accessible only to their owner. Indexed documents are listed persistently for the selected workspace, including each document’s indexed chunk count. All document retrieval, embedding reindexing, uploads, and job status lookups are scoped to the selected workspace. The UI handles browser session security and CSRF automatically. API clients can authenticate with Keycloak-issued Bearer access tokens and select a workspace with `X-Workspace-ID`; workspace ownership is checked on every request.

The API accepts OIDC login sessions for the browser and JWT Bearer tokens for API clients; Basic authentication is not enabled. Keycloak maps realm roles to Spring authorities (`USER` and `ADMIN`), while PostgreSQL workspace membership remains the authorization source for tenant data. Full-access administrators use their personal workspace by default. Security protections include a same-site CSRF cookie/token for browser POST requests, a restrictive Content Security Policy, anti-framing and MIME-sniffing headers, and rate limits. Uploads are checked against file signatures or strict UTF-8 before being written to object storage; the supplied MIME type is not trusted. The in-memory rate limiter is intended for this single-instance deployment. Compose ports bind to loopback; before exposing the service, configure TLS at a trusted reverse proxy, restrict proxy access to the app, and configure Keycloak's hostname, redirect URIs, and secrets for that deployment.

For non-browser API use, obtain a Keycloak access token through an OAuth2 Authorization Code + PKCE flow (direct password grants are disabled), and set `ACCESS_TOKEN` and `WORKSPACE_ID` to the token and an assigned workspace UUID. Uploads must use a workspace-prefixed S3 key such as `uploads/$WORKSPACE_ID/notes/notes.pdf`. Then request screening with `POST /api/indexing-jobs/s3` (the bucket comes from `S3_BUCKET`):

```json
{"key":"uploads/$WORKSPACE_ID/notes/notes.pdf"}
```

The endpoint returns `202 Accepted` and a job ID. Check progress with `GET /api/indexing-jobs/{id}`. Once the job reaches `AWAITING_APPROVAL`, inspect the quoted indicators, category, source location, and uncertainty or missing information, then call `POST /api/indexing-jobs/{id}/approve` or `/reject`. The result is not a fraud/safety verdict. Only approval starts indexing; all ingestion endpoints (`POST /api/indexing-jobs` for text and `POST /api/indexing-jobs/s3` for stored files) use this same review gate. The former `POST /api/documents` and `POST /api/documents/s3` aliases have been removed. Original S3 files are scanned with ClamAV before extraction or transcription; detections and scanner outages block the job before AI screening. Completed jobs include the indexed chunk count and document ID; failed jobs expose an error message. Jobs are persisted in PostgreSQL and resumed after an app restart. PDF, Office, and image extraction use the local Docling service.

The UI separates asking questions from document operations. The private `/files` Document library provides workspace-scoped upload, search and status/type filters, bulk screening and deletion, review/approve/reject, retry of failed jobs, and deletion. It shows original/index storage usage, durable indexing status, retry timing, screening evidence and uncertainty, activity timestamps, and paged access to indexed text chunks. Text/Markdown/CSV, PDF, Office documents, images, and supported audio/video expose only relevant actions; PDF, Office, and image extraction use Docling, while audio/video transcription uses the configured service, which is shown in **Models in use**. Application pages require sign-in; file data and actions use authenticated, workspace-scoped APIs. Its sign-in action returns the user to `/files` after login. The library does not yet preview or play original binary files; it shows indexed extracted text where available. The chat page keeps a small navigation route to the library while retaining its current knowledge panel for convenience. Empty-chat guidance changes based on whether files are uploaded, being processed, awaiting approval, or indexed; source-less answers explicitly state that no supporting passages were returned. After sign-in the UI displays configured provider/model IDs. The workspace pages adapt to mobile screens, with touch-sized controls and safe-area spacing for iPhone.

The Assistant is the landing page at `/` and `/assistant`. Its diagnostic maps show configuration and recorded diagnostics where available, not live service health. Step texts live in `frontend-service/public/how-map.js`.

The `/ops` page reports helpful feedback, median and p95 execution time, and the share of recorded query attempts that complete in the selected workspace over a rolling 7, 30 or 90 days, including sample sizes. Feedback is not a correctness measurement; completion includes refusals and cached answers and is not uptime. Measurements begin after the feature is enabled, exclude requests rejected before execution and may be incomplete if recording fails. Cost per query is an estimate from the provider price table, not an invoice: every provider call made while a query runs is tagged with that query. The median and mean cover only queries whose calls all succeeded once with known tokens and prices; the note shows how many calls lack a price, in which case the true cost is higher. Queries recorded before this attribution existed are not counted. The page also shows current retrieval settings, prompt versions and up to 50 recorded improvement events; this is not a complete change history. Workspace members can triage down-votes and recorded failures, maintain incident notes and select known stages for the debrief map. Newly recorded generation failures link to their diagnostic while it is retained; failures before generation and older failures may not have one. Notes persist until the workspace is deleted and may outlive their source signals; do not put secrets or sensitive excerpts in them. See the limitations and manual incident workflow in `docs/operations.md`.

The assistant puts chat before the explanatory sections and shows browser-observed
duration, source count and available model/cache metadata with each answer.
When an answer has a diagnostic ID, its diagnostic view highlights only
recorded generation and grounding information on the shared map. Unmarked steps
are unknown rather than necessarily skipped. New diagnostics measure search
(including preparation, embeddings and deduplication), reranking, answer and
grounding durations when recorded; older records and other stages lack timings.

LLM safeguards are layered and intentionally scoped: question sizes are bounded; an optional comma-separated `RAG_GUARDRAILS_DENIED_TOPICS` policy rejects matching questions before agent planning or retrieval; Infomaniak text-provider requests redact detected email addresses, formatted phone numbers, and Luhn-valid payment-card numbers from embedding, reranking, planner, answer, and structured-extraction inputs, and the same patterns are masked in generated answers. This is pattern-based masking, not comprehensive PII detection; original documents remain stored and may be shown in workspace source excerpts, and media sent for Whisper transcription is not redacted. Retrieved passages are marked untrusted; planner output is strictly validated; agent tools are read-only and workspace-scoped, with at most three searches per run. Infomaniak chat completions have a configurable `RAG_GUARDRAILS_MAX_COMPLETION_TOKENS` limit (default 512), and a second structured model call checks answer grounding, abstaining when support is not confirmed. These controls do not provide general-purpose moderation or guarantee factuality; a model-based verifier can still make mistakes. Request limits are in-memory (30 direct queries and a configurable agent-run limit, default 30 per minute per client address, each counting plain and streamed requests together, plus a 300-request global-per-client window), not distributed. Set `RAG_AGENT_QUERY_RATE_LIMIT_PER_MINUTE` to tune the agent route. Completion-token limits do not cap prompt, embedding, reranking, or transcription usage and are not a monetary spending cap. The offline provider uses a deterministic passage-membership check instead of a model verifier. Agent tool approval is not needed for the current read-only tools; add it before introducing write-capable or high-impact actions.

The assistant explains model-based extraction as a pattern for returning typed fields, computing values from supplied facts, and estimating or forecasting outcomes. This application does not currently use a separate extraction-model service: its document workflow extracts text, indexes passages, retrieves evidence, and generates answers with the configured provider. Typed output and constraints are not correctness guarantees; validate extracted values against source evidence, especially before consequential actions.


The private UI also supports workspace-scoped folder uploads and opening the indexed passage for a retrieved quotation. Source context is read from the workspace-scoped index, so opening a transcript does not submit its media for transcription again. Folder structure below the selected root is retained in object keys. The chat UI offers general, support, procedure, and summary answer profiles; profiles guide answer phrasing but do not alter retrieval or guarantee correctness. Answer feedback is summarized within the active workspace as helpful/not-helpful submissions; this user sentiment is not a measure of factual accuracy.

Agentic research is enabled by default in the private chat UI and can be changed in the collapsible search options. The application developer—not the LLM—selects the model and defines the harness: prompts, available actions, validation, and execution. The planner can propose only a bounded plan; backend code validates it, enforces workspace authorization, and executes the allowed read-only actions. With Infomaniak, the planner uses the separately configurable Gemma 4 31B IT model by default and structured output to select up to three focused searches; final answers continue using the configured chat model. For offline mode, set `RAG_OFFLINE_AGENT_PLANNER=ollama` to use local Ollama (default model `gemma4:31b`) for planning only; this setting does not enable AI chat, embeddings, or reranking. Ollama receives the question and the active workspace's indexed document IDs, filenames, and types, but not document contents. Its JSON-schema output is validated by the same strict planner checks. A local planner request failure returns `503 Service Unavailable`, and there is no silent fallback. Otherwise offline planning remains deterministic and uses one fixed search query without a model-provider call. Regular chat bypasses the agent planner. Planner JSON is checked server-side for exactly the required fields, valid JSON types and bounds; duplicate fields, trailing values, unknown/missing fields, and malformed JSON are rejected. Invalid plans fail with `502 Bad Gateway`. It receives metadata for at most 100 indexed documents in the active workspace. Search results are deduplicated and reranked against the original question; answers include source passages and a collapsed trace of planning, tools, and answering. The UI's trace now adds a concise, deterministic summary of the planned searches and returned source count before the detailed tool trace and source cards. This explains observable application actions, not the model's private reasoning or reasoning tokens. This first agent is read-only: it cannot modify/delete documents, run SQL, or trigger transcription. The run is bounded to one planning call, at most three searches and one answer. The authenticated endpoint is `POST /api/agent/query` with the same `question`, `source`, `documentType`, and `assistantMode` fields as `POST /api/query`; it returns `answer`, `sources`, `steps` and `maxSteps`. `POST /api/agent/query/stream` and `POST /api/query/stream` take the same bodies and answer with server-sent events: `step` (a completed agent step), `draft` (`{"text":...}`, answer text as it is generated, before the grounding check), then one `result` (the same JSON as the non-streaming endpoint) or `error` (`{"status","message"}`). For an answer whose grounding check passed and that cites sources, `POST /api/query-diagnostics/{id}/follow-ups` (the `diagnosticId` of the answer) returns `{"questions":[...]}`, at most three questions the planner model suggests (`RAG_GENERATION_FOLLOW_UPS`, default on, within `RAG_GENERATION_FOLLOW_UPS_BUDGET`, default 4 s). The UI asks for them only when the reader clicks "Suggest questions". The draft is not the answer: if grounding fails, `result` carries the abstention text instead, and the UI replaces the draft with it. A query that fails before any event is sent returns its normal HTTP error. Ollama and Infomaniak produce the draft piece by piece; offline mode sends it in one piece. Infomaniak output is redacted as it streams: text is released word by word, and anything that could still become part of an e-mail address, phone number or card number is held back until it is complete, so the pieces add up to exactly the redacted answer. A cached answer has no draft. The chat UI uses the streaming endpoints. Structured planner failures are surfaced rather than silently replaced by an unsafe fallback.

The former public demo has been removed. Nginx checks Ask and Library HTML through `security-service` (`/security/me`) and the restricted Admin HTML through `/security/page-access`, redirects anonymous users to sign-in and fails closed on backend errors. Public offline, access-denied and sign-in failure notices and static assets remain accessible.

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

The response contains a job ID; poll `GET /api/indexing-jobs/{id}` with the same Bearer and workspace headers until `COMPLETED` or `FAILED`. Reindex jobs only process chunks in the selected workspace with missing or stale model versions and are safe to retry. Reindexing can switch models only at the same vector size. The `chunks.embedding` `halfvec` column gets its dimension from `RAG_EMBEDDING_DIMENSIONS` during initial Flyway migrations (default 800). At startup, rag-service compares the stored dimension with the configured dimension; if they differ, it refuses to start. An existing database needs an explicit compatible migration or replacement with a fresh database; replacing a volume deletes its contents. Reindex or re-upload documents as appropriate. Requests are validated; blank and oversized input is rejected.

Run the full suite with `./mvnw verify`; it is the same command CI runs and
needs only a running Docker daemon. The class name decides where a test runs:
`*Test` classes run in the `test` phase (surefire) and need no Docker, network
or environment variables; `*IT` classes run in the `integration-test` phase
(failsafe) against Testcontainers. The wrapper `./scripts/testing/test.sh`
offers the common lanes:

| Command | Runs |
| --- | --- |
| `./scripts/testing/test.sh` / `./mvnw verify` (default, CI) | Unit and integration tests, then the coverage floor on their merged coverage (needs Docker) |
| `./scripts/testing/test.sh unit` / `./mvnw test` | Fast loop: `*Test` only, no Docker, no coverage floor |
| `./scripts/testing/test.sh tag security` | Only tests tagged `security`, `error` or `negative`, in both lanes; the floor is reported, not enforced |
| `./scripts/testing/test.sh load` / `./mvnw -Pload -pl rag-services/rag-service -am verify` | Concurrent RAG load regression (separate CI job) |
| `./scripts/testing/test.sh frontend` | Browser smoke test of the static frontend against a stubbed backend (needs a Playwright Chromium) |

`./scripts/testing/test.sh` forwards any extra arguments to Maven (for example
`./scripts/testing/test.sh unit -Dtest=RagServiceTest`, or
`./scripts/testing/test.sh -Dit.test=SqlInjectionIT` for one integration test). ArchUnit enforces package
dependency boundaries, cycle-free slices, and the RAG stage direction
(`preparation` → `retrieval` → `generation`, with no backward dependencies).
Application code outside the stages is grouped by feature: `service` holds the
query and agent orchestration, `improvement` the feedback and self-improvement
loop, and `document` the read-side document features; the stages must not
depend on the two feature packages. All PostgreSQL integration tests share one
disposable pgvector Testcontainer (`SharedPostgres`); each store test class gets
its own database in it, and Spring tests that extend `AbstractApplicationIT`
share one cached application context with the `test` profile
(`src/test/resources/application-test.yml`). Without Docker the integration
phase fails instead of skipping tests.
`RagPipelineContextIT` starts the whole application with the
offline models, real Flyway migrations, and in-memory object storage, then
walks one document through upload text, screening, approval, indexing,
retrieval, and a cited answer, and checks workspace isolation.

`./mvnw verify` writes JaCoCo reports under each Java module's
`target/site/jacoco/`, built from unit and integration coverage merged
(`target/jacoco-merged.exec`). The `rag-service` and `extractor-service`
verification fails below 93 % lines / 80.5 % branches; CI prints the
`rag-service` totals in its log. Shared API, Spring, Docling, security, and
quality-agent modules also produce independent reports instead of relying only
on downstream execution. Raise the floor when coverage rises. Each run is
measured on its own.

The `Frontend*SmokeTest` classes (in `tests/rag-evaluation`, tag `frontend`) load the
Assistant, Files, and Operations pages in headless Chromium. A loopback server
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
stubbed JSON and the real API. The Chromium DevTools Protocol records precise
JavaScript function/range execution and writes
`tests/rag-evaluation/target/frontend-js-coverage.txt`, normalized separately
for the legacy and redesigned frontends. Unloaded scripts are reported instead
of failing the behavioral suite. Install the browser once with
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

For authenticated, **paid Infomaniak-backed** end-to-end quality checks, start
`dev_test_2` and install Chromium with
`sh scripts/testing/install-playwright-browser.sh`, then run
`sh scripts/testing/live-gate.sh` (all currently registered live suites).
The evaluation checks the API pipeline before creating test data and cleans up
temporary workspaces and uploads. `extraction-live` indexes a generated one-page
PDF through extractor-service; `browser-live` checks the browser workflow.
Set `-Drag.evaluation.agentic=false` on `browser-live` for direct queries. The
`agent-live` guardrail check needs `RAG_GUARDRAILS_DENIED_TOPICS="synthetic blocked marker"`.
`corrective-live` measures corrective retrieval and writes `tests/rag-evaluation/target/corrective-evaluation-report.json`
(see `docs/corrective-rag-calibration.md`).
The old `*-local`, `ollama-context`, and `local-model-browser` suites are retired;
the offline provider cannot measure real answer quality.

To score actual HSLU responses and retrieved passages with RAGAS, run
`sh scripts/testing/run-infomaniak-hslu-ragas.sh` against the selected
Infomaniak environment. This uses Infomaniak for both application answers and
scoring; it indexes
the manifested HSLU and synthetic error-case documents, cleans up its workspace,
and saves scores under ignored `tests/results/ragas/`. It makes paid
Infomaniak calls and requires explicit paid-evaluation consent.

The same RAGAS command also indexes four synthetic error-case documents from `tests/evaluation-documents/rag-error-cases/`: conflicting approved values, a superseded policy version, a missing response deadline, and an ambiguous OCR amount. Their reference cases expect conflict recognition, current-version selection, abstention, and explicit uncertainty respectively. Deliberately malformed PDF/PNG/JPEG files live separately under `tests/upload-validation/invalid-files/`; the upload unit test checks they are rejected before storage, since malformed binary files cannot be meaningfully evaluated by RAGAS.

Six additional observatory QA cases were generated with Meta's [Synthetic Data Kit](https://github.com/meta-llama/synthetic-data-kit) from `tests/evaluation-cases/synthetic-planner-seed.txt`, manually checked against that fictional source, and included in the JUnit agent evaluation. See `tests/evaluation-cases/synthetic-planner-qa.json` for the expected facts. These cases are held-out quality checks, not training data.

GitHub Actions runs the Maven test suite, validates the base, `dev_test_2`, and
optional tracing Compose files, and builds the `rag-service`, `frontend`, `extractor-service`, and custom `keycloak` images on pull requests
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
`./scripts/testing/test.sh load`; CI runs it as its own job. It sends 256
unique synthetic queries through embedding, retrieval, reranking, answer
generation, and grounding with 16 concurrent workers, checks every response and
requires completion within 20 seconds. This is a deterministic application
concurrency regression with stubbed providers and storage, not a production
capacity benchmark; it makes no network or paid AI calls.

For a full browser workflow test against the running Infomaniak-backed stack,
run `sh scripts/testing/test.sh eval browser-live`. It requires Playwright
Chromium and Keycloak admin credentials, uploads a unique synthetic text file,
screens and approves it, checks a cited answer, and removes the file and index
after any active job finishes. This test makes paid provider calls.

Local RustFS stores original files; the application reads UTF-8 text and sends PDF, Office, and PNG/JPEG originals through the required private extractor to Docling for Markdown extraction. Other binary formats, distributed workers, ingress/DNS/TLS and backup automation are intentionally deferred from this MVP. Configure TLS at the ingress or reverse proxy before exposing the API beyond a trusted private network.

The Compose stack also includes Portainer CE at `https://localhost:9443` for Docker management. Its port is bound to loopback; connect to the VM through SSH port forwarding rather than exposing the UI publicly. Portainer has access to the Docker socket and therefore effectively has host-level control.

Host firewall rules are managed outside this repository; keep inbound access restricted to the intended ingress and administration paths, and retain the Infomaniak/OpenStack ingress firewall. The supported application deployment uses Docker Compose.
