# Catalog Search Implementation Plan

**Goal:** federated search over 18 public catalogs from the Library, with import through the existing paper import.

**Spec:** `docs/superpowers/specs/2026-12-19-catalog-search-design.md`

### Task 1: Search core
`catalog/` package: `CatalogSource`, `CatalogQuery`, `CatalogEntry`, `CatalogConnector`, `CatalogHttp` (JSON/XML/HTML
over `SafeHttpFetcher`, gzip-aware), `CatalogRanker` (merge and RRF), `CatalogSearchService` (parallel, per-source
budget, batch and failure callbacks). Tests: ranking, merging, budget, failure isolation, year filter.

### Task 2: Connectors
One connector per source with fixture tests of real response shapes (fields, ids, import action, https links only,
year filter, paging).

### Task 3: API
`POST /api/catalog/search/stream` (events `batch`, `failed`, `done`), `/api/limits` `catalogSearch`, rate limit,
configuration and Compose flag. Tests: controller, security (full access only), limits.

### Task 4: Library panel
`files-catalog.js` and markup in `files.html`: form, streaming, chips, sort, full-text filter, import and open
actions, load more. Browser tests including a non-full-access account and markup-as-text.

### Task 5: Verification
Mutation checks, full verify, frontend and load lanes, docs, merge, push, CI.
