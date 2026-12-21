# Complete arXiv and Unpaywall Open-Access Ingestion

## Goal
Complete or extend the existing scholarly import flow in `rag-service` to import legal, open-access scholarly papers from arXiv and Unpaywall-resolved DOIs into the authenticated user's workspace. First inspect `ScholarlyImportController`, `ScholarlyImportService`, the source clients/store, and their tests; implement only requirements that are not already satisfied. Keep imports on the existing document-upload and extraction pipeline.

## Requirements
1. **Database schema compatibility**
   - V46 (`V46__add_scholarly_source_metadata.sql`) already creates `scholarly_sources`, including the requested provenance fields and per-workspace uniqueness on `(workspace_id, source_type, external_id)`. Reuse this schema; do not edit or recreate V46.
   - If an unmet requirement genuinely needs a schema change, add a forward-only migration using the next unused version (currently V51, after verifying the migration directory at implementation time). Keep the change additive and compatible with databases that have already applied V46.

2. **Outbound source clients (not backend API endpoints)**
   - Audit the existing `ArxivClient`, `UnpaywallClient`, and safe-fetch implementation in `com.begics.rag.preparation.scholarly`; extend them only for unmet requirements. Use Java `HttpClient` / Spring `RestClient` for outbound fetches only (do not treat external public URLs as backend API contracts).
   - Follow `controller -> service -> store/provider` boundaries (`ArchitectureTest` compliant), constructor injection, and explicit input validation.
   - `ArxivClient`: fetch Atom XML metadata and PDF link by arXiv ID, with configurable base URL and timeout.
   - `UnpaywallClient`: resolve a DOI to its OA PDF URL (configured via operator email property/env; fail clearly if unconfigured or if no OA PDF is available).
   - **SSRF & download guards:** Before downloading any resolved PDF URL, enforce `https://` only, reject loopback/private/link-local IP addresses, enforce max download size and timeout, and verify PDF content (`application/pdf` or `%PDF-` header).
   - Preserve `RAG_PROVIDER=offline` mode: no live network calls during unit tests.

3. **Existing upload/import flow**
   - Keep the existing `ScholarlyImportController` endpoints under `/api/uploads` (`POST /arxiv` and `POST /doi`) and their workspace resolution, authentication, and `ApiModels.UploadResponse` behavior. Do not add duplicate routes to `UploadController`.
   - Hand off fetched PDF bytes through `ScholarlyImportService` to `DocumentUploadService` / the existing extraction pipeline, and persist provenance through the existing scholarly source store.

4. **Tests & Documentation**
   - Audit existing JUnit 5 + AssertJ + Mockito / local HTTP stub tests for arXiv parsing, Unpaywall OA vs. closed-access handling, SSRF rejection (loopback/private/http URLs), and idempotent duplicate handling; add only missing regression coverage.
   - Audit `rag-services/rag-service/README.md` and document only configuration properties that are not already described (e.g., Unpaywall contact email, timeouts, max PDF size).
