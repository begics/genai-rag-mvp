# Use cases and the tests that cover them

Each use case names the tests that fail if it breaks. Browser tests are in `tests/rag-evaluation`
(`Frontend*Test`); server tests are in `rag-services/*/src/test`.

| # | Use case | Covered by |
|---|---|---|
| 1 | Add files of many types (PDF, Office, EPUB, RTF, HTML, JSON, text, images, audio) and see them searchable after screening | `DocumentUploadServiceTest`, `S3DocumentReaderTest`, `BookFormatsTest`, `ExtractionServiceTest`, `FrontendFilesSmokeTest` |
| 2 | Ask a question and get a grounded, cited answer, or an abstention | `RagControllerTest`, `FrontendAssistantSmokeTest`, `corrective-live`, `rag-live` |
| 3 | Ask follow-ups in a chat; stop, copy, regenerate, edit; keep chats | `FollowUpResolverTest`, `FrontendChatsTest`, `FrontendMarkdownTest` |
| 4 | Scope a question with @mentions, presets and answer formats | `FrontendScopingTest` |
| 5 | Check a source: passage in context, original PDF at its page | `FrontendSourcePanelTest`, `DocumentOriginalServiceTest`, `DocumentOriginalControllerTest` |
| 6 | Get suggested follow-up questions | `FollowUpSuggestionsTest`, `StructuredFollowUpWriterTest`, `FrontendSuggestedQuestionsTest` |
| 7 | Collect answers in a draft memo; write a briefing, study guide or open questions into it | `FrontendMemoTest`, `FrontendMemoStudioTest` |
| 8 | Search 31 public catalogs, by hand, "RAG and IR research" or "Automatic" | `CatalogConnectorsTest`, `FieldCatalogConnectorsTest`, `CatalogSearchServiceTest`, `CatalogControllerTest`, `ResearchCatalogConnectorsTest`, `FrontendCatalogSearchTest` |
| 9 | Import an open paper or text (arXiv, DOI, Gutenberg, Internet Archive, studies, labels, EU acts, Swiss federal acts) | `ScholarlyImportServiceTest`, `ScholarlyImportIT`, `OpenTextSourcesTest`, `FrontendPaperImportTest` |
| 10 | Cite what was found: BibTeX per paper and for the workspace | `FrontendBibtexTest` |
| 11 | Let another AI agent use a workspace through MCP (`/api/mcp`) | `McpControllerTest` |
| 12 | Hidden instructions in documents are not obeyed | `injection-grounding-v1.json` in `corrective-live`, `CorrectiveEvaluationTest` |
| 13 | Turn not-helpful answers into a draft test set | `FeedbackGoldenDraftIT`, `SecurityConfigurationTest` |
| 14 | Keep workspaces and accounts apart | `DocumentSecurityTest`, `WorkspaceScopedControllersTest`, `SecurityConfigurationIntegrationTest` |
| 15 | Compare documents side by side, one grounded question per document and column; download CSV | `FrontendCompareTest` |
| 16 | Check a draft claim by claim against the workspace, with copied wording flagged | `DraftVerificationServiceTest`, `FrontendMemoStudioTest`, `RateLimitFilterTest` |
| 17 | Keep a tamper-evident record of every change and download (hash-chained audit trail) | `AuditTrailIT`, `AuditFilterTest`, `FrontendAuditTrailTest` |
| 18 | Pause the service: warn, read-only or suspended (kill switch) | `OperatingModeFilterTest`, `OperatingModeStoreIT`, `IndexingJobServiceTest`, `FrontendOperatingModeTest` |
| 19 | Upload the same file twice and have it stored once | `DocumentUploadServiceTest`, `FileWorkflowStoresIT`, `FrontendFilesSmokeTest` |
| 20 | Read in a dark theme; widen the source panel | `FrontendDarkThemeTest`, `FrontendPanelResizeTest` |
| 21 | A provider outage or rate limit is answered with "try again", not an internal error | `ProviderCallLimiterTest`, `ProviderIncidentReplayTest` |
| 22 | File names keep non-ASCII letters, spelt out ("Prüfung.pdf" as "Pruefung.pdf") | `DocumentUploadServiceTest`, `ScholarlyImportServiceTest` |
| 23 | Import a Swiss federal act from Fedlex by its SR number and ask about it | `OpenTextSourcesTest`, opt-in `FedlexLiveTest`, paid `fedlex-live` |

The main use cases are written out in UC format in [use case specifications](use-case-specifications.md).
