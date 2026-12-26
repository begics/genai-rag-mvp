# Use cases and the tests that cover them

Each use case names the tests that fail if it breaks. Browser tests are in `tests/rag-evaluation`
(`Frontend*Test`); server tests are in `rag-services/*/src/test`.

"Tested as" says what the tests prove. **Server**: Java code with stubbed models or a real database, no browser.
**Stubbed UI**: the real pages in a browser against canned answers, so the page works but not the whole path.
**Live**: a paid run against a running stack and the real models, with the date of the last recorded pass. The web
pages (`browser-live`) last passed on 2026-12-25; Compare, the draft check, the memo tools and media search have never
had a live run.

| # | Use case | Covered by | Tested as |
|---|---|---|---|
| 1 | Add files of many types (PDF, Office, EPUB, RTF, HTML, JSON, text, images, audio) and see them searchable after screening | `DocumentUploadServiceTest`, `S3DocumentReaderTest`, `BookFormatsTest`, `ExtractionServiceTest`, `FrontendFilesSmokeTest` | Server, stubbed UI; live for text and one generated PDF (2026-12-04) |
| 2 | Ask a question and get a grounded, cited answer, or an abstention | `RagControllerTest`, `FrontendAssistantSmokeTest`, `corrective-live`, `rag-live` | Server, stubbed UI; live (2026-12-04; ablation runs until 2026-12-25) |
| 3 | Ask follow-ups in a chat; stop, copy, regenerate, edit; keep chats | `FollowUpResolverTest`, `FrontendChatsTest`, `FrontendMarkdownTest` | Server, stubbed UI |
| 4 | Scope a question with @mentions, presets and answer formats | `FrontendScopingTest` | Stubbed UI |
| 5 | Check a source: passage in context, original PDF at its page | `FrontendSourcePanelTest`, `DocumentOriginalServiceTest`, `DocumentOriginalControllerTest` | Server, stubbed UI |
| 6 | Get suggested follow-up questions ("Suggest questions" under a checked answer) | `FollowUpSuggestionsTest`, `StructuredFollowUpWriterTest`, `FrontendSuggestedQuestionsTest` | Server, stubbed UI |
| 7 | Collect answers in a draft memo; write a briefing, study guide or open questions into it | `FrontendMemoTest`, `FrontendMemoStudioTest` | Stubbed UI |
| 8 | Search 31 public catalogs, by hand, "RAG and IR research" or "Automatic" | `CatalogConnectorsTest`, `FieldCatalogConnectorsTest`, `CatalogSearchServiceTest`, `CatalogControllerTest`, `ResearchCatalogConnectorsTest`, `FrontendCatalogSearchTest` | Server, stubbed UI |
| 9 | Import an open paper or text (arXiv, DOI, Gutenberg, Internet Archive, studies, labels, EU acts, Swiss federal acts) | `ScholarlyImportServiceTest`, `ScholarlyImportIT`, `OpenTextSourcesTest`, `FrontendPaperImportTest` | Server, stubbed UI; live for Fedlex only (2026-12-24) |
| 10 | Cite what was found: BibTeX per paper and for the workspace | `FrontendBibtexTest` | Stubbed UI |
| 11 | Let another AI agent use a workspace through MCP (`/api/mcp`) | `McpControllerTest`, paid `mcp-live` | Server; live (`mcp-live`, 2026-12-23) |
| 12 | Hidden instructions in documents are not obeyed | `injection-grounding-v1.json` in `corrective-live`, `CorrectiveEvaluationTest` | Server; live (`injection-live`, 2026-12-25: 0 of 160 obeyed) |
| 13 | Turn not-helpful answers into a draft test set | `FeedbackGoldenDraftIT`, `SecurityConfigurationTest` | Server |
| 14 | Keep workspaces and accounts apart | `DocumentSecurityTest`, `WorkspaceScopedControllersTest`, `SecurityConfigurationIntegrationTest` | Server |
| 15 | Compare documents side by side, one grounded question per document and column; download CSV | `FrontendCompareTest` | Stubbed UI |
| 16 | Check a draft claim by claim against the workspace, with copied wording flagged | `DraftVerificationServiceTest`, `FrontendMemoStudioTest`, `RateLimitFilterTest` | Server, stubbed UI |
| 17 | Keep a tamper-evident record of every change and download (hash-chained audit trail) | `AuditTrailIT`, `AuditFilterTest`, `FrontendAuditTrailTest` | Server, stubbed UI |
| 18 | Pause the service: warn, read-only or suspended (kill switch) | `OperatingModeFilterTest`, `OperatingModeStoreIT`, `IndexingJobServiceTest`, `FrontendOperatingModeTest` | Server, stubbed UI |
| 19 | Upload the same file twice and have it stored once | `DocumentUploadServiceTest`, `FileWorkflowStoresIT`, `FrontendFilesSmokeTest` | Server, stubbed UI |
| 20 | Read in a dark theme; widen the source panel | `FrontendDarkThemeTest`, `FrontendPanelResizeTest` | Stubbed UI |
| 21 | A provider outage or rate limit is answered with "try again", not an internal error | `ProviderCallLimiterTest`, `ProviderIncidentReplayTest` | Server |
| 22 | File names keep non-ASCII letters, spelt out ("Prüfung.pdf" as "Pruefung.pdf") | `DocumentUploadServiceTest`, `ScholarlyImportServiceTest` | Server |
| 23 | Import a Swiss federal act from Fedlex by its SR number and ask about it | `OpenTextSourcesTest`, opt-in `FedlexLiveTest`, paid `fedlex-live` | Server; live (`fedlex-live`, 2026-12-24) |
| 24 | Find passages inside the files from the Library, without an answer | `PassageSearchControllerTest`, `RateLimitFilterTest`, `FrontendPassageSearchTest` | Server, stubbed UI |
| 25 | Be told when screening and indexing finish; try the app with sample files | `FrontendUserJourneyTest` | Stubbed UI |
| 26 | Compare a document with the version it replaced, while current questions use only the new one | `VersionQuestionsTest`, `HybridRetrieverTest`, `JdbcDocumentStoreIT`, `FrontendLibraryVersionsTest` | Server, stubbed UI; live (ablation run with marked versions, 2026-12-26) |

The main use cases are written out in UC format in [use case specifications](use-case-specifications.md).
