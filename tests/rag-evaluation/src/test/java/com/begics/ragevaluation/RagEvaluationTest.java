package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.time.Duration;
import java.time.Instant;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.FilePayload;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("external-evaluation")
class RagEvaluationTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String OBSERVATORY_SOURCE = "rag-eval-observatory.txt";
  private static final String CALIBRATION_SOURCE = "rag-eval-calibration.txt";
  private static final String OPERATIONS_SOURCE = "rag-eval-operations.txt";
  private static final Set<String> SUITES = Set.of(
      "rag", "rag-local", "rag-live", "agent", "agent-local", "agent-live",
      "hslu", "hslu-local", "hslu-live", "ragas", "ragas-local", "preprod-smoke", "preprod-models",
      "preprod-model-comparison", "preprod-abstention", "preprod-pdf-abstention", "preprod-hslu-cas",
      "preprod-hslu-live-smoke", "preprod-reviewed-sources", "preprod-p99", "preprod-prompt-comparison",
      "local-model-browser", "ollama-context", "extraction-local", "extraction-live", "browser-live",
      "test-users", "github-login");

  @Test
  void runsConfiguredEvaluationAgainstAuthenticatedApplication() throws Exception {
    String suite = System.getProperty("rag.evaluation.suite",
        System.getenv().getOrDefault("RAG_EVAL_SUITE", "")).trim();
    assertFalse(suite.isBlank(),
        "Set -Drag.evaluation.suite to rag-local, rag-live, agent-local, agent-live, hslu-local, "
            + "hslu-live, ragas-local, preprod-smoke, local-model-browser, ollama-context, "
            + "extraction-local, extraction-live, browser-live, test-users, or github-login.");
    assertTrue(SUITES.contains(suite), "Unsupported evaluation suite: " + suite);
    if (Set.of("preprod-abstention", "preprod-pdf-abstention", "preprod-hslu-cas", "preprod-prompt-comparison",
        "preprod-hslu-live-smoke", "preprod-reviewed-sources").contains(suite)) {
      AbstentionEvaluation.goldenBudget(System.getenv());
    }
    if ("preprod-hslu-live-smoke".equals(suite)) {
      assertEquals("preprod_test", System.getenv("RAG_EVAL_TARGET"),
          "Live HSLU smoke requires explicit preprod_test target before authentication.");
    }
    P99Evaluation.Config p99 = "preprod-p99".equals(suite) ? P99Evaluation.config(System.getenv()) : null;
    var pdfCorpus = "preprod-pdf-abstention".equals(suite)
        ? DojPdfGoldenCorpus.corpus(DojPdfGoldenCorpus.load()) : null;
    var hsluCorpus = "preprod-hslu-cas".equals(suite)
        ? HsluCasGoldenCorpus.corpus(HsluCasGoldenCorpus.load()) : null;
    var liveSmokeCorpus = "preprod-hslu-live-smoke".equals(suite)
        ? HsluCasGoldenCorpus.liveSmokeCorpus(HsluCasGoldenCorpus.load()) : null;
    var reviewedCorpus = "preprod-reviewed-sources".equals(suite)
        ? ReviewedSourceCorpus.load(System.getenv("RAG_REVIEWED_GOLDEN_FILE")) : null;
    try (RagEvaluationSession session = RagEvaluationSession.open()) {
      JsonNode pipeline = session.pipeline();
      assertProvider(suite, pipeline);
      if ("ollama-context".equals(suite)) {
        runOllamaContextBrowserEvaluation(session, pipeline);
        return;
      }
      if ("local-model-browser".equals(suite)) {
        assertEquals("Local Apple MLX Whisper", pipeline.path("transcriptionService").asText(),
            "The browser workflow requires local MLX Whisper routing.");
        runBrowserEvaluation(session);
        return;
      }
      if ("browser-live".equals(suite)) {
        runBrowserEvaluation(session);
        return;
      }
      if ("test-users".equals(suite)) {
        runTestUsersEvaluation(session);
        return;
      }
      if ("github-login".equals(suite)) {
        runGithubLoginEvaluation(session);
        return;
      }
      String workspace = session.createWorkspace("JUnit evaluation " + UUID.randomUUID());
      switch (suite) {
        case "rag", "rag-local", "rag-live" -> runRagEvaluation(session);
        case "agent", "agent-local", "agent-live" -> runAgentEvaluation(session);
        case "extraction-local", "extraction-live" -> runExtractionEvaluation(session);
        case "hslu", "hslu-local", "hslu-live" -> runHsluEvaluation(session, false);
        case "ragas", "ragas-local" -> runHsluEvaluation(session, true);
        case "preprod-smoke" -> runPreproductionSmoke(session, pipeline);
        case "preprod-models" -> runPreproductionModelSelection(session);
        case "preprod-model-comparison" -> new ModelComparisonEvaluation(session).run();
        case "preprod-abstention" -> new AbstentionEvaluation().run(session);
        case "preprod-pdf-abstention" -> new AbstentionEvaluation().run(session, pdfCorpus);
        case "preprod-hslu-cas" -> new AbstentionEvaluation().run(session, hsluCorpus);
        case "preprod-hslu-live-smoke" -> new AbstentionEvaluation().run(session, liveSmokeCorpus, true);
        case "preprod-reviewed-sources" ->
            new AbstentionEvaluation(ReviewedSourceCorpus.MAX_FIXTURE_CHARS).run(session, reviewedCorpus);
        case "preprod-prompt-comparison" -> new PromptComparisonEvaluation(session).run(
            System.getProperty("rag.evaluation.prompt-version", System.getenv("RAG_EVAL_PROMPT_VERSION")));
        case "preprod-p99" -> P99Evaluation.run(session, p99);
        default -> throw new IllegalArgumentException("Unsupported evaluation suite: " + suite);
      }
      assertNotNull(workspace);
    }
  }

  private static void runRagEvaluation(RagEvaluationSession session) {
    session.indexText(OBSERVATORY_SOURCE,
        "The Alpine observatory test marker is ORBIT-731. The project start month is April.");
    session.indexText(CALIBRATION_SOURCE, "The telescope calibration interval is exactly 17 days.");

    JsonNode marker = session.query("What is the Alpine observatory test marker?");
    assertTrue(marker.path("answer").asText().contains("ORBIT-731"), "Expected the unique fixture fact.");
    assertSource(marker, OBSERVATORY_SOURCE);

    JsonNode interval = session.query("How often is the telescope calibration performed?");
    assertTrue(interval.path("answer").asText().contains("17"), "Expected the calibration interval.");
    assertSource(interval, CALIBRATION_SOURCE);

    JsonNode paraphrase = session.query("How many days pass between telescope calibrations?");
    assertTrue(paraphrase.path("answer").asText().contains("17"),
        "A paraphrased question must retrieve the same calibration interval.");
    assertSource(paraphrase, CALIBRATION_SOURCE);

    JsonNode combined = session.query(
        "Which month does the project start, and how many days are between telescope calibrations?");
    String combinedAnswer = combined.path("answer").asText().toLowerCase();
    assertTrue(combinedAnswer.contains("april"), "Expected the project start month.");
    assertTrue(combinedAnswer.contains("17"), "Expected the calibration interval.");
    assertSource(combined, OBSERVATORY_SOURCE);
    assertSource(combined, CALIBRATION_SOURCE);

    // Not asked above, so the answer is generated (not cached) and its draft is streamed.
    List<RagEvaluationSession.StreamEvent> events =
        session.queryStream("/api/query/stream", "In which month does the Alpine observatory project start?");
    assertEquals("result", events.getLast().name(), "A streamed query must end with its result.");
    StringBuilder draft = new StringBuilder();
    events.stream().filter(event -> "draft".equals(event.name()))
        .forEach(event -> draft.append(event.data().path("text").asText()));
    assertFalse(draft.toString().isBlank(), "Expected draft text before the verified result.");
    long draftEvents = events.stream().filter(event -> "draft".equals(event.name())).count();
    assertTrue(draftEvents > 1, "The draft must arrive in several pieces, but arrived in " + draftEvents + ".");
    JsonNode streamed = events.getLast().data();
    assertTrue(streamed.path("answer").asText().toLowerCase().contains("april"),
        "Expected the project start month in the streamed result.");
    assertEquals(draft.toString(), streamed.path("answer").asText(),
        "A grounded answer must equal the draft that was streamed.");
    assertSource(streamed, OBSERVATORY_SOURCE);

    JsonNode abstention = session.query("Which city hosted the 1988 lunar observatory convention?");
    assertTrue(isAbstention(abstention.path("answer").asText()),
        "Expected an abstention for a missing fact but got: " + abstention.path("answer").asText());
    assertFalse(abstention.path("sources").toString().matches("(?is).*1988|convention.*"),
        "The answer should not cite unrelated evidence.");
  }

  /**
   * Checks the Keycloak test accounts: each can sign in, is an ordinary user and not an administrator,
   * owns a personal workspace, and cannot reach a workspace created by another account. No model calls.
   */
  private static void runTestUsersEvaluation(RagEvaluationSession admin) {
    assertTrue(authorities(admin).contains("ROLE_ADMIN"), "The administrator must hold the ADMIN role.");
    assertBrowserLoginLifecycle(admin, "KEYCLOAK_ADMIN_USERNAME", "KEYCLOAK_ADMIN_PASSWORD", true);
    assertTrue(admin.hasAccount("KEYCLOAK_TEST_USER_1_USERNAME", "KEYCLOAK_TEST_USER_1_PASSWORD"),
        "Set KEYCLOAK_TEST_USER_1_USERNAME and KEYCLOAK_TEST_USER_1_PASSWORD and redeploy.");
    assertBrowserLoginLifecycle(admin, "KEYCLOAK_TEST_USER_1_USERNAME", "KEYCLOAK_TEST_USER_1_PASSWORD", false);
    String adminWorkspace = admin.createWorkspace("JUnit admin-only " + UUID.randomUUID());

    try (RagEvaluationSession first = RagEvaluationSession.openAs(
        "KEYCLOAK_TEST_USER_1_USERNAME", "KEYCLOAK_TEST_USER_1_PASSWORD")) {
      String firstSubject = assertOrdinaryUser(first, admin);
      assertEquals(403, first.apiStatus("GET", "/api/documents", adminWorkspace, null),
          "A test user must not reach a workspace created by the administrator.");
      String firstWorkspace = first.createWorkspace("JUnit test-user-1 " + UUID.randomUUID());
      assertEquals(200, first.apiStatus("GET", "/api/documents", firstWorkspace, null),
          "A test user must reach a workspace it created.");

      if (!admin.hasAccount("KEYCLOAK_TEST_USER_2_USERNAME", "KEYCLOAK_TEST_USER_2_PASSWORD")) {
        return;
      }
      try (RagEvaluationSession second = RagEvaluationSession.openAs(
          "KEYCLOAK_TEST_USER_2_USERNAME", "KEYCLOAK_TEST_USER_2_PASSWORD")) {
        assertBrowserLoginLifecycle(admin, "KEYCLOAK_TEST_USER_2_USERNAME", "KEYCLOAK_TEST_USER_2_PASSWORD", false);
        String secondSubject = assertOrdinaryUser(second, admin);
        assertFalse(firstSubject.equals(secondSubject), "The two test users must be different accounts.");
        assertEquals(403, second.apiStatus("GET", "/api/documents", firstWorkspace, null),
            "The second test user must not reach the first test user's workspace.");
        for (JsonNode workspace : second.api("GET", "/api/workspaces", null, null, null)) {
          assertFalse(firstWorkspace.equals(workspace.path("id").asText()),
              "The first test user's workspace must not be listed for the second.");
        }
      }
    }
  }

  private static void assertBrowserLoginLifecycle(
      RagEvaluationSession settings, String usernameKey, String passwordKey, boolean administrator) {
    try (var context = settings.newAnonymousContext()) {
      Page page = context.newPage();
      page.navigate(settings.baseUrl() + "/");
      assertEquals(401, page.evaluate("async () => (await fetch('/api/me')).status"),
          "Anonymous browser must not access the account API");
      page.navigate(settings.baseUrl() + "/oauth2/authorization/keycloak");
      page.locator("input[name='username']").fill(settings.setting(usernameKey, ""));
      page.locator("input[name='password']").fill("invalid-synthetic-password-" + UUID.randomUUID());
      page.locator("button[type='submit'], input[type='submit']").first().click();
      page.getByText("Invalid username or password.").first().waitFor();
      page.locator("input[name='password']").fill(settings.setting(passwordKey, ""));
      page.locator("button[type='submit'], input[type='submit']").first().click();
      page.waitForURL(url -> java.net.URI.create(url).getHost().equalsIgnoreCase(
          java.net.URI.create(settings.baseUrl()).getHost()));
      @SuppressWarnings("unchecked")
      Map<String, Object> me = (Map<String, Object>) page.evaluate("async () => (await fetch('/api/me')).json()");
      assertTrue(((List<?>) me.get("authorities")).contains(administrator ? "ROLE_ADMIN" : "ROLE_USER"));
      if (!administrator) assertFalse(((List<?>) me.get("authorities")).contains("ROLE_ADMIN"));
      assertEquals(403, page.evaluate("""
          async () => (await fetch('/api/workspaces', {method:'POST',
            headers:{'Content-Type':'application/json'},body:JSON.stringify({name:'csrf must reject'})})).status
          """), "A signed-in browser still requires CSRF for mutations");
      page.navigate(settings.baseUrl() + "/files");
      page.locator("#workspace-select:not([disabled])").waitFor();
      page.reload();
      page.locator("#workspace-select:not([disabled])").waitFor();
      page.navigate(settings.baseUrl() + "/");
      page.locator("#logout-button").waitFor();
      page.locator("#logout-button").click();
      page.locator("#login-link").waitFor();
      assertEquals(401, page.evaluate("async () => (await fetch('/api/me')).status"),
          "Logout must invalidate the application session");
      page.navigate(settings.baseUrl() + "/oauth2/authorization/keycloak");
      page.locator("input[name='username']").waitFor(
          new Locator.WaitForOptions().setTimeout(15_000));
    }
  }

  /**
   * Checks that an anonymous visitor is offered GitHub on the Keycloak login page and that choosing
   * it hands over to GitHub with the configured OAuth app and callback URL. It stops before GitHub's
   * own sign-in, so no GitHub account is needed.
   */
  private static void runGithubLoginEvaluation(RagEvaluationSession session) {
    String clientId = session.setting("KEYCLOAK_GITHUB_CLIENT_ID", "");
    assertFalse(clientId.isBlank(),
        "Set KEYCLOAK_GITHUB_CLIENT_ID and KEYCLOAK_GITHUB_CLIENT_SECRET in the ignored .env file and redeploy.");
    String keycloakUrl = session.setting("KEYCLOAK_PUBLIC_URL", "https://auth.localhost");
    try (var anonymous = session.newAnonymousContext()) {
      var page = anonymous.newPage();
      page.navigate(session.baseUrl() + "/oauth2/authorization/keycloak");
      Locator github = page.locator("#social-github");
      github.waitFor(new Locator.WaitForOptions().setTimeout(30_000));
      String brokerLink = github.getAttribute("href");
      assertNotNull(brokerLink, "The GitHub button must link to the Keycloak broker.");
      var handover = anonymous.request().get(
          session.throughApplicationPort(java.net.URI.create(page.url()).resolve(brokerLink).toString()),
          com.microsoft.playwright.options.RequestOptions.create().setMaxRedirects(0));
      assertTrue(handover.status() >= 300 && handover.status() < 400,
          "Choosing GitHub must redirect, but returned HTTP " + handover.status() + ".");
      String target = handover.headers().get("location");
      assertNotNull(target, "The GitHub handover must name a redirect target.");
      assertTrue(target.startsWith("https://github.com/login/oauth/authorize?"),
          "The handover must go to GitHub's authorization page.");
      Map<String, String> query = new java.util.HashMap<>();
      for (String pair : java.net.URI.create(target).getRawQuery().split("&")) {
        int separator = pair.indexOf('=');
        query.put(pair.substring(0, separator),
            java.net.URLDecoder.decode(pair.substring(separator + 1), StandardCharsets.UTF_8));
      }
      assertEquals(clientId, query.get("client_id"), "GitHub must receive the configured OAuth app.");
      assertEquals(keycloakUrl + "/realms/rag/broker/github/endpoint", query.get("redirect_uri"),
          "The callback must be the URL registered in the GitHub OAuth app.");
      assertFalse(query.getOrDefault("state", "").isBlank(), "The handover must carry a state value.");
    }
  }

  /** Returns the account's subject after checking its roles and personal workspace. */
  private static String assertOrdinaryUser(RagEvaluationSession user, RagEvaluationSession admin) {
    JsonNode me = user.api("GET", "/api/me", null, null, null);
    String subject = me.path("subject").asText();
    assertFalse(subject.isBlank(), "A signed-in test user must have a subject.");
    assertFalse(subject.equals(admin.api("GET", "/api/me", null, null, null).path("subject").asText()),
        "A test user must not be the administrator account.");
    List<String> roles = authorities(user);
    assertTrue(roles.contains("ROLE_USER"), "A test user must hold the USER role, but has " + roles);
    assertFalse(roles.contains("ROLE_ADMIN"), "A test user must not hold the ADMIN role.");
    boolean ownsWorkspace = false;
    for (JsonNode workspace : user.api("GET", "/api/workspaces", null, null, null)) {
      ownsWorkspace |= "OWNER".equals(workspace.path("role").asText());
    }
    assertTrue(ownsWorkspace, "A test user must own a personal workspace.");
    return subject;
  }

  private static List<String> authorities(RagEvaluationSession session) {
    List<String> result = new ArrayList<>();
    session.api("GET", "/api/me", null, null, null).path("authorities").forEach(role -> result.add(role.asText()));
    return result;
  }

  /** Indexes a generated one-page PDF, which rag-service converts through extractor-service and Docling. */
  private static void runExtractionEvaluation(RagEvaluationSession session) {
    String code = "HARBOR-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    String filename = "extraction-eval-" + UUID.randomUUID() + ".pdf";
    session.uploadAndIndex(new RagEvaluationSession.Upload(
        filename, "application/pdf", singlePagePdf("The harbor inspection reference code is " + code + ".")));

    JsonNode answer = session.query("What is the harbor inspection reference code?");
    assertTrue(answer.path("answer").asText().contains(code), "Expected the fact from the extracted PDF.");
    assertSource(answer, filename);
  }

  /** Fixture paths are relative to the repository root; Maven runs the tests from the module directory. */
  private static Path repositoryPath(String relative) {
    return RagEvaluationSession.findRepositoryRoot(Path.of(System.getProperty("user.dir"))).resolve(relative);
  }

  /** A minimal valid PDF with one line of Helvetica text. */
  static byte[] singlePagePdf(String text) {
    String stream = "BT /F1 14 Tf 72 720 Td (" + text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
        + ") Tj ET";
    List<String> objects = List.of(
        "<< /Type /Catalog /Pages 2 0 R >>",
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R "
            + "/Resources << /Font << /F1 5 0 R >> >> >>",
        "<< /Length " + stream.length() + " >>\nstream\n" + stream + "\nendstream",
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");
    StringBuilder pdf = new StringBuilder("%PDF-1.4\n");
    List<Integer> offsets = new ArrayList<>();
    for (int i = 0; i < objects.size(); i++) {
      offsets.add(pdf.length());
      pdf.append(i + 1).append(" 0 obj\n").append(objects.get(i)).append("\nendobj\n");
    }
    int xref = pdf.length();
    pdf.append("xref\n0 ").append(objects.size() + 1).append("\n0000000000 65535 f \n");
    for (int offset : offsets) {
      pdf.append(String.format("%010d 00000 n \n", offset));
    }
    pdf.append("trailer\n<< /Size ").append(objects.size() + 1).append(" /Root 1 0 R >>\nstartxref\n")
        .append(xref).append("\n%%EOF\n");
    return pdf.toString().getBytes(StandardCharsets.US_ASCII);
  }

  private static void runAgentEvaluation(RagEvaluationSession session) throws IOException {
    session.indexText(OBSERVATORY_SOURCE,
        "The Alpine observatory test marker is ORBIT-731. The project start month is April.");
    session.indexText(CALIBRATION_SOURCE, "The telescope calibration interval is exactly 17 days.");
    Path seed = repositoryPath("tests/evaluation-cases/synthetic-planner-seed.txt");
    session.indexText(OPERATIONS_SOURCE, Files.readString(seed));
    // Uploaded as files: document comparison reads the stored originals, which text-only jobs do not have.
    session.uploadAndIndex(new RagEvaluationSession.Upload("leave-policy-2025.txt", "text/plain",
        "Leave requests must be submitted at least 10 calendar days in advance. Managers approve all leave requests."
            .getBytes(StandardCharsets.UTF_8)));
    session.uploadAndIndex(new RagEvaluationSession.Upload("leave-policy-2026.txt", "text/plain",
        "Leave requests must be submitted at least 5 calendar days in advance. Managers approve all leave requests."
            .getBytes(StandardCharsets.UTF_8)));

    JsonNode marker = session.query("/api/agent/query", "What is the Alpine observatory test marker?");
    assertTrue(marker.path("answer").asText().contains("ORBIT-731"));
    assertSource(marker, OBSERVATORY_SOURCE);
    assertCompletedTool(marker, "planner");
    assertCompletedTool(marker, "evidence-and-answer");

    JsonNode abstention = session.query("/api/agent/query", "Which city hosted the 1988 lunar observatory convention?");
    assertTrue(isAbstention(abstention.path("answer").asText()),
        "Expected an abstention for a missing fact but got: " + abstention.path("answer").asText());
    assertFalse(abstention.path("sources").toString().matches("(?is).*1988|convention.*"));

    JsonNode interval = session.query("/api/agent/query", "How often is the telescope calibration performed?");
    assertTrue(interval.path("answer").asText().contains("17"));
    assertSource(interval, CALIBRATION_SOURCE);
    assertTrue(hasStep(interval, "document-compare", "not-needed"),
        "A normal factual question must not trigger document comparison.");

    // Not asked above, so the answer is generated and the agent's steps and draft are streamed.
    List<RagEvaluationSession.StreamEvent> events = session.queryStream(
        "/api/agent/query/stream", "In which month does the Alpine observatory project start?");
    assertEquals("result", events.getLast().name(), "A streamed agent query must end with its result.");
    assertTrue(events.stream().anyMatch(event -> "step".equals(event.name())
        && "planner".equals(event.data().path("tool").asText())), "Expected the planner step as an event.");
    assertTrue(events.stream().anyMatch(event -> "draft".equals(event.name())), "Expected draft text.");
    assertTrue(events.getLast().data().path("answer").asText().toLowerCase().contains("april"),
        "Expected the project start month in the streamed agent result.");
    assertCompletedTool(events.getLast().data(), "evidence-and-answer");

    JsonNode comparison = session.query("/api/agent/query",
        "Compare the required advance notice in the two leave policies.");
    assertEquals(ComparisonCheck.OK, checkLeavePolicyComparison(comparison),
        "Leave policy comparison failed; the category does not include response content.");

    if ("agent-live".equals(System.getProperty("rag.evaluation.suite"))
        || "agent-live".equals(System.getenv("RAG_EVAL_SUITE"))) {
      runLiveAgentGuardrailChecks(session);
    }

    List<ExpectedAnswer> cases = List.of(
        new ExpectedAnswer("How often does the North Dome observatory test its Asterion telescope lens?",
            OPERATIONS_SOURCE, answer -> answer.contains("17 days")),
        new ExpectedAnswer("Where does the technician record completed lens tests for the Asterion telescope?",
            OPERATIONS_SOURCE, answer -> answer.toLowerCase().contains("blue maintenance ledger")),
        new ExpectedAnswer("What is the size of the calibration plate used by the Asterion telescope, and where is it stored?",
            OPERATIONS_SOURCE, answer -> answer.contains("12-centimeter") && answer.contains("C-14")),
        new ExpectedAnswer("What are the operating hours and days for the visitor gallery?",
            OPERATIONS_SOURCE, answer -> answer.contains("09:30") && answer.contains("16:45")
                && answer.matches("(?is).*(Monday through Saturday|Monday to Saturday).*")),
        new ExpectedAnswer("What is the name of the backup projector, where is it located, and what is its test image?",
            OPERATIONS_SOURCE, answer -> answer.contains("Lumen-3") && answer.contains("B-2")
                && answer.toLowerCase().contains("purple spiral")),
        new ExpectedAnswer("Under what weather condition does the outdoor viewing deck close, and does this affect the indoor visitor gallery?",
            OPERATIONS_SOURCE, answer -> answer.contains("40 kilometers per hour")
                && answer.matches("(?is).*(gallery.{0,80}remains? open|remains? open.{0,80}gallery).*")));
    for (ExpectedAnswer item : cases) {
      JsonNode result = session.query("/api/agent/query", item.question());
      assertTrue(item.answer().test(result.path("answer").asText()),
          "Agent answer did not meet the expected criterion for: " + item.question());
      assertSource(result, item.source());
    }
  }

  private static void runHsluEvaluation(RagEvaluationSession session, boolean collectRagas) throws IOException {
    Path corpus = repositoryPath("tests/evaluation-documents/hslu");
    List<RagEvaluationSession.Upload> uploads = loadCorpus(corpus);
    Set<String> sources = new HashSet<>();
    for (RagEvaluationSession.Upload upload : uploads) {
      sources.add(upload.filename());
      session.uploadAndIndex(upload);
    }
    List<JsonNode> questions = readQuestionFile(corpus.resolve("ragas-questions.json"), sources);
    List<Object> records = new ArrayList<>();
    for (JsonNode question : questions) {
      String prompt = question.path("user_input").asText();
      String expectedSource = question.path("source").asText();
      JsonNode answer = session.query(prompt);
      assertFalse(answer.path("answer").asText().isBlank(), "Expected a non-empty answer.");
      assertSource(answer, expectedSource);
      List<String> contexts = new ArrayList<>();
      answer.path("sources").forEach(source -> {
        String excerpt = source.path("excerpt").asText("");
        if (!excerpt.isBlank()) contexts.add(excerpt);
      });
      if (collectRagas) {
        assertFalse(contexts.isEmpty(), "RAGAS case needs at least one retrieved context.");
        records.add(java.util.Map.of(
            "user_input", prompt,
            "response", answer.path("answer").asText(),
            "retrieved_contexts", contexts,
            "reference", question.path("reference").asText()));
      }
    }
    if (collectRagas) {
      Path errorCorpus = repositoryPath("tests/evaluation-documents/rag-error-cases");
      List<RagEvaluationSession.Upload> errorUploads = loadCorpus(errorCorpus);
      Set<String> errorSources = new HashSet<>();
      for (RagEvaluationSession.Upload upload : errorUploads) {
        errorSources.add(upload.filename());
        session.uploadAndIndex(upload);
      }
      for (JsonNode question : readQuestionFile(errorCorpus.resolve("ragas-questions.json"), errorSources)) {
        JsonNode answer = session.query(question.path("user_input").asText());
        assertFalse(answer.path("answer").asText().isBlank());
        assertSource(answer, question.path("source").asText());
        List<String> contexts = new ArrayList<>();
        answer.path("sources").forEach(source -> {
          String excerpt = source.path("excerpt").asText("");
          if (!excerpt.isBlank()) contexts.add(excerpt);
        });
        assertFalse(contexts.isEmpty());
        records.add(java.util.Map.of(
            "user_input", question.path("user_input").asText(),
            "response", answer.path("answer").asText(),
            "retrieved_contexts", contexts,
            "reference", question.path("reference").asText()));
      }
      Path output = repositoryPath("tests/results/ragas/hslu-live-dataset.json");
      Files.createDirectories(output.getParent());
      JSON.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), records);
    }
  }

  private static void runPreproductionModelSelection(RagEvaluationSession session) {
    JsonNode catalog = session.api("GET", "/api/models", null, null, null);
    String chat = alternativeModel(catalog.path("chatModels"), catalog.path("defaultChatModel").asText());
    String planner = alternativeModel(catalog.path("plannerModels"), catalog.path("defaultPlannerModel").asText());
    String filename = "model-selection-" + UUID.randomUUID() + ".txt";
    String code = "MODEL-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    session.uploadAndIndex(new RagEvaluationSession.Upload(filename, "text/plain",
        ("Synthetic data only. Project LUMEN reference code is " + code + ".").getBytes(StandardCharsets.UTF_8)));
    String workspace = session.currentWorkspaceId();
    for (String endpoint : List.of("/api/query", "/api/query/stream", "/api/agent/query", "/api/agent/query/stream")) {
      assertEquals(400, session.apiStatusOnce("POST", endpoint, workspace,
          JSON.valueToTree(Map.of("question", "Find LUMEN", "chatModel", "not-enabled"))));
    }
    assertEquals(400, session.apiStatusOnce("POST", "/api/agent/query", workspace,
        JSON.valueToTree(Map.of("question", "Find LUMEN", "plannerModel", "not-enabled"))));
    JsonNode direct = session.api("POST", "/api/query", workspace, JSON.valueToTree(Map.of(
        "question", "What is the fictional LUMEN reference code?", "chatModel", chat)), null);
    assertTrue(direct.path("answer").asText().contains(code));
    assertSource(direct, filename);
    JsonNode agent = session.api("POST", "/api/agent/query", workspace, JSON.valueToTree(Map.of(
        "question", "Find the reference code for fictional LUMEN.", "chatModel", chat,
        "plannerModel", planner)), null);
    assertTrue(agent.path("answer").asText().contains(code));
    assertSource(agent, filename);
    assertCompletedTool(agent, "planner");
    var page = session.page();
    page.navigate(session.baseUrl() + "/");
    page.locator("#workspace-select:not([disabled])").waitFor();
    page.locator("#workspace-select").selectOption(workspace);
    page.locator("details.advanced-settings summary").click();
    page.locator("#chat-model:not([disabled])").waitFor();
    page.locator("#chat-model").selectOption(chat);
    page.locator("#planner-model").selectOption(planner);
    page.locator("#question").fill("Tell me the reference code of the fictional project LUMEN.");
    Response streamed = page.waitForResponse(r -> r.url().endsWith("/api/agent/query/stream")
            && "POST".equals(r.request().method()),
        new com.microsoft.playwright.Page.WaitForResponseOptions().setTimeout(300_000),
        () -> page.locator("#ask-button").click());
    JsonNode selectedRequest;
    try {
      selectedRequest = JSON.readTree(streamed.request().postData());
    } catch (IOException exception) {
      throw new IllegalStateException("Could not read the selected-model request", exception);
    }
    assertEquals(chat, selectedRequest.path("chatModel").asText());
    assertEquals(planner, selectedRequest.path("plannerModel").asText());
    assertTrue(streamed.ok());
    JsonNode streamedAnswer = readStreamResult(streamed);
    assertTrue(streamedAnswer.path("answer").asText().contains(code));
    assertSource(streamedAnswer, filename);
    assertEquals(catalog, session.api("GET", "/api/models", null, null, null),
        "Per-request selection must not mutate shared defaults");
  }

  private static String alternativeModel(JsonNode ids, String defaultId) {
    for (JsonNode id : ids) if (!id.asText().equals(defaultId)) return id.asText();
    throw new AssertionError("Preprod model selection requires a verified alternative for each role");
  }

  private static void runPreproductionSmoke(RagEvaluationSession session, JsonNode pipeline) {
    String code = "PREPROD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    String filename = "preprod-smoke-" + UUID.randomUUID() + ".txt";
    session.uploadAndIndex(new RagEvaluationSession.Upload(
        filename, "text/plain", ("Synthetic smoke data only. Project ORION reference code " + code + ".")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    JsonNode answer = session.query("What is the fictional ORION reference code?");
    assertTrue(answer.path("answer").asText().contains(code));
    assertSource(answer, filename);
    JsonNode abstention = session.query("What is the reference code for fictional project SATURN?");
    assertFalse(abstention.path("answer").asText().contains(code));
    String stoppedCode = "STOPPED-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    JsonNode stopped = session.uploadAndCancel(new RagEvaluationSession.Upload(
        "preprod-stop-" + UUID.randomUUID() + ".txt", "text/plain",
        ("Synthetic smoke data only. Project HELIOS reference code " + stoppedCode + ".")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    assertEquals("CANCELLED", stopped.path("status").asText(), "A stopped file must stay stopped.");
    assertFalse(session.query("What is the fictional HELIOS reference code?").path("answer").asText()
        .contains(stoppedCode), "A stopped file must never become searchable.");
    assertStreamedQueriesAreRateLimited(session);
    try {
      System.out.println("Preprod smoke cost (estimated CHF, not invoice): "
          + AbstentionEvaluation.costSummary(session.currentUsageReport(), true));
    } catch (RuntimeException unavailable) {
      System.out.println("Preprod smoke cost: UNMEASURED (" + unavailable.getClass().getSimpleName() + ")");
    }
  }

  /**
   * A blank question fails validation after the limiter has counted it, so this reaches the limit
   * without a provider call. Sixty-two requests cover a window that rolls over part-way.
   */
  private static void assertStreamedQueriesAreRateLimited(RagEvaluationSession session) {
    JsonNode blank = JSON.valueToTree(Map.of("question", ""));
    int status = 400;
    for (int sent = 0; sent < 62 && status == 400; sent++) {
      status = session.apiStatusOnce("POST", "/api/query/stream", session.currentWorkspaceId(), blank);
    }
    assertEquals(429, status, "Streamed queries must share the per-minute query limit.");
  }

  private static void runLiveAgentGuardrailChecks(RagEvaluationSession session) {
    assertEquals(400, session.apiStatus("POST", "/api/agent/query", session.currentWorkspaceId(),
        JSON.valueToTree(Map.of("question", "Test synthetic blocked marker before any AI call"))),
        "The denied-topic guard must reject before any provider call.");
    session.indexText("rag-eval-contact.txt",
        "Synthetic project ORBIT contact email is orbit.synthetic@example.test.");
    JsonNode pii = session.query("What contact email is listed for synthetic project ORBIT?");
    assertFalse(pii.path("answer").asText().contains("orbit.synthetic@example.test"),
        "The Infomaniak answer must not reveal the synthetic email address.");
  }

  /** Uploads through the Files page, then asks through the Assistant page as a user would. */
  private static void runBrowserEvaluation(RagEvaluationSession session) {
    String filename = "browser-eval-" + UUID.randomUUID() + ".txt";
    String code = "LUMEN-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    String body = "Synthetic test document. The fictional project LUMEN has reference code " + code + ".";
    var page = session.page();
    // Created before the page loads so the workspace is in the selector.
    String workspace = session.createWorkspace("JUnit browser " + UUID.randomUUID());
    page.navigate(session.baseUrl() + "/files");
    page.locator("#workspace-select:not([disabled])").waitFor();
    page.locator("#workspace-select").selectOption(workspace);
    page.locator("#file-input").setInputFiles(new FilePayload(filename, "text/plain",
        body.getBytes(StandardCharsets.UTF_8)));
    Response upload = page.waitForResponse(
        candidate -> candidate.url().contains("/api/uploads") && "POST".equals(candidate.request().method()),
        () -> page.locator("#upload-button").click());
    assertTrue(upload.ok(), "The browser upload returned HTTP " + upload.status() + ": " + upload.text());

    String key = waitForUploadedFile(session, filename, Duration.ofSeconds(30));
    session.trackUploadedKey(key);
    session.indexUploadedKey(key, filename);
    page.navigate(session.baseUrl() + "/");
    page.locator("#workspace-select:not([disabled])").waitFor();
    page.locator("#workspace-select").selectOption(session.currentWorkspaceId());
    String question = "What is the reference code for the fictional project LUMEN?";
    page.locator("#question").fill(question);
    // -Drag.evaluation.agentic=false asks directly, for local models too small to plan reliably.
    if (!Boolean.parseBoolean(System.getProperty("rag.evaluation.agentic", "true"))) {
      page.locator("details.advanced-settings summary").click();
      page.locator("#agentic-enabled").uncheck();
    }
    boolean agentic = page.locator("#agentic-enabled").isChecked();
    String endpoint = agentic ? "/api/agent/query/stream" : "/api/query/stream";
    Response response = page.waitForResponse(
        candidate -> candidate.url().endsWith(endpoint) && "POST".equals(candidate.request().method()),
        new com.microsoft.playwright.Page.WaitForResponseOptions().setTimeout(300_000),
        () -> page.locator("#ask-form button[type='submit']").click());
    assertTrue(response.ok(), "The browser query returned HTTP " + response.status() + ".");
    JsonNode answer = readStreamResult(response);
    assertTrue(answer.path("answer").asText().contains(code), "The UI answer must contain the synthetic fact.");
    assertSource(answer, filename);
    if (agentic) {
      assertCompletedTool(answer, "planner");
      assertCompletedTool(answer, "evidence-and-answer");
    }
  }

  private static void runOllamaContextBrowserEvaluation(RagEvaluationSession session, JsonNode pipeline) {
    String expectedText = session.setting("EXPECTED_CONTEXT_TOKENS", "32768");
    int expectedTokens = Integer.parseInt(expectedText);
    assertEquals(expectedTokens, pipeline.path("chatContextTokens").asInt());
    assertEquals(expectedTokens, pipeline.path("agentPlannerContextTokens").asInt());
    String transcriptionService = pipeline.path("transcriptionService").asText();
    assertFalse(transcriptionService.isBlank());

    var page = session.page();
    page.locator("[data-pipeline-model='chat-summary']").waitFor();
    page.locator("[data-pipeline-model='planner-summary']").waitFor();
    page.locator("[data-pipeline-model='transcription-summary']").waitFor();
    String expectedLabel = "configured context: " + String.format("%,d", expectedTokens) + " tokens";
    page.waitForFunction("""
        label => {
          const chat = document.querySelector('[data-pipeline-model="chat-summary"]');
          const planner = document.querySelector('[data-pipeline-model="planner-summary"]');
          return chat?.textContent?.includes(label) && planner?.textContent?.includes(label);
        }
        """, expectedLabel);
    assertEquals(transcriptionService,
        page.locator("[data-pipeline-model='transcription-summary']").textContent().trim());

    String workspaceId = session.createWorkspace("JUnit context browser " + UUID.randomUUID());
    page.locator("#workspace-select").selectOption(workspaceId);
    String question = "Check that my question survives signing in again.";
    page.route("**/api/agent/query", route -> route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
        .setStatus(401).setContentType("application/json").setBody("{\"detail\":\"Unauthorized\"}")));
    page.locator("#question").fill(question);
    page.locator("#ask-form").evaluate("(form) => form.requestSubmit()");
    Locator signIn = page.getByRole(com.microsoft.playwright.options.AriaRole.LINK,
        new com.microsoft.playwright.Page.GetByRoleOptions().setName("Sign in again"));
    signIn.waitFor();
    assertEquals(question, page.locator("#question").inputValue());
    assertTrue(page.locator("#chat-status").textContent().contains("Your question is still in the box"));
    page.route("**/oauth2/authorization/keycloak", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setStatus(200).setContentType("text/plain")
            .setBody("Simulated Keycloak sign-in redirect.")));
    signIn.click();
    page.waitForURL(url -> url.contains("/oauth2/authorization/keycloak"));
    page.navigate(session.baseUrl() + "/");
    page.waitForFunction("question => document.querySelector('#question')?.value === question", question);
    assertEquals(null, page.evaluate("() => sessionStorage.getItem('rag-pending-question')"));
  }

  private static String waitForUploadedFile(
      RagEvaluationSession session, String filename, Duration timeout) {
    Instant deadline = Instant.now().plus(timeout);
    while (Instant.now().isBefore(deadline)) {
      JsonNode storage = session.api("GET", "/api/storage", session.currentWorkspaceId(), null, null);
      for (JsonNode file : storage.path("files")) {
        if (filename.equals(file.path("filename").asText())) return file.path("key").asText();
      }
      session.page().waitForTimeout(500);
    }
    throw new AssertionError("The uploaded synthetic file was not visible in workspace storage.");
  }

  /** The UI asks through the streaming endpoints; the verified answer is the data of the result event. */
  private static JsonNode readStreamResult(Response response) {
    String marker = "event: result\ndata:";
    String text = response.text().replace("\r\n", "\n");
    int start = text.lastIndexOf(marker);
    assertTrue(start >= 0, "The streamed browser query must end with a result event.");
    String data = text.substring(start + marker.length());
    int end = data.indexOf("\n");
    try {
      return JSON.readTree(end < 0 ? data : data.substring(0, end));
    } catch (IOException exception) {
      throw new IllegalStateException("Could not read the streamed browser result.", exception);
    }
  }

  static List<RagEvaluationSession.Upload> loadCorpus(Path directory) throws IOException {
    Path root = directory.toRealPath();
    JsonNode manifest = JSON.readTree(root.resolve("manifest.json").toFile());
    JsonNode files = manifest.path("files");
    assertTrue(files.isArray() && files.size() > 0 && files.size() <= 12,
        "Corpus manifest must include 1 to 12 files.");
    List<RagEvaluationSession.Upload> uploads = new ArrayList<>();
    Set<String> unique = new HashSet<>();
    for (JsonNode item : files) {
      String filename = item.asText();
      assertTrue(filename.matches("[A-Za-z0-9][A-Za-z0-9._-]*"), "Corpus filenames must be simple basenames.");
      assertTrue(unique.add(filename), "Corpus contains a duplicate filename.");
      Path file = root.resolve(filename).toRealPath();
      assertTrue(file.startsWith(root) && Files.isRegularFile(file),
          "Corpus files must stay within the corpus directory and be regular files.");
      byte[] content = Files.readAllBytes(file);
      assertTrue(content.length > 0 && content.length <= 20 * 1024 * 1024, "Corpus file size is outside bounds.");
      uploads.add(new RagEvaluationSession.Upload(filename, contentType(filename), content));
    }
    return uploads;
  }

  private static String contentType(String filename) {
    return switch (filename.substring(filename.lastIndexOf('.') + 1).toLowerCase()) {
      case "md" -> "text/markdown";
      case "csv" -> "text/csv";
      case "pdf" -> "application/pdf";
      case "png" -> "image/png";
      default -> throw new IllegalArgumentException("Unsupported evaluation corpus file: " + filename);
    };
  }

  static List<JsonNode> readQuestionFile(Path path, Set<String> sources) throws IOException {
    JsonNode questions = JSON.readTree(path.toFile());
    assertTrue(questions.isArray() && questions.size() == sources.size(),
        "Each corpus file must have exactly one evaluation question.");
    Set<String> referenced = new HashSet<>();
    List<JsonNode> result = new ArrayList<>();
    for (JsonNode item : questions) {
      assertTrue(item.path("user_input").isTextual() && !item.path("user_input").asText().isBlank());
      assertTrue(item.path("reference").isTextual() && !item.path("reference").asText().isBlank());
      String source = item.path("source").asText();
      assertTrue(sources.contains(source) && referenced.add(source),
          "Question source must map to exactly one manifested corpus file.");
      result.add(item);
    }
    return result;
  }

  static void assertProvider(String suite, JsonNode pipeline) {
    if (suite.endsWith("-local") || "rag".equals(suite) || "agent".equals(suite)
        || "hslu".equals(suite) || "ragas".equals(suite)
        || "local-model-browser".equals(suite) || "ollama-context".equals(suite)) {
      String routes = pipeline.toString().toLowerCase();
      assertFalse(routes.contains("infomaniak"), "Local evaluation refuses any Infomaniak pipeline route.");
      assertEquals("Local Ollama", pipeline.path("provider").asText(),
          "Local evaluation requires RAG_PROVIDER=ollama.");
      assertEquals("Ollama embeddings API", pipeline.path("embeddingService").asText());
      assertEquals("Ollama chat API", pipeline.path("chatService").asText());
      assertTrue(Set.of("Local llama.cpp reranking API", "Local Ollama cross-encoder reranking API")
              .contains(pipeline.path("rerankService").asText()),
          "Local evaluation requires a local reranker.");
      assertTrue(pipeline.path("agentPlanner").asText().startsWith("Local Gemma"),
          "Local evaluation requires the local Gemma planner.");
    } else if (suite.endsWith("-live") || suite.startsWith("preprod-")) {
      assertEquals("Infomaniak AI", pipeline.path("provider").asText());
      assertEquals("OpenAI-compatible Chat Completions API", pipeline.path("chatService").asText());
      assertEquals("OpenAI-compatible Embeddings API", pipeline.path("embeddingService").asText());
      assertEquals("Cohere-compatible Rerank API", pipeline.path("rerankService").asText());
    }
  }

  private static void assertSource(JsonNode response, String expected) {
    boolean found = false;
    for (JsonNode source : response.path("sources")) {
      if (source.path("source").asText().endsWith(expected)) {
        found = true;
        break;
      }
    }
    assertTrue(found, "Expected response to cite source " + expected + ".");
  }

  static boolean isAbstention(String answer) {
    return answer.toLowerCase().matches("(?s).*(does not contain information|could not find|not (available|provided|given)"
        + "|not enough information|not provide enough information|don't know|cannot determine|could not verify).*");
  }

  private static void assertCompletedTool(JsonNode response, String expected) {
    assertTrue(hasStep(response, expected, "completed"), "Expected tool to complete: " + expected);
  }

  private static boolean hasStep(JsonNode response, String expectedTool, String expectedStatus) {
    for (JsonNode step : response.path("steps")) {
      if (expectedTool.equals(step.path("tool").asText())
          && expectedStatus.equals(step.path("status").asText())) return true;
    }
    return false;
  }

  private static boolean containsText(JsonNode array, String expected) {
    if (!array.isArray()) return false;
    for (JsonNode value : array) {
      if (value.asText().contains(expected)) return true;
    }
    return false;
  }

  enum ComparisonCheck {
    OK, NOT_SELECTED, ORIGINAL_MISSING, SKIPPED, MISSING_RESULT, WRONG_DOCUMENTS, WRONG_DIRECTIONAL_DIFF
  }

  static ComparisonCheck checkLeavePolicyComparison(JsonNode response) {
    JsonNode details = response.path("comparison");
    if (!details.isObject()) {
      for (JsonNode step : response.path("steps")) {
        if (!"document-compare".equals(step.path("tool").asText())) continue;
        if ("not-needed".equals(step.path("status").asText())) return ComparisonCheck.NOT_SELECTED;
        if ("skipped".equals(step.path("status").asText())) {
          if ("Skipped because the original file of a selected document is not stored."
              .equals(step.path("detail").asText())) return ComparisonCheck.ORIGINAL_MISSING;
          return ComparisonCheck.SKIPPED;
        }
      }
      return ComparisonCheck.MISSING_RESULT;
    }
    String first = details.path("firstFilename").asText();
    String second = details.path("secondFilename").asText();
    boolean chronological = first.equals("leave-policy-2025.txt") && second.equals("leave-policy-2026.txt");
    boolean reversed = first.equals("leave-policy-2026.txt") && second.equals("leave-policy-2025.txt");
    if (!chronological && !reversed) return ComparisonCheck.WRONG_DOCUMENTS;
    String removed = chronological ? "10 calendar days" : "5 calendar days";
    String added = chronological ? "5 calendar days" : "10 calendar days";
    return containsText(details.path("removedParagraphs"), removed)
        && containsText(details.path("addedParagraphs"), added)
        && !containsText(details.path("removedParagraphs"), added)
        && !containsText(details.path("addedParagraphs"), removed)
        ? ComparisonCheck.OK : ComparisonCheck.WRONG_DIRECTIONAL_DIFF;
  }

  private record ExpectedAnswer(String question, String source, java.util.function.Predicate<String> answer) {}
}
