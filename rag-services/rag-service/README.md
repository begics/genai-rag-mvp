# RAG Service

The private RAG backend. It owns data preparation (uploads, screening, review,
heading-aware chunking, optional two-/three-pass Q/A enrichment, embedding,
indexing), retrieval, answer generation, agent planning,
self-improvement, workspace authorization, and the document/chunk store. It is
an OAuth resource server behind `security-service`; it independently validates
issuer, signature, expiry and `rag-api` audience, then enforces roles and
workspace ownership against its data. It does not own OIDC login, browser
sessions, or browser CSRF. It owns the PostgreSQL/pgvector schema through
Flyway migrations.

## Layout

- `src/main/java` — APIs, RAG workflow, models, stores, and database migrations
- `src/test/java` — unit, MVC/security, and PostgreSQL integration tests
- `docker/Dockerfile` — image definition; build context is the repository root
- `scripts/` — module-specific test helpers

## Importing open-access papers

`POST /api/uploads/arxiv` with `{"arxivId": "2401.01234"}` and `POST /api/uploads/doi` with
`{"doi": "10.1038/nature12373"}` download a paper's PDF and store it as an ordinary upload in the caller's workspace
(`X-Workspace-ID`), so it is screened and reviewed like any other file. Both need the full-access role and share
the upload rate limit (10 per minute). The answer is the usual upload response: `201` when the paper was imported
now, `200` when it was already in the workspace.

- **On in the compose stacks, off in the service itself.** `compose.yaml` sets `RAG_SCHOLARLY_IMPORT_ENABLED=true`
  unless the environment file says `false`; the service on its own defaults to off. When off, the routes answer
  `503` and nothing is sent to arXiv or Unpaywall. Unit and integration tests use local stub servers only.
- **Discoverable.** `GET /api/limits` reports `paperImport: {"arxiv": …, "doi": …}`; `doi` is true only when the
  Unpaywall contact email is set. The Files page of both clients shows an import field only when `arxiv` is true,
  and mentions DOIs only when `doi` is true (arXiv DOIs are accepted either way).
- **Identifiers.** arXiv accepts `2401.01234`, `arXiv:2401.01234v2`, `hep-th/9901001` and abs/pdf links; the
  version is dropped and the latest version is imported. DOIs may carry `doi:` or a `doi.org` link. An arXiv DOI
  (`10.48550/arXiv.…`) is imported from arXiv, so the same paper is not stored twice.
- **Once per workspace.** Provenance is kept in `scholarly_sources` (title, authors, year, licence, canonical URL),
  keyed by workspace, source and identifier. A repeat returns the first import without contacting the source; a
  request that arrives while the same paper is downloading gets `409`. Deleting the file deletes its provenance, so
  the paper can be imported again.
- **Shown in the file details.** `GET /api/storage` adds `paperSources`: one entry per file that is still in the
  workspace and was imported (`key`, `type`, `externalId`, `title`, `authors`, `publishedYear`, `license` as a short code
  such as `cc-by`, `url`). Ordinary files add nothing, and older clients ignore the field. Both clients show it as a
  "Source" section in the details panel, as plain text, with a link only for an `http` or `https` URL.
- **Licence.** A paper is imported only if its source reports a licence on the allowed list; a missing or other
  licence is refused with `422` before anything is downloaded. arXiv's licence comes from its OAI-PMH record (the
  Atom API has none); Unpaywall's from the open-access location, and the first location with a PDF and an allowed
  licence is used.
- **Download safety.** Every request goes over HTTPS on port 443 to a host whose addresses are all public (no
  loopback, private, link-local, shared or reserved ranges, including IPv4 inside IPv6); the connection uses exactly
  the checked addresses. Redirects are followed by hand, at most three, each checked again. The body must start
  with `%PDF-`, may not exceed the upload limit (`RAG_LIMITS_FILE_BYTES`), and must arrive within the download
  timeout. The XML parser refuses DOCTYPEs.

| Property (environment variable) | Default | Meaning |
| --- | --- | --- |
| `rag.scholarly-import.enabled` (`RAG_SCHOLARLY_IMPORT_ENABLED`) | `false` | Turns the import on |
| `rag.scholarly-import.unpaywall-email` (`RAG_SCHOLARLY_IMPORT_UNPAYWALL_EMAIL`) | empty | Contact email Unpaywall requires; DOI import answers `503` without it. Also sent in the User-Agent |
| `rag.scholarly-import.allowed-licenses` | CC licences, `cc0`, `public-domain`, `arxiv-nonexclusive-distrib` | Comma-separated licence codes that may be imported (`implied-oa` and publisher-specific licences are not on it) |
| `rag.scholarly-import.connect-timeout` | `5s` | Connect timeout per request |
| `rag.scholarly-import.read-timeout` | `20s` | Longest wait for data on an open connection |
| `rag.scholarly-import.download-timeout` | `60s` | Longest time for one metadata request or PDF download, redirects included |
| `rag.scholarly-import.arxiv-request-interval` | `3s` | Spacing between arXiv metadata requests, as arXiv asks; a request that would wait more than 15 s gets `503` |
| `rag.scholarly-import.arxiv-oai-url`, `arxiv-pdf-url`, `unpaywall-url` | public endpoints | Source addresses; they pass the same download checks |

## Answer context and retry

After reranking, the passages for an answer are chosen with three settings: at most `rag.retrieval.max-per-document`
(3) passages from one document unless fewer documents exist; twice the workspace's passage limit (bounded by 20) for
summary and comparison questions in English, German or French (`rag.retrieval.broad-questions`); and each hit's
neighbouring passages of the same document (`rag.retrieval.neighbours`, 1, at most 1,500 characters a side) added to
the context the answer model reads. Citations, source cards and excerpts still show the hit itself. When the grounding
check rejects an answer, one more answer is written with a stricter instruction and checked again
(`rag.generation.grounding-retry`); only an accepted answer is cached. Metric: `rag.grounding.retries{outcome}`. The
paid `corrective-live` suite now also asks the German and French set (`multilingual-grounding-v1.json`); keep each
setting on only if it does not make the results worse.

## Conversation and scoping on Ask

A question can carry up to three earlier turns of its chat (`history`); the planner model then rewrites a follow-up
into a standalone question that is searched, answered and checked (`executionMetadata.standaloneQuestion`); a failed
rewrite uses the question as asked. `noCache` (Regenerate) skips the answer cache. `sources` (up to ten document keys
or filenames, from `@mentions`) limits the search to those documents. `preset` sets the effort per question:
`fast` (3 passages, no neighbours, no corrective second search), `balanced` (the workspace's settings) or `deep`
(8 passages, two neighbours; the browser also uses Agent mode). Answer formats `memo`, `bullets` and `table` join
`support`, `procedure` and `summary`. Chats themselves are kept in the browser only.

## Catalog search

Full-access accounts can search 31 public catalogs, and the https links on one page the user names, from the
Library's "Add documents" area (`POST /api/catalog/search/stream`, off unless `rag.catalog.enabled`; Compose turns it
on). Scientific papers and data: arXiv, OpenAlex (open access), Crossref, DOAJ, Europe PMC, Semantic Scholar, Hugging
Face Papers, Zenodo, OpenReview, Hugging Face datasets; theses: OpenAlex dissertations, HAL; books and reference:
Project Gutenberg, Internet Archive, Open Library, LibriVox, Wikipedia, Wikisource, Wikidata, swisscovery (Swiss
academic libraries, newest first); code: GitHub, Stack Overflow, Maven Central, Hacker News; law: EUR-Lex, Fedlex,
CourtListener (with a server token); medicine: ClinicalTrials.gov, openFDA; company filings: SEC EDGAR; security: NIST
NVD. Besides these groups, `rag_ir` asks the sources for retrieval and RAG research (arXiv, OpenReview, Semantic
Scholar, Hugging Face Papers and datasets, GitHub), and `auto` picks a field from the topic's words. The catalogs are
asked at once through the hardened scholarly fetcher, each within `rag.catalog.budget` (12 s); every answer or failure
is sent as a server-sent event (`results`, `failed`), then `done` carries the list merged by DOI, arXiv id or title and
year and ordered by reciprocal rank fusion. Results with an arXiv id or a DOI import through the paper import, and open
texts (Project Gutenberg, Internet Archive, ClinicalTrials.gov, openFDA, EUR-Lex, Fedlex) through the open-text import
(licence check, screening, approval); all others link to their source. Each search sends the topic, author and years to
the chosen catalogs. Rate limit: 10 searches per minute. Semantic Scholar often refuses requests without an API key and
then shows as not answered. `RAG_FEDLEX_LIVE=1` and `RAG_CATALOG_LIVE=1` run opt-in tests against the real Fedlex,
OpenReview, Hugging Face and swisscovery (free, no keys).

## Answer evidence

The answer context numbers each retrieved passage (`[1]`, `[2]`, … in the order of the returned `sources`) and ends with a
rule asking the model to cite those numbers, so a client can link each marker to its source. Grounding still decides
whether an answer is shown. `executionMetadata.grounding` reports the verdict: `SUPPORTED` (checked now and accepted),
`NOT_SUPPORTED` (withheld; the fixed refusal text is returned) or `REUSED` (an earlier checked answer from the cache); it is
null from older servers. The Ask page renders this with `frontend-service/public/answer-evidence.js`: citation
links to visible source cards, one sentence about the check, follow-ups, visible feedback with a per-source "Wrong
source" report (sent as not-helpful feedback naming the source), and folded technical details. The effect of the
citation rule on real answers is unmeasured until a real-provider evaluation.

## Corrective retrieval

Before an answer is written, the retrieved passages are checked against the question
(`CorrectiveRetriever`, on by default with `rag.corrective.enabled`). Reranker relevance scores decide the clear cases
without a model call (`rag.corrective.score.upper` / `.lower`); in between, the answer model grades all passages in one
structured call. Irrelevant passages are dropped. When the evidence does not fit, the planner model rewrites the search
and the workspace is searched once more with twice the candidate pool (at most 100); evidence that still does not fit
ends as "no evidence" with a note of what was missing. Any failure of the check or the rewrite keeps the first result.
`executionMetadata.retrieval` reports `verdict`, `firstVerdict`, `searchedAgain`, `rewrittenQueries`, `missing`,
`topScore` and `suggestions`; Agent mode adds "Check evidence" and "Search again" steps. For full-access callers with
the paper import enabled (`rag.scholarly-import.enabled`, `rag.corrective.suggestions-enabled`), an uncovered question
gets up to five arXiv papers found with the rewritten keyword search (never the question itself, 5 s budget); nothing
is answered from them, and the Ask page offers "Import to Library". Metrics: `rag.crag.assessment{verdict}`,
`rag.crag.corrections`, `rag.crag.rescued`. Calibration and the paid `corrective-live` suite:
[`docs/corrective-rag-calibration.md`](../../docs/corrective-rag-calibration.md).

## Live processing progress

While a job is `PROCESSING`, `GET /api/indexing-jobs` (and the single-job read) returns three extra fields: `progressDone`
and `progressTotal` (counts for the running step, null when the step cannot measure itself) and `stageElapsedMillis`
(how long the step has run, by the database clock). Screening reports the 100,000-character windows already screened
(only when there is more than one) and embedding the chunks already embedded; reading, virus scan, transcription and
saving are single calls and report none. The fields are null for any job that is not `PROCESSING`, and they are stored
in `indexing_jobs` (`progress_done`, `progress_total`, `stage_started_at`, migration V47), written under the same lease
guard as the stage. Because the elapsed time changes on every read, the job list is answered with 200 rather than 304
while a job runs; an idle list still gets 304.

Both Files pages poll the list every second while a file is queued or processing and draw each file's steps, the active
step's name and a `<progress>` bar from these fields (`frontend-service/public/progress-model.js`, ).

## Verify

Run commands from the repository root:

```sh
./mvnw -pl rag-services/rag-service -am test
./mvnw -pl rag-services/rag-service -am verify -Pintegration
docker compose build rag-service
```
