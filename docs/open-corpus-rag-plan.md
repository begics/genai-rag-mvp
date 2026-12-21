# Plan: `genai-rag-mvp` Open-Corpus RAG Delivery (via `virtualTeam` ADR 0002)

- Date: 2026-12-18
- Engine ADR: `/Users/slabe/dev/github/virtualTeam/docs/adr/0002-cross-model-negotiated-cells.md`
- Engine Plan: `/Users/slabe/dev/github/virtualTeam/docs/plans/negotiated-cells-and-genai-rag-mvp-plan.md`
- Target Application: `/Users/slabe/dev/github/genai-rag-mvp`
- Model Constraint: **Anthropic Claude 5.x and Google Gemini 4 only** (no OpenAI/GPT or Fable models).

---

## 1. Cross-Family Model Assignment (Claude 5.x + Gemini 4, ~75–80% Savings)

Every cell pairs one **Anthropic Claude** model with one **Google Gemini** model: `claude-sonnet-5-5` ↔ `gemini-4-hydrogen` handle baseline runs with capped thinking budgets and `Verifier`-before-Falsifier gating, `claude-haiku-5-5` handles Docs and `ADOPTED`-only Turn 4 `RATIFY` confirmations, and flagship `claude-opus-5-5` + `gemini-4-carbon` auto-escalate strictly on deterministic security/contract risk triggers:

| Cell | Builder (Proposer) | Falsifier (Challenger) | Thinking Cap / Escalation |
|---|---|---|---|
| **Cell 1: Grounded Spec** | `claude-sonnet-5-5` | `gemini-4-hydrogen` | `1024` thinking tokens |
| **Cell 2: Architecture & Contract** | `gemini-4-hydrogen` | `claude-sonnet-5-5` *(`claude-opus-5-5` on risk triggers)* | `1536` (`4096` on risk trigger) |
| **Cell 3: Executable Spec Tests** | `gemini-4-hydrogen` | `claude-sonnet-5-5` | `1536` thinking tokens |
| **Cell 4a: Backend / Frontend Impl** | `claude-sonnet-5-5` | `gemini-4-hydrogen` *(after Java `Verifier` passes)* | `2048` thinking tokens |
| **Cell 4b: Documentation Impl** | `claude-haiku-5-5` | `gemini-4-hydrogen` | `512` thinking tokens |
| **Cell 5: Release & RAG Audit** | `gemini-4-hydrogen` *(`gemini-4-carbon` on risk triggers)* | `claude-sonnet-5-5` *(`claude-opus-5-5` on risk triggers / `redTeamEnabled`)* | `2048` (`4096` on risk trigger) |

---

## 2. Prerequisites (`virtualTeam` Track A)

Before executing Milestones B1–B4 on this repository, complete Phases A1–A4 in `/Users/slabe/dev/github/virtualTeam`:
1. **Phase A1:** Dual-family `ProviderFamily { ANTHROPIC_CLAUDE, GOOGLE_GEMINI, FAKE_OFFLINE }` (`DEVTEAM_CLAUDE_API_KEY`, `DEVTEAM_GEMINI_API_KEY`) and cross-family check.
2. **Phase A2:** Fixed-key `Handoffs` v2 (`List<Criterion>`, `List<CriterionImpact>`, `List<InboundEndpointNeed>`, `List<OutboundClientSpec>`, `List<Objection>`).
3. **Phase A3:** Bounded 4-turn `NegotiatedCell<T>` (`PROPOSE -> ENDORSE|CONTEST -> RECONCILE -> RATIFY|DEADLOCK`) and Java `ObjectionValidator`.
4. **Phase A4:** Deterministic Java `PhaseRules` routing (no LLM supervisors) and 5-cell graph wiring.

---

## 3. Open-Corpus RAG Milestones for `genai-rag-mvp`

### Source Strategy Summary
- **Full-Text RAG Ingestion (Legal OA / Public Domain):** **arXiv**, **Unpaywall** (OA-resolved PDFs), **Project Gutenberg**, and **Internet Archive** (curated public-domain collections with OCR quality filtering).
- **Live Metadata & Link Enrichment (No Full-Text Scraping):** **Open Library** (catalog & edition lookup), **LibriVox** (public-domain audiobook chapter links paired with Gutenberg texts).
- **External Handoff Only:** **Libby / OverDrive** and **Open Library lending-gated books** (DRM/account-bound; surface availability/handoff links only, never ingest).

### Milestone B1: Scholarly OA Ingestion (`arXiv` + `Unpaywall` Backend)
- **Issue file:** `/Users/slabe/dev/github/genai-rag-mvp/issue.md`
- **Target module:** `rag-services/rag-service`
- **Deliverables:**
  1. Flyway migration `V46__add_scholarly_source_metadata.sql` storing `source_type` (`ARXIV`, `UNPAYWALL_OA`, `GUTENBERG`, `INTERNET_ARCHIVE_PD`), `external_id`, `title`, `authors`, `published_year`, `license`, `canonical_url`, and unique `(workspace_id, source_type, external_id)`.
  2. `ArxivClient` and `UnpaywallClient` in `com.begics.rag.preparation` + `SafeExternalDocumentFetcher` enforcing `https://` only, DNS/IP SSRF blocking (loopback, RFC1918, link-local, cloud metadata IPs), max byte cap, timeout, and `%PDF-` / content-type verification.
  3. `UploadController` extensions (`POST /api/uploads/arxiv`, `POST /api/uploads/doi`) using `X-Workspace-ID` + `WorkspaceAccessService` + `DocumentUploadService` → existing Docling `extractor-service`, RustFS, and pgvector indexing.

### Milestone B2: Public-Domain Books & Audio Companion (`Project Gutenberg` + `Open Library` + `LibriVox`)
- **Target module:** `rag-services/rag-service`
- **Deliverables:**
  1. `GutenbergClient` in `com.begics.rag.preparation` importing verified public-domain UTF-8/EPUB texts via `POST /api/uploads/gutenberg` (stripping boilerplate headers/footers, preserving chapter boundaries and `PUBLIC_DOMAIN` license metadata).
  2. Read-only `CatalogDiscoveryService` + `DiscoveryController` (`GET /api/discovery/books`) querying **Open Library** metadata and enriching public-domain hits with matching **LibriVox** free audiobook links—while returning clean external borrow/handoff links (and explicit `ingestible=false`) for lending-gated works (Open Library CDL / Libby).

### Milestone B3: Curated `Internet Archive` Public-Domain Connector with OCR Quality Gate
- **Target module:** `rag-services/rag-service`
- **Deliverables:**
  1. `InternetArchiveClient` restricted to items with explicit public-domain / open Creative Commons license metadata.
  2. Deterministic `OcrQualityGate` in `com.begics.rag.preparation` scoring alphabetic token ratio / dictionary sanity on `_djvu.txt` or OCR'd PDF pages before pgvector chunking—rejecting or flagging garbled scans so noisy OCR does not poison retrieval embeddings.

### Milestone B4: `frontend-next-service` Provenance UI & `ragas-service` Quality Gate
- **Target modules:** `frontend-next-service/public`, `tests/rag-evaluation`, `rag-services/ragas-service`
- **Deliverables:**
  1. Accessible **"Import Open Source (arXiv / DOI / Gutenberg / Archive)"** panel in `frontend-next-service` (`role=log` / `aria-live`, keyboard navigation, 375px mobile layout) + clickable license/citation badges and LibriVox audio links in chat answers.
  2. Curated offline/staging benchmark in `ragas-service` verifying citation faithfulness, context precision, and strict abstention when an OA paper or book is unavailable.

---

## 4. Execution Commands (Run from Project)

```bash
# 1. Verify local offline unit tests in genai-rag-mvp
RAG_PROVIDER=offline ./mvnw -B -pl rag-services/rag-service -am test

# 2. Run a milestone via virtualTeam (reads .env from /Users/slabe/dev/github/virtualTeam)
(cd /Users/slabe/dev/github/virtualTeam && \
  java -jar target/virtual-team-exec.jar run \
    --repo /Users/slabe/dev/github/genai-rag-mvp \
    --issue-file /Users/slabe/dev/github/genai-rag-mvp/issue.md \
    --spend-warning USD:0.75 \
    --hosted-consent)

# 3. Approve design gate and run delivery + verification
(cd /Users/slabe/dev/github/virtualTeam && \
  java -jar target/virtual-team-exec.jar approve-design \
    --repo /Users/slabe/dev/github/genai-rag-mvp \
    --run <run-id> \
    --hosted-consent)
```

---

## 5. Cost Estimates & ~75–80% Savings Rules

1. **Per-Turn Thinking Caps:** `512–1024` tokens (Spec, Docs, `RATIFY`), `1536–2048` (routine Code/Tests), `4096` (security/contract escalations only).
2. **Verifier-Before-Falsifier:** Java runs `./mvnw test` (`Verifier`) *before* Turn 2 Falsifier in Cell 4 so broken builds consume zero Falsifier tokens.
3. **Risk-Triggered Flagship Escalation:** `claude-opus-5-5` and `gemini-4-carbon` activate automatically when a diff touches `SecurityConfiguration`, `HttpClient`, `db/migration/*.sql`, XML/process boundaries, exceeds `250` lines, or raises a `SECURITY`/`CONTRACT` dispute (e.g., Milestone B1 SSRF & Flyway `V46`).
4. **Signature Skeletons + Prefix Prompt Caching:** Strips method bodies from read-only reference files and caches static system/repo/diff prefixes across Turns 1→3 and 2→4.
5. **Haiku 5.5 Turn 4 Fast-Confirm:** Uses `claude-haiku-5-5` (`< \$0.001`/call) to confirm `ADOPTED` fixes on Turn 4, escalating to Sonnet/Opus only when `REFUTED` is claimed.

| Configuration | Standard Clean Run | Contested / Security-Escalated Run | Milestones B1–B4 Total (~5–7 runs) |
|---|---|---|---|
| **All-Flagship Baseline** | ~\$0.83 USD | ~\$1.66 USD | ~\$5.00 – \$12.00 USD |
| **Tiered Only (~50% Savings)** | ~\$0.53 USD | ~\$0.96 USD | ~\$2.75 – \$6.50 USD |
| **Full 5-Lever Optimization (~75–80% Savings)** | **~\$0.19 – \$0.24 USD** | **~\$0.36 – \$0.48 USD** | **~\$1.15 – \$2.50 USD** |
