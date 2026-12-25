package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class RagEvaluationSupportTest {
  private static final ObjectMapper JSON = new ObjectMapper();

  @TempDir Path temporaryDirectory;

  @Test
  void signsInWithTheAdministratorsOwnPasswordWhenOneIsSet() {
    var separate = new java.util.HashMap<>(Map.of(
        "KEYCLOAK_ADMIN_PASSWORD", "master", "KEYCLOAK_REALM_ADMIN_PASSWORD", "own"));
    assertEquals("own", RagEvaluationSession.withRealmAdminPassword(separate).get("KEYCLOAK_ADMIN_PASSWORD"));
    var shared = new java.util.HashMap<>(Map.of(
        "KEYCLOAK_ADMIN_PASSWORD", "master", "KEYCLOAK_REALM_ADMIN_PASSWORD", " "));
    assertEquals("master", RagEvaluationSession.withRealmAdminPassword(shared).get("KEYCLOAK_ADMIN_PASSWORD"));
  }

  @Test
  void evaluationCatalogRequiresKnownCostCategoriesAndSeparatesProviderContracts() {
    assertEquals(EvaluationSuites.Cost.PAID, EvaluationSuites.require("rag-live").cost());
    assertEquals(EvaluationSuites.Cost.PAID, EvaluationSuites.require("browser-live").cost());
    assertEquals(EvaluationSuites.Cost.NO_INFERENCE, EvaluationSuites.require("test-users").cost());
    assertEquals(EvaluationSuites.Cost.NO_INFERENCE, EvaluationSuites.require("github-login").cost());
    assertEquals(EvaluationSuites.Provider.INFOMANIAK, EvaluationSuites.require("test-users").provider());
    assertThrows(IllegalStateException.class,
        () -> EvaluationSuites.parseEntry("unknown-cost RAG INFOMANIAK FREE"));
    assertThrows(IllegalStateException.class,
        () -> EvaluationSuites.parseEntry("missing-cost RAG INFOMANIAK"));
    assertThrows(IllegalArgumentException.class, () -> EvaluationSuites.require(" rag-live "));
  }

  @Test
  void evaluationEnvironmentFileIsRestrictedToNamedEnvironments() {
    assertEquals(".env.dev_test_2",
        RagEvaluationSession.validateEvaluationEnvFile(".env.dev_test_2"));
    assertEquals(".env.integration_test",
        RagEvaluationSession.validateEvaluationEnvFile(".env.integration_test"));
    assertThrows(IllegalArgumentException.class,
        () -> RagEvaluationSession.validateEvaluationEnvFile(".env"));
    assertThrows(IllegalArgumentException.class,
        () -> RagEvaluationSession.validateEvaluationEnvFile("../.env.integration_test"));
  }

  @Test
  void paidEvaluationRequiresExplicitConsentButLoginOnlySuitesDoNot() {
    var paid = EvaluationSuites.require("rag-live");
    assertThrows(IllegalStateException.class, () -> EvaluationSuites.requireConsent(paid, null));
    assertThrows(IllegalStateException.class, () -> EvaluationSuites.requireConsent(paid, "yes"));
    assertDoesNotThrow(() -> EvaluationSuites.requireConsent(paid, "YES"));
    assertDoesNotThrow(() -> EvaluationSuites.requireConsent(EvaluationSuites.require("test-users"), null));
    assertDoesNotThrow(() -> EvaluationSuites.requireConsent(EvaluationSuites.require("github-login"), null));
  }

  @Test
  void pairedComparisonStopsForUnknownCostsUnfinishedWorkAndOversizedFixtures() throws IOException {
    var valid = JSON.readTree("""
        {"totals":{"calls":1,"unknownUsage":0,"unknownCost":0,"inFlight":0,"estimatedChf":0.001},
         "unfinishedJobs":0}
        """);
    ModelComparisonEvaluation.requireKnownBudget(valid);
    for (String field : List.of("unknownUsage", "unknownCost", "inFlight")) {
      var invalid = valid.deepCopy();
      ((com.fasterxml.jackson.databind.node.ObjectNode) invalid.path("totals")).put(field, 1);
      assertThrows(IllegalStateException.class, () -> ModelComparisonEvaluation.requireKnownBudget(invalid));
    }
    assertThrows(IllegalStateException.class, () -> ModelComparisonEvaluation.requireKnownBudget(JSON.createObjectNode()));
    ((com.fasterxml.jackson.databind.node.ObjectNode) valid.path("totals")).put("estimatedChf", 0.05);
    assertThrows(IllegalStateException.class, () -> ModelComparisonEvaluation.requireKnownBudget(valid));
    assertThrows(IllegalArgumentException.class, () -> ModelComparisonEvaluation.requireBoundedFixture("x".repeat(2001)));
    ModelComparisonEvaluation.requireBoundedFixture("Synthetic data only.");
  }

  @Test
  void pairedComparisonChecksEffectiveModelsAndCacheHits() throws IOException {
    var answer = JSON.readTree("""
        {"executionMetadata":{"answerModelId":"answer","groundingModelId":"grounding",
         "plannerModelId":null,"answerCacheHit":true}}
        """);
    ModelComparisonEvaluation.requireExecution(answer, "answer", null, true);
    assertThrows(AssertionError.class,
        () -> ModelComparisonEvaluation.requireExecution(answer, "another", null, true));
    assertThrows(AssertionError.class,
        () -> ModelComparisonEvaluation.requireExecution(answer, "answer", null, false));
    assertThrows(AssertionError.class,
        () -> ModelComparisonEvaluation.requireExecution(answer, "answer", "planner", null));
  }

  @Test
  void pairedComparisonMeasuresOnlyFinalResultsAndRejectsBrokenStreams() {
    assertEquals("verified", ModelComparisonEvaluation.streamResult(
        "event: draft\ndata: {\"text\":\"unverified\"}\n\n"
            + "event: result\ndata: {\"answer\":\"verified\"}\n\n").path("answer").asText());
    assertThrows(IllegalStateException.class, () -> ModelComparisonEvaluation.streamResult(
        "event: draft\ndata: {\"text\":\"unverified\"}\n\n"));
    assertThrows(IllegalStateException.class, () -> ModelComparisonEvaluation.streamResult(
        "event: error\ndata: {\"message\":\"failed\"}\n\n"));
    assertThrows(IllegalStateException.class, () -> ModelComparisonEvaluation.streamResult(
        "event: result\ndata: {}\n\nevent: result\ndata: {}\n\n"));
  }

  @Test
  void checksAllJobStatesBeforeAllowingEvaluationCleanup() throws IOException {
    String id = UUID.randomUUID().toString();
    for (String status : List.of("COMPLETED", "FAILED", "DEAD_LETTER", "REJECTED", "CANCELLED")) {
      assertTrue(RagEvaluationSession.allJobsTerminal(JSON.readTree(
          "[{\"id\":\"" + id + "\",\"status\":\"" + status + "\"}]")));
    }
    for (String status : List.of("PROCESSING", "QUEUED", "RETRY_WAIT", "AWAITING_APPROVAL", "unknown", "")) {
      assertFalse(RagEvaluationSession.allJobsTerminal(JSON.readTree(
          "[{\"id\":\"" + id + "\",\"status\":\"" + status + "\"}]")));
    }
    assertFalse(RagEvaluationSession.allJobsTerminal(JSON.readTree("[{\"status\":\"COMPLETED\"}]")));
    assertFalse(RagEvaluationSession.allJobsTerminal(JSON.readTree("{}")));
    var jobs = JSON.createArrayNode();
    for (int i = 0; i < 20; i++) jobs.addObject().put("id", id).put("status", "COMPLETED");
    // A full page may hide older jobs: without a record of created jobs the state is unknown.
    assertFalse(RagEvaluationSession.allJobsTerminal(
        RagEvaluationSession.jobsForCleanup(jobs, List.of(id), ignored -> jobs.get(0))));
    var created = new java.util.ArrayList<String>();
    for (int i = 0; i < 25; i++) created.add(UUID.randomUUID().toString());
    java.util.function.Function<String, com.fasterxml.jackson.databind.JsonNode> completed =
        job -> JSON.createObjectNode().put("id", job).put("status", "COMPLETED");
    var checked = RagEvaluationSession.jobsForCleanup(jobs, created, completed);
    assertEquals(25, checked.size());
    assertTrue(RagEvaluationSession.allJobsTerminal(checked));
    assertFalse(RagEvaluationSession.allJobsTerminal(RagEvaluationSession.jobsForCleanup(jobs, created,
        job -> JSON.createObjectNode().put("id", job)
            .put("status", job.equals(created.getFirst()) ? "PROCESSING" : "COMPLETED"))));
    var few = JSON.createArrayNode();
    few.addObject().put("id", id).put("status", "COMPLETED");
    assertTrue(few == RagEvaluationSession.jobsForCleanup(few, List.of(), completed));
  }

  @Test
  void reportsUsageOnlyForAdministrators() throws IOException {
    assertTrue(RagEvaluationSession.holdsAdminRole(
        JSON.readTree("{\"authorities\":[\"ROLE_USER\",\"ROLE_ADMIN\"]}")));
    assertFalse(RagEvaluationSession.holdsAdminRole(JSON.readTree("{\"authorities\":[\"ROLE_USER\"]}")));
    assertFalse(RagEvaluationSession.holdsAdminRole(JSON.readTree("{}")));
  }

  @Test
  void repeatsOnlyRequestsThatCannotHaveTakenEffect() {
    assertTrue(RagEvaluationSession.retryable("POST", 429));
    assertTrue(RagEvaluationSession.retryable("GET", 503));
    for (int status : List.of(502, 503, 504)) {
      assertFalse(RagEvaluationSession.retryable("POST", status));
      assertFalse(RagEvaluationSession.retryable("DELETE", status));
    }
    assertFalse(RagEvaluationSession.retryable("GET", 500));
  }

  @Test
  void cleansOnlyConfirmedTerminalWorkspacesEvenWhenUsageReportingFails() {
    var cleaned = new java.util.concurrent.atomic.AtomicBoolean();
    var failure = new IllegalStateException("report failed");
    assertEquals(failure, assertThrows(IllegalStateException.class,
        () -> RagEvaluationSession.finishUsageAndWorkspace(
            () -> { throw failure; }, JSON::createArrayNode, () -> cleaned.set(true), "workspace")));
    assertTrue(cleaned.get());

    cleaned.set(false);
    var jobs = JSON.createArrayNode();
    jobs.addObject().put("id", UUID.randomUUID().toString()).put("status", "PROCESSING");
    assertEquals(failure, assertThrows(IllegalStateException.class,
        () -> RagEvaluationSession.finishUsageAndWorkspace(
            () -> { throw failure; }, () -> jobs, () -> cleaned.set(true), "workspace")));
    assertFalse(cleaned.get());
  }

  @Test
  void preservesReportingFailureWhenJobInspectionFails() {
    var failure = new IllegalStateException("report failed");
    var inspectionFailure = new IllegalStateException("inspection failed");
    var cleaned = new java.util.concurrent.atomic.AtomicBoolean();
    assertEquals(failure, assertThrows(IllegalStateException.class,
        () -> RagEvaluationSession.finishUsageAndWorkspace(
            () -> { throw failure; }, () -> { throw inspectionFailure; }, () -> cleaned.set(true), "workspace")));
    assertEquals(inspectionFailure, failure.getSuppressed()[0]);
    assertFalse(cleaned.get());
  }

  @Test
  void loadsManifestedHsluCorpusAndOneQuestionPerFile() throws IOException {
    Path corpus = RagEvaluationSession.findRepositoryRoot(Path.of(System.getProperty("user.dir")))
        .resolve("tests/evaluation-documents/hslu");
    var files = EvaluationCorpus.loadCorpus(corpus);
    Set<String> names = files.stream()
        .map(RagEvaluationSession.Upload::filename)
        .collect(Collectors.toSet());
    var questions = EvaluationCorpus.readQuestionFile(corpus.resolve("ragas-questions.json"), names);

    assertEquals(5, files.size());
    assertEquals(names.size(), questions.size());
    assertEquals(names, questions.stream()
        .map(question -> question.path("source").asText())
        .collect(Collectors.toSet()));
    assertTrue(files.stream().allMatch(file -> file.content().length > 0));
  }

  @Test
  void loadsSyntheticErrorCasesSeparately() throws IOException {
    Path corpus = RagEvaluationSession.findRepositoryRoot(Path.of(System.getProperty("user.dir")))
        .resolve("tests/evaluation-documents/rag-error-cases");
    var files = EvaluationCorpus.loadCorpus(corpus);
    Set<String> names = files.stream()
        .map(RagEvaluationSession.Upload::filename)
        .collect(Collectors.toSet());
    var questions = EvaluationCorpus.readQuestionFile(corpus.resolve("ragas-questions.json"), names);

    assertEquals(4, files.size());
    assertEquals(names, questions.stream()
        .map(question -> question.path("source").asText())
        .collect(Collectors.toSet()));
  }

  @Test
  void rejectsTraversalAndSymlinkedCorpusFiles() throws IOException {
    Path corpus = Files.createDirectory(temporaryDirectory.resolve("corpus"));
    Path outside = Files.writeString(temporaryDirectory.resolve("outside.md"), "synthetic");
    Files.createSymbolicLink(corpus.resolve("outside.md"), outside);
    Files.writeString(corpus.resolve("manifest.json"), "{\"files\":[\"outside.md\"]}");

    assertThrows(AssertionError.class, () -> EvaluationCorpus.loadCorpus(corpus));
  }

  @ParameterizedTest(name = "rejects corpus manifest case: {0}")
  @MethodSource("invalidCorpusManifests")
  void rejectsInvalidCorpusManifests(String description, String manifestJson) throws IOException {
    Path corpus = Files.createDirectory(temporaryDirectory.resolve(UUID.randomUUID().toString()));
    Files.writeString(corpus.resolve("manifest.json"), manifestJson);

    assertThrows(AssertionError.class, () -> EvaluationCorpus.loadCorpus(corpus), description);
  }

  static Stream<Arguments> invalidCorpusManifests() {
    return Stream.of(
        Arguments.of("missing files property", "{}"),
        Arguments.of("files is not an array", "{\"files\":\"report.md\"}"),
        Arguments.of("empty file list", "{\"files\":[]}"),
        Arguments.of("path traversal", "{\"files\":[\"../outside.md\"]}"),
        Arguments.of("absolute path", "{\"files\":[\"/tmp/outside.md\"]}"),
        Arguments.of("nested path", "{\"files\":[\"nested/report.md\"]}"),
        Arguments.of("hidden basename", "{\"files\":[\".report.md\"]}"));
  }

  @Test
  void rejectsDuplicateCorpusManifestEntries() throws IOException {
    Path corpus = Files.createDirectory(temporaryDirectory.resolve("duplicate-file"));
    Files.writeString(corpus.resolve("report.md"), "synthetic");
    Files.writeString(corpus.resolve("manifest.json"), "{\"files\":[\"report.md\",\"report.md\"]}");

    assertThrows(AssertionError.class, () -> EvaluationCorpus.loadCorpus(corpus));
  }

  @Test
  void rejectsCorpusManifestWithTooManyFiles() throws IOException {
    Path corpus = Files.createDirectory(temporaryDirectory.resolve("too-many-files"));
    String files = IntStream.range(0, 13)
        .mapToObj(index -> "\"file-" + index + ".md\"")
        .collect(Collectors.joining(","));
    Files.writeString(corpus.resolve("manifest.json"), "{\"files\":[" + files + "]}");

    assertThrows(AssertionError.class, () -> EvaluationCorpus.loadCorpus(corpus));
  }

  @Test
  void rejectsMissingAndEmptyCorpusFiles() throws IOException {
    Path missingCorpus = Files.createDirectory(temporaryDirectory.resolve("missing-file"));
    Files.writeString(missingCorpus.resolve("manifest.json"), "{\"files\":[\"missing.md\"]}");
    assertThrows(IOException.class, () -> EvaluationCorpus.loadCorpus(missingCorpus));

    Path emptyCorpus = Files.createDirectory(temporaryDirectory.resolve("empty-file"));
    Files.writeString(emptyCorpus.resolve("empty.md"), "");
    Files.writeString(emptyCorpus.resolve("manifest.json"), "{\"files\":[\"empty.md\"]}");
    assertThrows(AssertionError.class, () -> EvaluationCorpus.loadCorpus(emptyCorpus));
  }

  @Test
  void mapsEverySupportedCorpusExtensionToItsContentType() throws IOException {
    Path corpus = Files.createDirectory(temporaryDirectory.resolve("supported-types"));
    List<String> filenames = List.of("guide.md", "data.csv", "scan.pdf", "image.png");
    for (String filename : filenames) {
      Files.write(corpus.resolve(filename), new byte[] {1, 2, 3});
    }
    Files.writeString(corpus.resolve("manifest.json"),
        JSON.writeValueAsString(Map.of("files", filenames)));

    Map<String, String> contentTypes = EvaluationCorpus.loadCorpus(corpus).stream()
        .collect(Collectors.toMap(RagEvaluationSession.Upload::filename,
            RagEvaluationSession.Upload::contentType));
    assertEquals(Map.of(
        "guide.md", "text/markdown",
        "data.csv", "text/csv",
        "scan.pdf", "application/pdf",
        "image.png", "image/png"), contentTypes);
  }

  @Test
  void rejectsUnsupportedCorpusExtensions() throws IOException {
    Path corpus = Files.createDirectory(temporaryDirectory.resolve("unsupported-type"));
    Files.writeString(corpus.resolve("report.txt"), "synthetic");
    Files.writeString(corpus.resolve("manifest.json"), "{\"files\":[\"report.txt\"]}");

    assertThrows(IllegalArgumentException.class, () -> EvaluationCorpus.loadCorpus(corpus));
  }

  @Test
  void rejectsQuestionFilesThatRepeatOrInventCorpusSources() throws IOException {
    Path questions = temporaryDirectory.resolve("questions.json");
    Files.writeString(questions, """
        [
          {"user_input":"Question one","reference":"Answer one","source":"known.md"},
          {"user_input":"Question two","reference":"Answer two","source":"known.md"}
        ]
        """);

    assertThrows(AssertionError.class,
        () -> EvaluationCorpus.readQuestionFile(questions, Set.of("known.md", "other.md")));
  }

  @ParameterizedTest(name = "rejects question data case: {0}")
  @MethodSource("invalidQuestionFiles")
  void rejectsInvalidQuestionFileCases(String description, String questionJson) throws IOException {
    Path questions = temporaryDirectory.resolve(UUID.randomUUID() + ".json");
    Files.writeString(questions, questionJson);

    assertThrows(AssertionError.class,
        () -> EvaluationCorpus.readQuestionFile(questions, Set.of("known.md", "other.md")), description);
  }

  static Stream<Arguments> invalidQuestionFiles() {
    return Stream.of(
        Arguments.of("root must be an array", "{}"),
        Arguments.of("exactly one question per source", "[]"),
        Arguments.of("blank question", """
            [
              {"user_input":" ","reference":"Answer one","source":"known.md"},
              {"user_input":"Question two","reference":"Answer two","source":"other.md"}
            ]
            """),
        Arguments.of("non-text question", """
            [
              {"user_input":42,"reference":"Answer one","source":"known.md"},
              {"user_input":"Question two","reference":"Answer two","source":"other.md"}
            ]
            """),
        Arguments.of("blank reference", """
            [
              {"user_input":"Question one","reference":"","source":"known.md"},
              {"user_input":"Question two","reference":"Answer two","source":"other.md"}
            ]
            """),
        Arguments.of("missing reference", """
            [
              {"user_input":"Question one","source":"known.md"},
              {"user_input":"Question two","reference":"Answer two","source":"other.md"}
            ]
            """),
        Arguments.of("unknown source", """
            [
              {"user_input":"Question one","reference":"Answer one","source":"unknown.md"},
              {"user_input":"Question two","reference":"Answer two","source":"other.md"}
            ]
            """),
        Arguments.of("duplicate source", """
            [
              {"user_input":"Question one","reference":"Answer one","source":"known.md"},
              {"user_input":"Question two","reference":"Answer two","source":"known.md"}
            ]
            """));
  }

  @Test
  void acceptsWellFormedQuestionsForEveryManifestedSource() throws IOException {
    Path questions = temporaryDirectory.resolve("valid-questions.json");
    Files.writeString(questions, """
        [
          {"user_input":"Question one","reference":"Answer one","source":"known.md"},
          {"user_input":"Question two","reference":"Answer two","source":"other.md"}
        ]
        """);

    assertEquals(2, EvaluationCorpus.readQuestionFile(questions, Set.of("known.md", "other.md")).size());
  }

  @Test
  void rejectsMalformedQuestionJson() throws IOException {
    Path questions = temporaryDirectory.resolve("malformed-questions.json");
    Files.writeString(questions, "[");

    assertThrows(IOException.class,
        () -> EvaluationCorpus.readQuestionFile(questions, Set.of("known.md")));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "https://example.com",
      "http://127.0.0.2:8080",
      "http://app.localhost.example.com",
      "https://evil.localhost",
      "ftp://app.localhost",
      "http://app.localhost/path",
      "http://app.localhost/?token=value",
      "http://app.localhost/#fragment",
      "http://user@app.localhost",
      "http://app.localhost@evil.com",
      "file:///etc/passwd"
  })
  void rejectsUrlsOutsideTheExactLoopbackAllowList(String url) {
    assertThrows(IllegalArgumentException.class, () -> RagEvaluationSession.assertLoopbackUrl(url));
  }

  @Test
  void evaluationUrlsAreRestrictedToLocalApplicationHosts() {
    RagEvaluationSession.assertLoopbackUrl("https://app.localhost");
    RagEvaluationSession.assertLoopbackUrl("https://app.localhost:8443");
    RagEvaluationSession.assertLoopbackUrl("http://127.0.0.1:8080");

    assertThrows(IllegalArgumentException.class,
        () -> RagEvaluationSession.assertLoopbackUrl("https://example.com"));
    assertThrows(IllegalArgumentException.class,
        () -> RagEvaluationSession.assertLoopbackUrl("http://app.localhost/path"));
    assertThrows(IllegalArgumentException.class,
        () -> RagEvaluationSession.assertLoopbackUrl("https://user@app.localhost"));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "http://localhost",
      "http://localhost:8080",
      "https://app.localhost",
      "https://app.localhost:8443",
      "http://127.0.0.1:8080"
  })
  void acceptsLocalEvaluationUrls(String url) {
    RagEvaluationSession.assertLoopbackUrl(url);
  }

  @ParameterizedTest(name = "accepts Infomaniak suite: {0}")
  @MethodSource("infomaniakSuites")
  void acceptsExpectedProviderRoutesForLiveSuites(String suite) {
    JsonNode pipeline = pipeline("Infomaniak AI", "OpenAI-compatible Embeddings API",
        "OpenAI-compatible Chat Completions API", "Cohere-compatible Rerank API", "");

    EvaluationAssertions.assertProvider(suite, pipeline);
  }

  @ParameterizedTest(name = "rejects incorrect provider for live suite: {0}")
  @MethodSource("infomaniakSuites")
  void rejectsIncorrectProviderRoutesForLiveSuites(String suite) {
    JsonNode pipeline = pipeline("Local Ollama", "Ollama embeddings API",
        "Ollama chat API", "Local llama.cpp reranking API", "Local Gemma planner");

    assertThrows(AssertionError.class, () -> EvaluationAssertions.assertProvider(suite, pipeline));
  }

  @Test
  void acceptsALocalAnswerModelOnlyWhenTheRunNamesIt() {
    var suite = EvaluationSuites.require("ablation-live");
    var local = (com.fasterxml.jackson.databind.node.ObjectNode) pipeline("Infomaniak AI",
        "OpenAI-compatible Embeddings API", "Local OpenAI-compatible Chat Completions API",
        "Cohere-compatible Rerank API", "");
    local.put("chatModel", "local-model");
    var hosted = pipeline("Infomaniak AI", "OpenAI-compatible Embeddings API",
        "OpenAI-compatible Chat Completions API", "Cohere-compatible Rerank API", "");

    EvaluationAssertions.assertProvider(suite, local, "local-model");
    assertThrows(AssertionError.class, () -> EvaluationAssertions.assertProvider(suite, local, "other-model"));
    assertThrows(AssertionError.class, () -> EvaluationAssertions.assertProvider(suite, local, null));
    assertThrows(AssertionError.class, () -> EvaluationAssertions.assertProvider(suite, hosted, "local-model"));
  }

  static Stream<String> infomaniakSuites() {
    return EvaluationSuites.all().values().stream()
        .filter(suite -> suite.provider() == EvaluationSuites.Provider.INFOMANIAK)
        .map(EvaluationSuites.Suite::name);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "The source does not contain information about that city.",
      "I could not find a matching record.",
      "That detail is not available in the source.",
      "The requested value was not provided.",
      "The source says the value was not given.",
      "There is not enough information to answer.",
      "I don't know based on the documents.",
      "I cannot determine that from the available sources.",
      "I could not verify the requested detail.",
      "The provided indexed sources do not provide information regarding the cost of a consultation.",
      "The provided text does not state how many drivers the fleet employs; it only lists 38 vans [1].",
      "Les sources indexées ne fournissent pas assez d'informations pour répondre à cette question.",
      "Le document n'indique pas l'adresse.",
      "Die Dokumente enthalten keine Angaben zum Hersteller.",
      "Der Hersteller ist in den Quellen nicht angegeben."
  })
  void recognizesCommonAbstentionPhrasings(String answer) {
    assertTrue(EvaluationAssertions.isAbstention(answer), answer);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "The observatory opened in 1988.",
      "The report lists April as the project start month.",
      "Calibration takes 17 days.",
      "Une consultation coûte 85 francs.",
      "Die Wartung findet jeden ersten Montag statt."
  })
  void doesNotClassifyDirectAnswersAsAbstentions(String answer) {
    assertFalse(EvaluationAssertions.isAbstention(answer), answer);
  }

  private static JsonNode pipeline(
      String provider, String embeddings, String chat, String reranker, String planner) {
    return pipeline(provider, embeddings, chat, reranker, planner, "");
  }

  private static JsonNode pipeline(
      String provider, String embeddings, String chat, String reranker, String planner, String metadata) {
    return JSON.valueToTree(Map.of(
        "provider", provider,
        "embeddingService", embeddings,
        "chatService", chat,
        "rerankService", reranker,
        "agentPlanner", planner,
        "metadata", metadata));
  }

  @Test
  void findsTheRepositoryRootWithoutAGitFolder(@TempDir Path directory) throws Exception {
    Files.writeString(directory.resolve("pom.xml"), "<project/>");
    Files.writeString(directory.resolve("mvnw"), "#!/bin/sh");
    Path module = Files.createDirectories(directory.resolve("tests/rag-evaluation"));
    Files.writeString(module.resolve("pom.xml"), "<project/>");

    assertEquals(directory.toRealPath(), RagEvaluationSession.findRepositoryRoot(module).toRealPath());
    assertThrows(IllegalStateException.class,
        () -> RagEvaluationSession.findRepositoryRoot(Files.createTempDirectory("no-root")));
  }

  @Test
  void busyAnswersAreAskedAgainWithLongerWaitsAndOtherAnswersAreNot() throws Exception {
    var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
    java.util.Deque<Integer> statuses = new java.util.ArrayDeque<>(List.of(503, 429, 200));
    List<Long> waits = new java.util.ArrayList<>();
    JsonNode result = RagEvaluationSession.retryWhileBusy(
        () -> mapper.createObjectNode().put("status", statuses.removeFirst()), 2, waits::add);
    assertEquals(200, result.path("status").asInt());
    assertEquals(List.of(30_000L, 60_000L), waits);

    waits.clear();
    statuses.addAll(List.of(503, 503, 503, 200));
    assertEquals(503, RagEvaluationSession.retryWhileBusy(
        () -> mapper.createObjectNode().put("status", statuses.removeFirst()), 2, waits::add).path("status").asInt());
    assertEquals(2, waits.size());

    waits.clear();
    statuses.clear();
    statuses.add(500);
    assertEquals(500, RagEvaluationSession.retryWhileBusy(
        () -> mapper.createObjectNode().put("status", statuses.removeFirst()), 2, waits::add).path("status").asInt());
    assertTrue(waits.isEmpty(), "an error that is not 'busy' is not retried");
  }
}
