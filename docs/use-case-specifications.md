# Use case specifications

The main use cases in UC format. [Use cases](use-cases.md) lists every use case with the tests that fail if it
breaks; this document spells out who does what, in which order, and what happens when a step fails. Page names are
those of the web client: Ask, Library, How it works and Admin.

Actors: **Member** (a signed-in user with a workspace), **Full-access member** (may also import papers and search
catalogs), **Administrator** (a local Keycloak administrator: Admin page, audit trail, operating mode), **AI agent**
(an MCP client acting for a member), **Operator** (deploys and evaluates the service).

## UC-1 Add documents to a workspace

- **Primary actor:** Member. **Goal:** make documents searchable in a workspace, after review.
- **Preconditions:** the member is signed in, the workspace is selected, the service is not read-only or suspended.
- **Main flow:**
  1. The member opens the Library and adds files or a folder (text, PDF, Office, EPUB, RTF, HTML, JSON, images,
     audio, video).
  2. The service checks type and size, stores each file once per workspace under an ASCII name (non-ASCII letters
     spelt out, for example "Prüfung.pdf" as "Pruefung.pdf"), and queues an indexing job.
  3. ClamAV scans the original bytes; text is extracted (Docling for PDF and Office, transcription for media).
  4. A model screens the text and reports observations with exact quoted evidence, without a verdict.
  5. The job waits for review; the member reads the findings and approves.
  6. The text is chunked, embedded and indexed; the file shows as ready and is searchable in Ask.
- **Extensions:**
  - 2a. Unsupported type or too large: the upload is refused with the limit; nothing is stored.
  - 2b. The same content is already in the workspace: the existing file is reused.
  - 3a. Malware detected or the scanner unreachable: the job stops before any text reaches a model.
  - 5a. The member rejects the file: its extracted text is cleared and it is not indexed.
  - 6a. A provider is busy or down: the job is retried later (429 and outages are retryable).
- **Postconditions:** only approved documents are searchable; the job records who uploaded, screened and approved.
- **Covered by:** `DocumentUploadServiceTest`, `ExtractionServiceTest`, `IndexingJobWorkerTest`, `FrontendFilesSmokeTest`.

## UC-2 Ask a question and get a grounded answer

- **Primary actor:** Member. **Goal:** an answer from the workspace's documents, with sources, or an honest
  abstention.
- **Preconditions:** the workspace holds indexed documents.
- **Main flow:**
  1. The member asks in Ask, optionally scoped with @mentions, an answer preset (fast, balanced, deep) or a format.
  2. A follow-up is first rewritten into a standalone question using the chat's earlier turns.
  3. The service searches by keywords and vectors, reranks the candidates and checks whether they fit the question.
  4. A model writes an answer from the numbered passages only, citing them.
  5. A grounding check verifies every material claim against the passages.
  6. The member reads the answer with its sources and suggested follow-up questions; the response also reports the
     preset the question ran with.
- **Extensions:**
  - 3a. The passages do not fit: the question is rewritten and searched once more (corrective retrieval).
  - 3b. No evidence is found: the service says so instead of answering.
  - 5a. The check rejects the answer: one stricter answer is written and checked; if that fails too, the service
    abstains.
  - 4a. A provider is busy or not reachable: the member gets a retryable "try again" answer (HTTP 503).
  - 1a. With the difficulty router enabled and no preset requested, the service chooses the preset.
- **Postconditions:** a diagnostic record of the question, passages and decision is kept for seven days.
- **Covered by:** `RagControllerTest`, `GroundedGeneratorTest`, `QueryCoordinatorRouterTest`,
  `FrontendAssistantSmokeTest`, paid `corrective-live`.

## UC-3 Check a source

- **Primary actor:** Member. **Goal:** verify a claim against the original document.
- **Preconditions:** an answer with sources is shown.
- **Main flow:**
  1. The member opens a cited source.
  2. The source panel shows the passage in its surrounding text.
  3. For a PDF, the member opens the original at the cited page.
- **Covered by:** `FrontendSourcePanelTest`, `DocumentOriginalServiceTest`, `DocumentOriginalControllerTest`.

## UC-4 Find and import material from public catalogs

- **Primary actor:** Full-access member. **Goal:** add openly licensed papers and texts without leaving the Library.
- **Preconditions:** catalog search is enabled.
- **Main flow:**
  1. The member enters a topic (and optionally an author and years) and chooses catalogs: a group, one catalog,
     "RAG and IR research", "All" or "Automatic".
  2. The service asks the chosen catalogs at once; each answer streams in as it arrives.
  3. The merged list is ranked across catalogs; results found in several catalogs are shown once.
  4. The member imports a result: papers by arXiv id or DOI, open texts (for example a Swiss federal act from Fedlex
     by its SR number) by their identifier.
  5. The service fetches the item again from its own source, checks its licence and passes it to UC-1 from step 3.
- **Extensions:**
  - 2a. A catalog does not answer in time or refuses: it is listed as not answered; the others still show.
  - 4a. A result has no import route: it links to its source instead.
  - 5a. The licence does not allow it, or the item is not found: the import is refused with the reason.
- **Covered by:** `CatalogSearchServiceTest`, `ResearchCatalogConnectorsTest`, `OpenTextSourcesTest`,
  `FrontendCatalogSearchTest`, opt-in `FedlexLiveTest`, paid `fedlex-live`.

## UC-5 Let an AI agent use a workspace through MCP

- **Primary actor:** AI agent, acting for a member. **Goal:** search a workspace, ask grounded questions or search
  catalogs from another tool.
- **Preconditions:** the agent holds a bearer token from the realm `rag` with audience `rag-api` for a member who owns
  the workspace; for GitHub-brokered tokens, the member belongs to the admitted organization.
- **Main flow:**
  1. The agent sends `initialize` to `POST /api/mcp` with the token and `X-Workspace-ID`, then the
     `notifications/initialized` notification.
  2. It lists the tools: `search_workspace`, `ask` and `catalog_search`.
  3. It calls `ask` with a question; the service answers as in UC-2 and returns the answer and its sources as JSON
     text.
- **Extensions:**
  - 1a. The token is missing or invalid: HTTP 401. The member does not own the workspace: HTTP 403.
  - 3a. A required argument is missing or too long: the result has `isError: true` with the reason.
  - 3b. Unknown tool or method: JSON-RPC errors `-32602` and `-32601`.
  - 3c. More than 30 requests per minute: HTTP 429 with `Retry-After`; a busy or unreachable model provider: 503.
  - 3d. The service is suspended: refused with 503 (read-only mode does not stop searching and asking).
  - 3e. `catalog_search` without full access, or in read-only mode: a tool error, as on the web; without full access
    the tool is not listed at all.
- **Covered by:** `McpControllerTest`, paid `mcp-live` (`McpEvaluationClient`).

## UC-6 Delete a document

- **Primary actor:** Member. **Goal:** remove a document and what was derived from it.
- **Preconditions:** the document is not being indexed.
- **Main flow:**
  1. The member deletes the file in the Library.
  2. The service removes the document and its chunks, the query diagnostics that cite it and the workspace's cached
     answers, and deletes the stored object after the transaction commits.
  3. The deletion is recorded in the audit trail, without content.
- **Extensions:**
  - 1a. The file is being indexed: deletion is refused until the job ends.
  - 2a. Object storage fails: the object stays queued for deletion and is retried.
- **Postconditions:** see [erasure and audit trail](erasure-and-audit.md) for what remains (audit records, caches in
  other instances until their TTL).
- **Covered by:** `StorageQuotaServiceIT`, `RagQueryCacheTest`, `AuditTrailIT`.

## UC-7 Pause the service

- **Primary actor:** Administrator. **Goal:** limit what the service does during an incident.
- **Main flow:**
  1. The administrator sets the operating mode on the Admin page, with a reason: warn, read-only or suspended.
  2. Every page shows the mode and the reason. Warn changes nothing else. Read-only refuses uploads, imports, catalog
     searches, document changes and indexing, while reading and asking go on. Suspended refuses everything except
     reading, administration and feedback, so nothing is sent to the AI models or outside services.
  3. A refused request gets HTTP 503 with the reason; the administrator returns the service to normal.
- **Covered by:** `OperatingModeFilterTest`, `OperatingModeStoreIT`, `FrontendOperatingModeTest`.

## UC-8 Evaluate the pipeline

- **Primary actor:** Operator. **Goal:** measure answer quality, fairness or what a pipeline stage adds, at a known
  cost.
- **Preconditions:** an evaluation deployment (`dev_test_2`) and explicit approval of the provider cost.
- **Main flow:**
  1. The operator deploys the stack, for an ablation with one arm selected.
  2. The operator runs the chosen suites with `RAG_CONFIRM_PAID_EVALUATION=YES` through `live-gate.sh`.
  3. Each suite indexes its fixtures in a temporary workspace, asks its questions and writes a report and a usage
     report (calls, tokens, known cost).
  4. For an ablation, the operator repeats arms and runs `ablation-compare.sh` for the paired comparison.
  5. The operator records the results with their conditions and redeploys the normal configuration.
- **Extensions:**
  - 2a. Paid consent is missing: the gate refuses to start.
  - 3a. The provider is busy or down: the runner waits and retries; a suite that still fails keeps its logs.
- **Covered by:** `AblationEvaluationTest`, `AblationComparisonTest`; see [evaluation ablation](evaluation-ablation.md).
