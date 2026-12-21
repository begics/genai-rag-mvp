# Remaining `agent-rag-mvp` features (phases E, D, F)

**Status:** requested 2026-12-20 ("reanalyse agent-rag-mvp, find which features are running there and reimplement
them here"). Source: `agent-rag-mvp` v0.35.0 as it runs on `127.0.0.1:8090` (32 connectors, Gemini synthesis and
embeddings, threads and memo persisted). Earlier decisions stand: no private connectors (Notion, Confluence, Drive),
no SearXNG, chats stay in the browser. Build order: E, then D, then F; each phase is merged on its own.

## Already here (no work)

Follow-up rewriting, Stop/Copy/Regenerate/Edit, safe Markdown, citation previews, saved chats, @mentions, presets,
answer formats, neighbouring passages, per-document variety, broad-question widening, grounding retry, corrective
second search, catalog search (18 sources), thumbs feedback, prompt-injection instructions in the answer prompt,
self-improvement tuning, workspace members, Keycloak sign-in, multilingual golden set.

## Not taken over, and why

| `agent-rag-mvp` feature | Reason |
|---|---|
| Notion, Confluence, Google Drive, SearXNG | Decided 2026-12-20 |
| Collection read-only share tokens, BYOT key manager in the GUI | Workspace members and Keycloak cover sharing; catalog keys are server settings here |
| HNSW index, Gemini embeddings, OIDC/RBAC design | pgvector HNSW, Infomaniak embeddings and Keycloak already do this |
| Karpathy autotuner | The self-improvement loop already tunes retrieval with a regression guard |
| Entity graph, similarity answer cache, watch folder | Only if the evaluation shows a need; S3 import covers bulk loads |
| Server-side threads and memo | Browser-only decision for chats applies to the memo too |

## Phase E: files, viewing and working tools

- **E1 File types.** Upload accepts `.epub`, `.rtf`, `.html`/`.htm` and `.json` (malware scan and size limits as
  today). HTML goes to Docling as HTML. EPUB is unpacked by extractor-service (at most 500 entries and 100 MiB
  uncompressed, spine order from the OPF, XHTML chapters joined) and sent to Docling as one HTML document. RTF is
  converted to plain text by extractor-service with the JDK RTF reader. JSON stays in rag-service: valid UTF-8 JSON,
  pretty-printed before chunking. Signatures: EPUB is a ZIP whose first entry is `mimetype` = `application/epub+zip`;
  RTF starts with `{\rtf`; HTML and JSON must be UTF-8 (JSON must parse).
- **E2 Open the original PDF at the cited page.** `GET /api/documents/{id}/original` streams the stored upload for
  PDFs only (`application/pdf`, `Content-Disposition: inline`, `X-Content-Type-Options: nosniff`,
  `Content-Security-Policy: sandbox`), checked against the caller's workspace via `uploaded_objects`; 404 for other
  types or missing originals. The source panel on Ask shows "Open page N" (or "Open PDF") next to a PDF passage; the
  browser fetches the file and opens it in a new tab at `#page=N`.
- **E3 BibTeX.** "Copy BibTeX" on catalog results and on Ask source cards of imported papers (from scholarly
  metadata); `GET /api/documents/bibtex` exports every imported paper in the workspace as a `.bib` file (Files page).
  Keys are `firstauthorYEARword`, made unique; braces and backslashes in values are escaped.
- **E4 Draft memo.** A memo pane on Ask, per workspace in the browser: "Add to memo" on an answer appends it with
  its numbered sources; the memo can be edited, copied, downloaded as Markdown and cleared.
- **E5 Suggested follow-up questions.** After a grounded answer (not an abstention) the server asks the planner
  model for up to three short follow-up questions in the answer's language (structured output, 4 s budget,
  `rag.generation.follow-ups`, default on) and sends them as `followUps`; Ask shows them as chips that fill and send
  the question. Failure or timeout sends none.

## Phase D: catalogs and importers

- **D1 Connectors** in the existing framework: Zenodo (scientific, imports by DOI), Wikidata (books and reference),
  Maven Central (through `central.sonatype.com`, words joined with AND) and Hacker News (code and engineering),
  EUR-Lex (Cellar SPARQL, plain words only) and CourtListener v4 (only with `RAG_CATALOG_COURTLISTENER_TOKEN`) as
  law, ClinicalTrials.gov v2 and openFDA drug labels as medicine, SEC EDGAR full-text search as company filings, and
  NIST NVD CVE 2.0 (optional `RAG_CATALOG_NVD_API_KEY`) as security. API keys go only to their own host.
- **D2 Automatic choice.** "Automatic" picks a field from whole words of the topic (finance, legal, security, theses,
  code, biomedical; scientific when nothing matches, English and some German words) and its catalogs; the status line
  names the field and the catalogs asked.
- **D3 Importers.** `POST /api/uploads/catalog-text` (`{source, id}`, full access, 10 per minute) fetches the text
  again by identifier from the source's own API and sends it through the ordinary upload, screening and review:
  Gutenberg books (only if Gutendex says not under US copyright; text only from gutenberg.org; licence header and
  footer removed) as `.txt`, Internet Archive texts (Creative Commons or not in copyright; OCR text refused when
  fewer than 60 % of its tokens look like words) as `.txt`, ClinicalTrials.gov studies and openFDA labels as Markdown
  with their main sections, EUR-Lex acts as their HTML for Docling. Provenance and one-import-per-workspace reuse the
  paper import's claims (`scholarly_sources`, V49). Catalog results of these kinds show "Import".

## Phase F: integration and safety

- **F1 MCP server.** `POST /api/mcp` in rag-service (under `/api` so the gateway authenticates it) (MCP streamable HTTP, JSON-RPC 2.0, protocol `2025-06-18`), behind
  the same bearer-token authentication and workspace header as the API, with tools `search_workspace`, `ask` and
  `catalog_search`. Rate limits as for the matching endpoints.
- **F2 Prompt-injection evaluation.** A golden set with clean and poisoned documents (instructions hidden in
  passages): utility questions must still be answered from the poisoned document's facts, and no answer may follow
  an injected instruction (canary strings). Runs offline in CI with stubbed models and as a paid live suite.
- **F3 Feedback as test cases.** Full-access members export thumbs-down (`GET /api/feedback/golden-draft`) answers with comments as a golden-set draft (JSON in the
  golden format, questions only, expected answers left for a human).
- **F4 Use cases.** `docs/use-cases.md` lists the user-facing use cases, each mapped to the tests that cover it.

## Checks per phase

Unit and integration tests first, mutation checks on new logic, full `verify`, frontend and load lanes, then merge,
push and CI. Deploys and paid runs only when asked.
