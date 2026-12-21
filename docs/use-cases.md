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
| 7 | Collect answers in a draft memo | `FrontendMemoTest` |
| 8 | Search 28 public catalogs, by hand or "Automatic" | `CatalogConnectorsTest`, `FieldCatalogConnectorsTest`, `CatalogSearchServiceTest`, `CatalogControllerTest`, `FrontendCatalogSearchTest` |
| 9 | Import an open paper or text (arXiv, DOI, Gutenberg, Internet Archive, studies, labels, EU acts) | `ScholarlyImportServiceTest`, `ScholarlyImportIT`, `OpenTextSourcesTest`, `FrontendPaperImportTest` |
| 10 | Cite what was found: BibTeX per paper and for the workspace | `FrontendBibtexTest` |
| 11 | Let another AI agent use a workspace through MCP (`/api/mcp`) | `McpControllerTest` |
| 12 | Hidden instructions in documents are not obeyed | `injection-grounding-v1.json` in `corrective-live`, `CorrectiveEvaluationTest` |
| 13 | Turn not-helpful answers into a draft test set | `FeedbackGoldenDraftIT`, `SecurityConfigurationTest` |
| 14 | Keep workspaces and accounts apart | `DocumentSecurityTest`, `WorkspaceScopedControllersTest`, `SecurityConfigurationIntegrationTest` |
