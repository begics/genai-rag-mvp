# Test plan: dev_test and the preprod VM

Status: Tier 0-2 selection is implemented. Tier 3 smoke tooling exists but runs
manually because it can incur provider charges.

## Why the current gate is slow

`scripts/testing/pre-push-dev-test.sh` is an optional manual local gate; it is not installed as a Git hook and does not run automatically on push. Promptfoo's `package.json`, lockfile, and installed Node dependencies are under `tests/promptfoo/`; invoke npm with `--prefix tests/promptfoo`. When run, the script does:

| Step | Cost driver | Needed on every gate run? |
| --- | --- | --- |
| `./mvnw test` | Measured: about 19 s, including the pgvector Testcontainer | Yes |
| `./mvnw ... RagServiceLoadTest` | Second Maven JVM; stubbed providers, no network | Cheap, but can share the first run |
| `npm --prefix tests/promptfoo ci`, Playwright install, `playwright install chromium` | Reinstalls on each gate run (about 660 MB of `node_modules`) | No; only when the lockfile changes |
| `compose up --build` with the `docling` profile | About 4.4 GB Docling image; the README says the first PDF conversion can take several minutes | Only if ingestion changed |
| `eval:rag:local` | 3 text cases on local Gemma chat, embeddings and rerank | A smoke subset is enough |
| Stop Langfuse, then `eval:rag:hslu:local` | 6 cases; uploads a PDF and a PNG (Docling plus vision) | Only if ingestion or retrieval changed |
| `eval:ragas:hslu:local` | Qwen3-8B judge over the HSLU and error-case questions | Only if retrieval or prompts changed |
| Restart Langfuse, wait up to 1200 s | Restart cost | Avoidable if it is never stopped |
| Two Playwright browser E2Es | One does real local inference | Keep one |

I measured only the Maven step. The other timings are not measured here; the README and HANDOFF.md describe them as taking several minutes. HANDOFF.md also records that the full gate has not yet passed end to end. The cause was a 50 KB Markdown file that dead-lettered during local screening, and the fixes have not been re-run.

CI already runs the Maven suite, Compose routing checks and the image build (`verify`), and the no-inference browser check (`ollama-context-browser-e2e`). The local gate repeats the Maven step and adds the inference tiers.

## Principle

Run the cheapest test that can catch the kind of change that was made. Select the tier by what changed, not by "everything on every change".

## Tiers

### Tier 0: baseline local checks, target under 2 minutes, no inference, no Docker stack
- `./mvnw -B test`. Run `RagServiceLoadTest` in the same invocation (`-Drag.load-tests=true`) instead of a second Maven run.
- `npm --prefix tests/promptfoo run test:eval`. Run `npm --prefix tests/promptfoo ci` only if `tests/promptfoo/package-lock.json` changed, and install Playwright only if a browser tier will run.
- `docker compose config --quiet` for the base, `dev_test` and `preprod_test` files. CI already checks the provider routing.

### Tier 1: dev_test smoke, only when a module's `src/main` or prompts changed, target about 5 to 10 minutes
- Start Traefik, `file-service`, `rag-service`, and their dependencies. Leave Docling and Langfuse off. Use `--build` only when sources changed; Docker's layer cache keeps rebuilds short.
- `npm --prefix tests/promptfoo run eval:rag:local` (3 synthetic text cases, no PDF or image).
- `scripts/testing/ollama-context-browser-e2e.cjs` (no inference; also checks expired-session sign-in recovery and question preservation).
- Keep one inference browser test, `scripts/testing/local-model-browser-e2e.cjs`.
- Do not stop or restart Langfuse in this tier.

### Tier 2: dev_test deep, path-triggered or run manually
Run it when the change touches any of these:

| Changed path | Run |
| --- | --- |
| `file-service/**/DoclingDocumentParser`, `S3DocumentReader`, upload or indexing services, `model/*Vision*` | `--profile docling --profile llama-reranker` plus `eval:rag:hslu:local` |
| `rag-service/**/RagService`, `TextChunker`, `JdbcDocumentStore`, rerankers, prompts, or migrations | `eval:ragas:hslu:local` (stop Langfuse first) |
| `AgentService`, `AgentPlanner` | `eval:agent:local` (several minutes, as README notes) |

This tier also runs before a release, or on a schedule if you want nightly coverage.


### Tier 3: preprod VM smoke after deploy, Infomaniak calls, kept minimal
Goal: prove the deployed VM routes to Infomaniak and the full pipeline works, with the fewest billable calls.

1. No-cost checks first, with no provider calls:
   - `/actuator/health` is `UP`.
   - `GET /api/pipeline-info` reports Infomaniak chat, embedding and rerank routes, and the expected embedding dimension. This is the VM counterpart of `local-provider-guard.mjs`.
2. One paid pass using a temporary workspace:
   - Upload one small synthetic text file (screening chat call, embedding call).
   - Ask 2 questions: one answerable with a known marker, one with no evidence. Each question costs about 1 embedding, 1 rerank, 1 answer and 1 grounding call.
   - Skip the agent planner here; it adds a chat call and is covered by Tier 4.
   - Delete the workspace and uploaded objects afterwards.
3. Budget: about 1 screening + 1 embedding + 2 x (1 embedding + 1 rerank + 1 answer + 1 grounding) calls, so about 10 calls per run. I did not look up Infomaniak pricing, so this is a call count rather than a cost.
4. Run it after a deploy, not as part of routine local push checks.

Open item: `tests/promptfoo/rag-session.mjs` only accepts `localhost`, `127.0.0.1`, `app.localhost` and `auth.localhost`. A VM smoke therefore needs an SSH tunnel to the VM's loopback ports plus matching Keycloak hostnames, or a small change to that guard limited to an explicit allow-listed VM host. I have not verified which one works with the VM's Keycloak public URL, so this needs a check before implementation.

### Tier 4: paid live evaluation, release gate only
Keep the existing opt-in `live-agent-e2e` job (browser E2E, RAG and agent evaluations with real Infomaniak models). Run it before a release or after changing the planner, never per push.

## Script exit codes

| Exit code | Meaning | Script result |
| --- | --- | --- |
| 0 | All blocking checks passed | Success |
| 1 | Tier 0 failure (Maven, Compose config) | Failure |
| 2 | Tier 1+ warning (Docker stack, Eval, Browser, Deep suite) | Warning; baseline checks passed |

These exit codes describe the manual script only; they do not enforce or block a Git push. Use GitHub Actions and repository rules when remote checks must be required.

## Implemented changes

1. The manual gate script (`scripts/testing/pre-push-dev-test.sh`) selects a tier from
   `git diff --name-only <remote>..HEAD`, defaulting to Tier 0 for docs-only or
   tests-only changes. Tier 2 deep suites are triggered by path
   (`deep_ingestion`, `deep_rag`, `deep_agent`).
2. `npm --prefix tests/promptfoo ci` and Playwright install are gated on lockfile changes or browser tiers.
3. The load test is a first-class Maven profile (`-Pload`) and is also run in
   the `all` profile; it is no longer a separate ad-hoc invocation.
4. Langfuse is no longer stopped/restarted except when the Tier 2 RAGAS run
   needs the memory.
5. `scripts/testing/preprod-smoke.sh` (and `preprod-smoke.cjs`) implement Tier 3 with a
   hard cap on provider calls and cleanup in a trap.
6. Maven test profiles (`unit`, `integration`, `security`, `load`, `error`,
   `negative`, `all`) select suites by JUnit 5 `@Tag`; `scripts/testing/test.sh` is a
   friendly wrapper. CI runs the six non-`all` profiles as a parallel matrix.

## Decisions needed

- For Tier 3, should the guard in `tests/promptfoo/rag-session.mjs` be relaxed for one allow-listed VM host, or should the smoke run through an SSH tunnel to the VM's loopback ports? The guard currently accepts only `localhost`, `127.0.0.1`, `app.localhost` and `auth.localhost`.
