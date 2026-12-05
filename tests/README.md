# Test assets and results

- `evaluation-documents/` contains documents and reference questions for
  evaluating RAG answers. `hslu/` is the multi-format course corpus;
  `rag-error-cases/` checks conflict handling, stale versions, missing facts,
  and OCR uncertainty.
- `upload-validation/invalid-files/` contains intentionally malformed files
  used to verify that upload validation rejects bad PDF, PNG, and JPEG inputs.
- `rag-evaluation/` contains JUnit 5 live RAG/agent evaluations and
  Playwright-based browser suites. The default Maven build excludes live
  evaluations; run them with `sh scripts/testing/test.sh eval <suite>`.
  The `Frontend*SmokeTest` classes in the same module need no running stack: they serve
  `frontend-service/public` with a stubbed backend; run them with
  `sh scripts/testing/test.sh frontend`.
- `evaluation-cases/` contains synthetic fixtures used by the JUnit agent
  evaluation.
- `load/k6/` contains k6 load-test scenarios grouped by test type. The
  `dev-test.js` and `preprod-test.js` names identify their target environments;
  pass `BASE_URL` to point each scenario at the intended deployment.
- Run them from the repository root with `k6 run tests/load/k6/dev-test.js`
  or `BASE_URL=https://your-preprod-host.example k6 run
  tests/load/k6/preprod-test.js`.
- `results/` is for generated screenshots, datasets, and evaluation output. It
  is ignored by Git and excluded from Docker build contexts.

Java unit and integration tests remain beside their owning service under
`rag-services/*/src/test/`; Maven reports and build output remain in each
module's ignored `target/` directory.
