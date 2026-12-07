# FOR-SLaven: Document screening and human review

## What changed

New document indexing requests scan original uploaded bytes with ClamAV before extraction or transcription. Files with malware detections or scanner outages are blocked before any text/media is sent to AI. A file that passes the scanner proceeds to text extraction and model screening, then pauses for a person's approval. Only an explicit approval sends its extracted text to rag-service, where it is chunked, embedded, and saved in the RAG index. Rejection clears the extracted text and does not index it.

The model returns observations with exact quoted evidence, a source location, an indicator category, and uncertainty or missing information. It does not issue a fraud/not-fraud or safe/unsafe verdict. Neither model screening nor antivirus proves that a document is safe; the reviewer still needs to inspect it and verify important claims independently.

The expanded system map in the private UI now shows the order of the uploaded-file scan, text extraction/transcription, evidence screening, owner approval, and indexing. It identifies ClamAV as a private Compose component and shows the configured screening/planner model after sign-in; this is configuration information, not a live scanner-health check. The UI also clarifies that direct text submissions have no original uploaded file for ClamAV to scan.

## Provider and executor limits

The synchronous RAG query waits for each AI operation, so a slow remote provider can occupy a servlet request thread. The code now gives OpenAI-compatible Infomaniak chat/embedding calls an explicit request timeout and bounds rerank/transcription HTTP connect and read times separately. It also limits concurrent provider operations with a shared semaphore. The semaphore rejects immediately at capacity with HTTP 503, rather than letting an unbounded line of provider calls build up. Its scope is one application process, not a cluster-wide limit.

Micrometer records provider call duration/count, provider errors and rejections, current active calls and the configured capacity. The indexing executor has active-worker, queue-depth, remaining-capacity, and rejection metrics. It is intentionally bounded to two workers and a 100-task queue; if a new submission is rejected, the durable job is marked failed and the caller receives 503. This avoids telling clients a rejected job was accepted. Operators can read the exposed Actuator metrics endpoint only after authentication.

On application startup, persisted queued jobs are dispatched into the bounded executor. If the executor fills during recovery, the dispatcher stops without failing those older jobs, then periodically retries them as queued tasks finish. Each query fetches at most 100 jobs while excluding IDs already reserved for dispatch, so memory and repeated database work stay bounded by executor capacity rather than total backlog size. A synchronized in-process dispatch reservation prevents a concurrent API submission and recovery scheduler from both submitting the same job; it also ensures an API request waits for the current queue-admission attempt and sees its rejection instead of returning success prematurely. This keeps restart recovery compatible with a bounded queue instead of assuming every durable job fits in memory at once. Jobs already in `PROCESSING` are reclaimed only after their PostgreSQL lease expires; the running instance renews the lease, and the attempt number fences every later state write, so overlapping instances during a rollout cannot both own a job.

Whisper transcription now starts one overall deadline before the provider submission and carries it through polling and transcript download. Before each HTTP request, the remaining time is used as that request's maximum read timeout, and polling sleeps only for the lesser of the configured interval and remaining time. Thus a slow in-flight request cannot continue past the whole transcription budget by the full configured read timeout.

These are not a reactive rewrite and do not reduce provider latency. A query still waits for embedding, database retrieval, reranking, answer generation, and grounding verification; the changes bound resource usage and make failures/latency observable. If metrics later show request-thread pressure, add durable asynchronous query jobs with separate capacity, rather than simply making every remote call asynchronous and losing request/job ownership.

## How the flow works

1. The upload is stored in S3-compatible storage, and the app records who uploaded it and when.
2. The indexing job extracts text and persists it temporarily so the worker can recover without repeating extraction unnecessarily.
3. Before extraction, the S3 reader sends the original file bytes to the private ClamAV daemon using its INSTREAM protocol. It continues only for a clean scanner response; a detection or communication/protocol failure blocks the workflow.
4. The screening adapter sends extracted text through the existing provider PII redactor. It requests a bounded JSON result with at most eight evidence-based findings and no verdict or risk score.
5. Text up to 2.5 million characters is split into overlapping windows of at most 100,000 characters. Before storing a finding, the app checks that its evidence is an exact quotation from the submitted window and preserves the excerpt's source offset and local line/page position. Large documents can trigger at least 25 model calls. Invalid model output and offline screening fail closed.
6. The job enters `AWAITING_APPROVAL`. The owner can approve or reject it. Approval queues the job for indexing; rejection clears its text.
7. The job records submitter, upload, screen, reviewer, and indexing metadata for later review.

The existing controller → service → store/provider boundaries remain in place. The worker still owns the indexing lifecycle, while the store enforces state transitions and the workspace-scoped controller/service layer handles owner actions. Re-embedding jobs are separate and do not need to rescreen unchanged source text. Existing jobs are preserved by making review mandatory only for new ingestion jobs.

## Decisions and alternatives

- **Require approval for every document:** Auto-approval based on model output could turn uncertain classification into access. The chosen rule keeps the model advisory and makes approval explicit in every case.
- **No verdict, score, or categorical summary:** The model reports only observations and uncertainty, which reduces the chance that reviewers treat an uncertain classifier output as a fraud determination.
- **Require quoted evidence and verifiable locations:** Exact quotations make findings inspectable, and line/page locations are computed from the extracted input and checked against the model's location claim. Quotes are checked against the PII-redacted provider input, so masked contact details may appear as redaction markers.
- **Fail closed:** Offline mode cannot produce a screening result, and oversized text is not silently truncated. This prevents accidental unreviewed indexing, at the cost of making indexing unavailable until screening is configured.
- **Fail closed on antivirus outages and detections:** A scanner outage must not silently bypass the gate. The source remains in object storage for an administrator to inspect or retry after the scanner recovers; it is not extracted or sent to AI.

## Important limits and risks

- The model can overlook indicators or raise unsupported concerns. The reviewer must inspect the original source.
- ClamAV signatures can miss threats, and scanner health/signature freshness remain operational responsibilities. A successful scan is not proof of safety.
- Text and transcripts are sent to Infomaniak for screening. The text request uses PII masking, but the original audio/video sent to Whisper is not redacted.
- PDF, Office, and image uploads are parsed by the private Docling service after ClamAV scanning. Docling callbacks and remote services are disabled; the service is not host-published. Parser isolation and CPU/memory limits remain container-level operational concerns, not a per-document sandbox.
- Search query and filter values are bound parameters in PostgreSQL statements; integration coverage verifies SQL-injection-shaped filters do not escape workspace scope.
- Old indexed content is not retroactively screened.
- The database migration is local code only; it has not been applied to the VM. Do not deploy or migrate without explicit approval.
- Live evaluation scripts automatically approve only their synthetic test documents. They are test automation, not a bypass for normal UI/API use.

## Files and verification

The implementation is centered on `IndexingJobWorker`, `IndexingJobStore`, `IndexingJobService`, `S3DocumentReader`, the ClamAV scanner, the `DocumentRiskScreening` adapters, and migration V12. The browser review UI and its CSP hash were updated; the API exposes workspace-scoped approve/reject actions. The system map names the scanner and screening model alongside the visible review gate. Provider call limits, timeouts, Micrometer metrics, and queue-saturation handling are configured in `InfomaniakAiModels`, `ProviderCallLimiter`, and `IndexingConfiguration`. README and handoff documentation describe the gate and its limits.

Existing Java tests cover evidence and location validation, prompt-injection handling, PDF page/text bounds, SQL-injection-shaped filters, worker ordering, service transitions, workspace-scoped API access, PostgreSQL persistence, ClamAV protocol streaming, detection, and scanner outage behavior. Additional tests cover provider limits, timeout configuration, executor saturation, dispatch-race behavior, bounded backlog queries, and Whisper's remaining-deadline budget. The targeted Maven command could not start: the sandbox denied execution of the Maven binary under `~/.m2/wrapper/dists`; therefore these latest Java changes remain uncompiled and untested. `git diff --check` and YAML parsing pass. No provider call or deployment was performed.

## Transferable lessons

- Put a security gate in the durable job state machine, not only in the user interface. Otherwise a legacy API route or restart recovery path can skip the intended policy.
- Treat classifier output as untrusted input too: validate its schema, bounds, source position, and supporting evidence before showing or acting on it.
- Keep malware scanning in front of document parsing and model calls, and fail closed if the scanner cannot give a clean result.
- Keep model observations separate from authorization. Evidence and uncertainty can inform a person, but should not grant permission to index.
- When changing inline browser code under hash-based CSP, recalculate the hash and keep a test that verifies it against the actual HTML.
- ClamAV is memory intensive; size the VM for the scanner in addition to the application, database, and object store, and keep signature updates and scanner health monitored.
- A durable queue can outlive the capacity of an in-memory executor. Recovery should leave overflow work durable, retry it when capacity returns, and track submissions to avoid filling the executor with duplicate attempts.
- When a request and recovery scheduler can dispatch the same durable item concurrently, the reservation must cover both queue admission and rejection handling; otherwise a request can report acceptance even though its submission was rejected.
- A timeout checked only between polling requests is not an end-to-end deadline. Carry one deadline through submit, each bounded request, sleeps, and final download.

## Learning note: showing token generation inside RAG

This historical note describes the former public demo; that demo has since
been replaced by the authenticated invoice walkthrough.

The linked LinkedIn post explains that a language model processes a prompt, scores possible next tokens, chooses a token, and repeats until it has an answer. That is a useful model-internals lesson, but it is not the whole story for this application: a RAG system first checks workspace access and retrieves passages, then supplies a selection of those passages alongside the question. Once the model has drafted its answer, application logic checks grounding and returns source references. The distinction matters because a fluent model response and a relevant-looking citation do not independently prove a claim.

The demo and signed-in UI now use the same original, responsive six-step diagram: scope the question, retrieve context, prefill the prompt, decode tokens, check grounding outside the model, and return the answer with sources. It explains the prefill/decode split and the role of KV caching without pretending that this application streams visible tokens; the current UI receives the provider's completed response. The diagram is inserted into the existing architecture explanations rather than the chat composer, so it remains optional system detail and does not compete with the user's main task.

The design is intentionally an original HTML/CSS flow, not a downloaded or redrawn copy of the LinkedIn artwork. This avoids turning somebody else's graphic into an app asset while still teaching the underlying idea. The figure credits and links to the author's post; separating inspiration from copied expression is a practical way to respect creator attribution and keep the new visual specific to this application's retrieval, authorization, and validation stages.

One shared stylesheet supplies the same visual rules on the public demo and private workspace. Keeping the diagram in semantic HTML (an ordered list with meaningful headings and descriptions) lets it reflow into a compact two-column layout on phones, remain selectable text, and work with assistive technology. It also avoids adding a raster image, third-party image request, JavaScript rendering dependency, or a new inline script/style block. The signed-in page uses a self-hosted stylesheet permitted by the existing Content Security Policy, so the hash-authorized inline UI code does not need to be weakened or recalculated.

The test addition checks that the public demo can load the shared stylesheet and exposes the conceptual diagram and source attribution. The existing security test verifies inline CSP hashes against the actual signed-in HTML, which should continue passing because the change only adds markup outside the inline blocks. A useful next validation is to open both pages at desktop and mobile widths and confirm that the optional diagram wraps without horizontal scrolling; a source-level test alone cannot prove visual balance.

### Transferable lessons

- Explain systems at the boundary between components: retrieval is an application step, generation is a model step, and grounding/citation checks happen outside the model.
- Label conceptual visuals honestly. Do not imply that token-level internals are a live trace or that citations guarantee factual correctness.
- When adapting a linked graphic, preserve the idea in an original composition, credit the inspiration, and avoid reusing the underlying image without permission.
- A shared semantic structure is often more responsive and accessible than embedding a fixed-size infographic; keep the visual decoration separate from the meaning.
- Check Content Security Policy when adding UI assets. Self-hosted external CSS can be allowed narrowly without broadening inline-script permissions.

## Learning note: opting into a local Gemma planner

The offline provider is still deterministic by default. It hashes text for placeholder embeddings, returns a canned chat answer, passes retrieval candidates through without model ranking, and creates a single-query agent plan without calling a model. Those pieces make tests and a credential-free demo predictable, but they are not semantic AI services. The local Gemma change is deliberately narrow: setting `RAG_OFFLINE_AGENT_PLANNER=ollama` replaces only the agent planner. It does not silently turn the rest of the app into an AI-backed provider.

An agent plan is a small JSON object, not permission to run arbitrary code. The planner receives the question and a bounded list of IDs, filenames, and file types from the active workspace. It proposes up to three search strings and may nominate two listed files for comparison. The existing service remains responsible for validating those choices, enforcing workspace boundaries, and calling only its read-only search and comparison operations. The Ollama adapter asks `/api/chat` for JSON-schema-constrained output, then the shared structured planner validates the response again, including exact fields, JSON types, bounds, duplicate keys, and trailing data. Model-side schema mode helps generation conform; server-side validation is still the enforcement point.

Agent execution is single-pass: one planning invocation, at most three planned searches in one retrieval run, and at most one comparison, followed by an answer or abstention. Invalid plans fail before tools run; missing evidence does not trigger replanning. The six-step maximum in the response counts displayed trace entries, not provider calls. Provider-level retries, separate user requests and indexing jobs are outside that bound, and it is not a monetary cap or an end-to-end deadline.

The configured Ollama endpoint receives the question and file metadata, not document contents. The default URL `http://host.docker.internal:11434` is meant for the application running in Docker Desktop to reach an Ollama service on the host. A natively run app usually needs `http://localhost:11434`; other Docker hosts may require a different host address and Ollama network configuration. If the endpoint is overridden, requests go to that configured destination, so keep it trusted. The model name and timeout can be changed through `RAG_OFFLINE_AGENT_PLANNER_MODEL` and `RAG_OFFLINE_AGENT_PLANNER_TIMEOUT_MS`. Pull the model in Ollama before enabling the option.

If Ollama cannot be reached or returns an HTTP failure, the planner raises a specific unavailable error and the API returns `503 Service Unavailable`. It does not quietly use the deterministic planner, because that would make a request appear successful while doing materially different planning. A malformed or schema-invalid model response remains a `502 Bad Gateway`, distinguishing a service outage from an upstream response that the application cannot safely accept. Pipeline information identifies the configured planner model but is not a health probe.

### Transferable lessons

- Make optional model-backed behavior explicit in configuration and keep its blast radius small.
- Use a model's structured-output feature as a generation aid, then validate the exact response independently on the server.
- Keep authorization and tool execution in ordinary application code; a planner only proposes bounded input.
- Distinguish an unavailable model service from invalid model output, and do not conceal either with an automatic deterministic fallback.
- Document which request data reaches a model endpoint and how containers reach a host service; “offline” describes the provider configuration, not a guarantee if an operator points the local adapter at a remote URL.

## Learning note: explaining an agent run without exposing private reasoning

The private chat now gives a compact plan/evidence explanation inside the existing collapsible agent trace. It summarizes the workspace search queries that the application actually ran, whether a document comparison completed, and how many source passages came back from how many documents. Users can then inspect the existing step-by-step trace and expand the source cards to read the actual excerpts.

This is deliberately not a dump of model reasoning tokens or hidden chain-of-thought. A model-generated explanation can sound persuasive without being a faithful record of how the answer was produced. Instead, the short summary is assembled from application-owned trace steps and returned source references: it can be checked against observable actions, and it does not require another model call or new data sent to a provider. The UI uses `textContent`/text nodes for values from the API, rather than inserting model-selected query text as HTML.

The summary distinguishes the *plan* (searches/comparison) from the *evidence returned* (source passage and document counts). Counts do not prove that every answer claim is supported, so the existing excerpts and grounding behavior remain important; the UI invites the user to expand source cards rather than treating a source count as a correctness score.

### Transferable lessons

- When users ask to see reasoning, provide a concise, auditable explanation of actions and evidence rather than exposing private token-by-token reasoning.
- Prefer summaries derived from application events and validated outputs over an additional model-written rationale when the goal is transparency.
- Make evidence easy to inspect, and avoid presenting source counts as a measure of answer correctness.
- Render model-influenced strings as text, never as HTML.

## Learning note: showing the embedding and model data flow

The signed-in system details now trace a document from input to searchable index. Uploaded originals are held in RustFS and scanned before extraction; extracted text (or a transcript) is screened before owner approval. After approval, rag-service splits the text into ordered chunks using configurable `RAG_CHUNK_SIZE` (default 800) and `RAG_CHUNK_OVERLAP` (default 100) estimated CL100K tokens, then stages the workspace/job-bound artifact in RustFS. The same service then embeds each chunk in-process and persists chunk text, vectors, and embedding model IDs in PostgreSQL with the full-text index. The original upload remains separate from the temporary text/chunk artifacts and indexed records.

On a question, the application embeds the question with that same embedding model, combines PostgreSQL full-text and vector retrieval, and reranks the candidates by relevance to the question. The reranker sees the question and candidate passage text; up to five ordered passages become answer context. It only selects evidence candidates: it does not write the answer or establish that a claim is true. Deterministic offline mode leaves candidates in their retrieval order. The answer model receives the question and selected passages; a grounding checker gets the question, draft answer, and passages. Agent planning is a different request: it sees the question plus a bounded list of document IDs, names, and types, not document contents. Optional invoice extraction is another path and receives the selected document's text without changing its RAG index.

The document-screening classifier runs on extracted text or a transcript before indexing approval. It can return up to eight structured review cues in categories such as impersonation, payment redirection, credential requests, suspicious links, or malware/executable delivery, along with exact quotations and uncertainty. The application validates that each quotation occurs in the screened text and computes its location. These model-generated cues are not a fraud or safety verdict, and an empty findings list does not prove safety; human approval is still required. Offline mode has no screening model and fails closed instead of silently skipping the gate.

The GUI's provider-specific route note is important. Infomaniak receives the text payloads described above; the app applies only pattern-based masking for detected emails, phone numbers, and Luhn-valid payment-card numbers, and original audio/video sent to Whisper is not redacted. Local Ollama sends model inputs to its configured endpoint; embedding, reranking, answer, and extraction inputs are not generally redacted, although the document-screening adapter applies limited pattern masking. Verify that endpoint is genuinely trusted/local if the data is expected to stay on-device. In deterministic offline mode, normal indexing/search/chat uses local hash embeddings, pass-through ranking, and a canned response instead of model calls; screening fails closed. An explicitly enabled offline Ollama planner is the exception and sends only the question and document metadata.

This distinction keeps three ideas separate: embeddings encode text for similarity, a generative model writes an answer from selected evidence, and an application database stores searchable text and vectors. A vector is not a summary, not a generated answer, and not a privacy boundary; text still exists in the index, and model endpoints receive their documented inputs.

### Transferable lessons

- Explain both the data lifecycle and model payload boundary; users need to know what is stored as well as what leaves the application.
- Distinguish embedding inputs/outputs from the chat prompt and the database index.
- Describe privacy controls by provider and by operation rather than making a blanket “local” or “redacted” claim.
- Keep agent metadata separate from retrieved document contents, and state what each model component actually receives.

## Learning note: who selects the LLM harness and tools

The model does not independently choose its harness or gain access to tools. The developer chooses a model and implements the surrounding harness: prompt construction, the list of permitted actions, argument validation, authorization checks, and the loop that decides whether to execute a requested action and send a result back. A helpful analogy is a menu: the model may select among presented options, but the application decides what is on the menu, checks the order, and performs it. This distinction is essential because a prompt telling a model not to do something is not an enforcement mechanism.

The actual RAG application has two paths. Regular chat sends a question to the normal retrieval-and-answer service. When agent mode is selected, `/api/agent/query` invokes `AgentService`, which asks an `AgentPlanner` for a bounded plan; the Infomaniak planner emits structured JSON, while offline mode returns one deterministic search query. `AgentService` validates the plan and performs workspace-scoped searches, optionally comparing two eligible documents only when the user asks for comparison. The planner is not handed database access or arbitrary function execution. The client can select the app's agent path, but it does not select a runtime or install a new harness.

The public demo should explain this distinction because it is a learning experience; the private app should state it briefly in its existing optional system map because that is where users can enable agent mode and inspect its trace. Keeping the explanation out of the chat composer avoids delaying the core task. The copy must also distinguish the public demo's prepared-answer prototype from the live private application's actual bounded planner and tools.

Tests for this explanation are static-content assertions alongside the existing system-map and public-demo tests. These assertions guard against implying that the planner runs tools directly or that the demo makes live model calls. They do not prove the backend authorization behavior; that remains covered by the service and workspace-security tests.

### Transferable lessons

- The model proposes; application code authorizes and executes. Keep that responsibility visible to users and reviewers.
- Describe the harness as more than a prompt: it includes tool definitions, validation, access controls, execution, and the return loop.
- Explain the exact tools and limits this app implements rather than suggesting generic agent capabilities.
- Keep educational details optional in the working UI, but make them easy to discover where a user enables the related feature.

## Learning note: building a dedicated document library

The private RAG UI now has a dedicated `/files` library so document work is not hidden inside the question-and-answer screen. Users can choose a workspace, upload one or many files (including a folder), see storage consumption and processing state, filter by name/type/status, and perform operations on one or several files. The assistant still has its existing knowledge panel; this change adds a clear full-page management destination without risking a disruptive rewrite of the chat experience.

The page exposes only operations supported by the current application API: submit a stored object for screening, approve or reject a completed review, retry a failed job by creating a new idempotent request, inspect verified screening quotes and uncertainty, extract invoice fields with evidence, compare exact paragraphs in two supported documents, inspect indexed text chunks, and delete an inactive file together with its indexed data. Bulk screening and deletion are sequential requests and report partial failures instead of pretending the entire batch was atomic. Workspace IDs are sent with API calls, state changes include the existing CSRF token, and user- or model-supplied values are rendered with DOM text nodes rather than HTML.

Actions depend on the file type and lifecycle state. Text and Docling-extracted PDF/Office documents can be compared or used for invoice extraction; Docling extracts images; supported audio/video can be transcribed only when the configured provider makes that capability available. Files are not searchable immediately after upload: they pass through scanning/extraction, screening, explicit owner approval, and indexing. Status labels describe user outcomes while the detail pane gives the stage, retry schedule, errors, screening evidence, and activity timestamps.

There is an important API boundary: the existing content endpoint returns indexed text by chunk, but there is no authorized endpoint for retrieving the original binary. Therefore, the library can show indexed extracted text, but cannot yet provide an original PDF/image viewer or audio/video player. Showing a file name or object key is not equivalent to serving its content. A secure preview should be a separate follow-up: workspace-authorize the key, return a short-lived access URL or stream through the authenticated app, enforce response content types and download disposition, and keep object storage private. Video-frame analysis is not represented as a supported capability because the current documented flow transcribes media rather than examining frames.

The visual design uses a compact storage summary, high-signal state cards, a searchable/filterable file table, and a selected-file detail panel. On narrow screens the table becomes a stacked list and the detail panel moves above it; interactive controls retain large touch targets. Upload and dangerous delete/reject operations give explicit feedback/confirmation. Review findings are presented as evidence, uncertainty, and source location, with a reminder that the model output is not a safety verdict.

### Transferable lessons

- A dedicated management route can clarify a product without replacing the existing chat UI; reuse the current service/API contracts before building new backend behavior.
- Derive the available actions from the asset type and job state, and distinguish “uploaded,” “approved,” and “searchable” rather than using one vague success state.
- Batch operations over individual APIs are not transactions. Process them predictably and report what succeeded and what failed.
- Treat preview as a data-access feature, not just a frontend widget: original media playback needs an authenticated, workspace-authorized delivery path.
- Keep limits and provider destinations visible at the point where users choose to process a file, especially when original audio/video may leave the application.
- Responsive layouts need keyboard labels, visible focus, live status feedback, and a deliberate mobile alternative to a wide desktop table.

## Learning note: tracing with Langfuse

The application emits OpenTelemetry spans over OTLP/HTTP. `compose.langfuse.yaml` adds Langfuse's web and worker services plus dedicated PostgreSQL, Redis, and ClickHouse storage, and creates its event/media buckets in the existing RustFS service. Both `dev_test` and `preprod_test` include this layer; use separate Langfuse credentials and projects in each environment.

The Langfuse services use their own named data volumes rather than the RAG application's PostgreSQL and Redis. This avoids coupling Langfuse's storage lifecycle and Redis `noeviction` requirement to the app's cache, which uses a separate Redis service and eviction policy. The UI is published only on loopback; event and media objects use separate buckets in RustFS. Langfuse telemetry is disabled, and the example env files contain placeholders rather than working secrets; keep the project-key Basic authorization value with the matching environment's ignored Langfuse settings.

The app's OTLP exporter sends the Langfuse ingestion-version header and a Basic authorization header built from the Langfuse project's public and secret keys. A Spring profile loaded by the Langfuse Compose layer supplies these headers. Initialize a separate user and project per environment and set that environment's encoded project key in its ignored env file. The Langfuse UI remains loopback-bound; on the pre-production VM, access it through an SSH tunnel. A natively run app uses a different endpoint (`localhost:3000`) than a container (`langfuse-web:3000`) because each runs in a different network namespace; it must enable the `langfuse` Spring profile and set `LANGFUSE_OTEL_AUTHORIZATION`.

Langfuse is included for both `dev_test` and `preprod_test` as a shared Compose layer. The pre-production Compose configuration has not been deployed.

Validation exposed two environmental blockers rather than code failures: Docker Compose cannot read the sandbox-protected `~/.docker/config.json`, and neither the shell nor IntelliJ has a JDK that supports the project's Java 27 target (the IDE currently associates JDK 25). The YAML files were parsed successfully and `git diff --check` passed, but the merged Compose configuration and the targeted Spring test still need to run in an environment with Docker Compose access and JDK 27.

### Transferable lessons

- Treat an observability destination as an environment choice when local and deployed stacks have different operational constraints; a separate Compose override makes the boundary explicit.
- OTLP/HTTP ingestion is not just a URL: the endpoint path, Basic auth credentials, and version header must all agree with the collector.
- Keep stateful infrastructure private and independent when its persistence or eviction semantics differ from the application’s existing services.
- Use loopback-only host bindings for local administration interfaces and object storage; a Docker network endpoint is distinct from a browser-reachable host endpoint.
- Bootstrap the observability service before starting instrumented workloads when credentials are created interactively, and document the separate host/container URLs.
- Distinguish syntax validation from runtime verification. A valid YAML parse does not prove interpolation, service health, authentication, or trace ingestion.
