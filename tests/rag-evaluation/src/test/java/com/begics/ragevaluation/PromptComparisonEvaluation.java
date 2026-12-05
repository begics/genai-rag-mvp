package com.begics.ragevaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class PromptComparisonEvaluation {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int MAX_REQUESTS = 800;
  private final RagEvaluationSession session;
  private final List<Map<String, Object>> records = new ArrayList<>();
  private int requests;

  record PromptVersions(String active, String activeInstruction, String candidate, String candidateInstruction) {}

  PromptComparisonEvaluation(RagEvaluationSession session) {
    this.session = session;
  }

  void run(String candidateVersion) throws IOException {
    AbstentionEvaluation.Corpus corpus = AbstentionEvaluation.corpus();
    AbstentionEvaluation.validateCorpus(corpus);
    BigDecimal maxCost = AbstentionEvaluation.goldenBudget(System.getenv());
    Instant startedAt = Instant.now();
    String phase = "configuration";
    String sourceWorkspaceId = "";
    String evaluationWorkspace = session.currentWorkspaceId();
    boolean complete = false;
    String project = "PROMPT-EVAL-" + UUID.randomUUID();
    Map<String, String> filenames = new LinkedHashMap<>();
    JsonNode lastUsage = JSON.createObjectNode().put("status", "not-collected");
    PromptVersions sourceVersions = null;
    PromptVersions versions = null;
    String answerModel = "";
    Map<String, Object> lastAttempt = null;
    Throwable primaryFailure = null;
    try {
      if (!"preprod_test".equals(System.getenv("RAG_EVAL_TARGET"))) {
        throw new IllegalStateException("Prompt comparison requires explicit RAG_EVAL_TARGET=preprod_test");
      }
      lastUsage = session.currentUsageReport();
      requireBudget(lastUsage, maxCost);
      sourceWorkspaceId = workspaceSetting();
      sourceVersions = resolvePromptVersions(
          session.api("GET", "/api/self-improvement/prompts", sourceWorkspaceId, null, null), candidateVersion);
      phase = "prompt-copy";
      JsonNode existing = session.api("GET", "/api/self-improvement/prompts", evaluationWorkspace, null, null);
      if (!existing.isArray() || !existing.isEmpty()) {
        throw new IllegalStateException("Disposable evaluation workspace already contains prompt versions");
      }
      session.api("POST", "/api/self-improvement/prompts/register", evaluationWorkspace,
          JSON.valueToTree(Map.of("version", sourceVersions.active(), "instruction", sourceVersions.activeInstruction())),
          null);
      session.api("POST", "/api/self-improvement/prompts", evaluationWorkspace,
          JSON.valueToTree(Map.of("version", sourceVersions.candidate(),
              "instruction", sourceVersions.candidateInstruction())), null);
      versions = resolvePromptVersions(
          session.api("GET", "/api/self-improvement/prompts", evaluationWorkspace, null, null), candidateVersion);
      JsonNode catalog = session.api("GET", "/api/models", null, null, null);
      answerModel = catalog.path("defaultChatModel").asText();
      if (answerModel.isBlank()) throw new IllegalStateException("Prompt comparison requires a default answer model");

      phase = "fixture-indexing";
      for (AbstentionEvaluation.Document document : AbstentionEvaluation.documents(project)) {
        lastUsage = checkBudget(maxCost);
        String filename = "prompt-comparison-" + document.id() + ".txt";
        filenames.put(document.id(), filename);
        session.uploadAndIndex(new RagEvaluationSession.Upload(
            filename, "text/plain", document.content().getBytes(StandardCharsets.UTF_8)));
      }

      List<AbstentionEvaluation.Scenario> scenarios = AbstentionEvaluation.scenarios(project, "ABSENT");
      for (int index = 0; index < scenarios.size(); index++) {
        AbstentionEvaluation.Scenario scenario = scenarios.get(index);
        List<Map.Entry<String, String>> order = index % 2 == 0
            ? List.of(Map.entry("active", versions.active()), Map.entry("candidate", versions.candidate()))
            : List.of(Map.entry("candidate", versions.candidate()), Map.entry("active", versions.active()));
        for (Map.Entry<String, String> prompt : order) {
          phase = "answer-evaluation";
          JsonNode usageBefore = checkBudget(maxCost);
          if (++requests > MAX_REQUESTS) throw new IllegalStateException("Prompt comparison request ceiling exceeded");
          lastAttempt = Map.of("scenarioId", scenario.id(), "promptRole", prompt.getKey(),
              "promptVersion", prompt.getValue());
          var payload = JSON.createObjectNode().put("question", evaluationQuestion(scenario.question()))
              .put("chatModel", answerModel);
          if ("candidate".equals(prompt.getKey())) payload.put("promptVersion", prompt.getValue());
          JsonNode profile = session.profiledStream("/api/query/stream", payload);
          JsonNode answer = ModelComparisonEvaluation.streamResult(profile.path("text").asText());
          lastUsage = session.currentUsageReport();
          Map<String, Object> result = caseRecord(
              prompt.getKey(), prompt.getValue(), scenario, profile, answer, filenames, answerModel);
          result.put("usage", usageDelta(usageBefore, lastUsage));
          records.add(result);
          lastAttempt = null;
          requireBudget(lastUsage, maxCost);
        }
      }
      phase = "final-budget-check";
      lastUsage = session.currentUsageReport();
      requireBudget(lastUsage, maxCost);
      complete = records.size() == scenarios.size() * 2;
      phase = "completed";
    } catch (RuntimeException | Error failure) {
      primaryFailure = failure;
      throw failure;
    } finally {
      RuntimeException accountingFailure = null;
      boolean accountingRefreshed = false;
      String usageScope = "final-refreshed";
      try {
        lastUsage = session.currentUsageReport();
        accountingRefreshed = true;
        requireBudget(lastUsage, maxCost);
      } catch (RuntimeException failure) {
        accountingFailure = failure;
        usageScope = accountingRefreshed ? "final-refreshed-budget-or-usage-rejected"
            : "last-successfully-read-final-accounting-failed";
        if (primaryFailure != null) primaryFailure.addSuppressed(failure);
      }
      var report = new LinkedHashMap<String, Object>();
      report.put("schemaVersion", 1);
      report.put("complete", complete);
      report.put("passed", reportPassed(complete, primaryFailure, accountingFailure, records,
          corpus.cases().size() * 2, lastUsage, accountingFailure == null));
      report.put("datasetVersion", corpus.version());
      report.put("datasetSha256", AbstentionEvaluation.datasetDigest(corpus));
      report.put("codeRevision", System.getenv().getOrDefault("RAG_EVAL_CODE_REVISION", "UNSPECIFIED"));
      report.put("workingTreeState", System.getenv().getOrDefault("RAG_EVAL_WORKTREE_STATE", "UNSPECIFIED"));
      report.put("startedAt", startedAt.toString());
      report.put("finishedAt", Instant.now().toString());
      report.put("phase", phase);
      report.put("failureType", primaryFailure == null ? "" : primaryFailure.getClass().getSimpleName());
      report.put("accountingFailureType", accountingFailure == null ? "" : accountingFailure.getClass().getSimpleName());
      report.put("lastAttempt", lastAttempt == null ? Map.of() : lastAttempt);
      report.put("sourceWorkspaceId", sourceWorkspaceId);
      report.put("evaluationWorkspaceId", evaluationWorkspace);
      report.put("activePromptVersion", versions != null ? versions.active()
          : sourceVersions == null ? "" : sourceVersions.active());
      report.put("candidatePromptVersion", versions != null ? versions.candidate()
          : sourceVersions == null ? candidateVersion : sourceVersions.candidate());
      report.put("answerModel", answerModel);
      report.put("expectedRequests", corpus.cases().size() * 2);
      report.put("attemptedRequests", requests);
      report.put("completedRequests", records.size());
      report.put("maxEstimatedChf", maxCost);
      report.put("latencyPercentileMethod", "nearest-rank");
      report.put("records", records);
      report.put("usage", lastUsage);
      report.put("usageSnapshotScope", usageScope);
      report.put("cost", AbstentionEvaluation.costSummary(lastUsage, accountingFailure == null));
      report.put("promptSummaries", promptSummaries(records));
      Path output = Path.of(System.getProperty("rag.evaluation.output-directory", "tests/results"))
          .resolve("prompt-comparison-" + UUID.randomUUID() + ".json");
      try {
        Files.createDirectories(output.getParent());
        JSON.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), report);
        System.out.println("Prompt comparison report: " + output);
      } catch (IOException reportingFailure) {
        if (primaryFailure != null) primaryFailure.addSuppressed(reportingFailure);
        else throw reportingFailure;
      }
      if (primaryFailure == null && accountingFailure != null) throw accountingFailure;
    }
    long failures = records.stream().filter(record -> !Boolean.TRUE.equals(record.get("correct"))).count();
    if (failures > 0) throw new AssertionError(failures + " prompt comparison cases failed; inspect report");
  }

  static PromptVersions resolvePromptVersions(JsonNode versions, String candidateVersion) {
    if (candidateVersion == null || candidateVersion.isBlank()) {
      throw new IllegalArgumentException("Set RAG_EVAL_PROMPT_VERSION to a stored challenger version");
    }
    String active = null;
    String activeInstruction = null;
    String candidateStatus = null;
    String candidateInstruction = null;
    for (JsonNode version : versions) {
      String status = version.path("status").asText();
      String id = version.path("version").asText();
      if ("ACTIVE".equals(status)) {
        if (active != null) throw new IllegalStateException("Workspace must have exactly one active prompt version");
        active = id;
        activeInstruction = version.path("instruction").asText();
      }
      if (candidateVersion.equals(id)) {
        candidateStatus = status;
        candidateInstruction = version.path("instruction").asText();
      }
    }
    if (active == null) throw new IllegalStateException("Workspace has no active prompt version");
    if (candidateStatus == null) throw new IllegalArgumentException("Selected prompt version is not stored in workspace");
    if (!"CHALLENGER".equals(candidateStatus) || candidateVersion.equals(active)) {
      throw new IllegalArgumentException("Selected prompt version must be a non-active challenger");
    }
    if (activeInstruction.isBlank() || candidateInstruction.isBlank()) {
      throw new IllegalStateException("Selected prompt versions must have non-empty instructions");
    }
    return new PromptVersions(active, activeInstruction, candidateVersion, candidateInstruction);
  }

  static Map<String, Object> caseRecord(String promptRole, String promptVersion,
      AbstentionEvaluation.Scenario scenario, JsonNode profile, JsonNode answer,
      Map<String, String> filenames, String answerModel) {
    AbstentionEvaluation.Verdict verdict = AbstentionEvaluation.grade(scenario, answer.path("answer").asText());
    boolean metadata = AbstentionEvaluation.hasModelProvenance(scenario, answer, answerModel);
    var citedFiles = new LinkedHashSet<String>();
    for (JsonNode source : answer.path("sources")) {
      for (Map.Entry<String, String> filename : filenames.entrySet()) {
        if (source.path("source").asText().endsWith(filename.getValue())) citedFiles.add(filename.getKey());
      }
    }
    boolean evidence = scenario.negative() || citedFiles.containsAll(scenario.evidence());
    Map<String, Object> record = new LinkedHashMap<>();
    record.put("scenario", scenario);
    record.put("promptRole", promptRole);
    record.put("promptVersion", promptVersion);
    record.put("requestedModel", answerModel);
    boolean elapsedValid = validMillis(profile.path("elapsedMillis"));
    boolean draftValid = validMillis(profile.path("firstDraftMillis"));
    String invocation = !answer.path("executionMetadata").isObject() ? "no-generation"
        : answer.path("executionMetadata").path("answerCacheHit").asBoolean() ? "cached" : "generated";
    boolean timing = elapsedValid && (!"generated".equals(invocation) || draftValid);
    record.put("correct", verdict.correct() && metadata && evidence && timing);
    record.put("reason", !metadata ? "wrong-model-provenance" : !evidence ? "missing-source"
        : !timing ? "missing-latency" : verdict.reason());
    record.put("evidencePassed", evidence);
    record.put("timingPassed", timing);
    record.put("citedGoldenDocuments", citedFiles);
    record.put("positiveDiagnosis", AbstentionEvaluation.diagnose(scenario, answer.path("answer").asText()));
    record.put("answer", answer);
    record.put("elapsedMillis", profile.path("elapsedMillis"));
    record.put("firstDraftMillis", profile.path("firstDraftMillis"));
    record.put("invocation", invocation);
    return record;
  }

  static Map<String, Object> usageDelta(JsonNode before, JsonNode after) {
    JsonNode beforeCost = AbstentionEvaluation.costSummary(before, true);
    JsonNode afterCost = AbstentionEvaluation.costSummary(after, true);
    var result = new LinkedHashMap<String, Object>();
    boolean known = "KNOWN".equals(beforeCost.path("accountingStatus").asText())
        && "KNOWN".equals(afterCost.path("accountingStatus").asText());
    for (String field : List.of("calls", "failed", "unknownUsage", "unknownCost", "unknownRetries",
        "unknownHttpClientInvocations", "inFlight")) {
      JsonNode start = before.path("totals").path(field);
      JsonNode end = after.path("totals").path(field);
      if (!start.isIntegralNumber() || !end.isIntegralNumber() || end.asLong() < start.asLong()) {
        known = false;
      } else {
        result.put(field, end.asLong() - start.asLong());
      }
    }
    boolean tokenUsageComplete = true;
    for (String field : List.of("inputTokens", "outputTokens", "httpClientInvocations")) {
      JsonNode start = before.path("totals").path(field);
      JsonNode end = after.path("totals").path(field);
      if (start.isIntegralNumber() && end.isIntegralNumber() && end.asLong() >= start.asLong()) {
        result.put(field, end.asLong() - start.asLong());
      } else {
        result.put(field, null);
        tokenUsageComplete = false;
      }
    }
    JsonNode startCost = beforeCost.path("estimatedChf");
    JsonNode endCost = afterCost.path("estimatedChf");
    if (startCost.isNumber() && endCost.isNumber()
        && endCost.decimalValue().compareTo(startCost.decimalValue()) >= 0) {
      result.put("estimatedChf", endCost.decimalValue().subtract(startCost.decimalValue()));
    } else {
      known = false;
    }
    result.put("accountingStatus", known ? "KNOWN" : "UNRESOLVED");
    result.put("tokenUsageComplete", tokenUsageComplete);
    return result;
  }

  static Map<String, Object> promptSummaries(List<Map<String, Object>> records) {
    Map<String, Object> summaries = new LinkedHashMap<>();
    for (String role : List.of("active", "candidate")) {
      List<Map<String, Object>> rows = records.stream()
          .filter(record -> role.equals(record.get("promptRole"))).toList();
      long passed = rows.stream().filter(record -> Boolean.TRUE.equals(record.get("correct"))).count();
      BigDecimal estimatedChf = BigDecimal.ZERO;
      long providerCalls = 0;
      long unresolvedCosts = 0;
      List<Double> elapsed = new ArrayList<>();
      List<Double> firstDraft = new ArrayList<>();
      for (Map<String, Object> row : rows) {
        if (row.get("elapsedMillis") instanceof JsonNode value && validMillis(value)) elapsed.add(value.asDouble());
        if (row.get("firstDraftMillis") instanceof JsonNode value && validMillis(value)) firstDraft.add(value.asDouble());
        if (row.get("usage") instanceof Map<?, ?> usage) {
          if ("KNOWN".equals(usage.get("accountingStatus")) && usage.get("estimatedChf") instanceof BigDecimal cost) {
            estimatedChf = estimatedChf.add(cost);
            providerCalls += ((Number) usage.get("calls")).longValue();
          } else {
            unresolvedCosts++;
          }
        } else {
          unresolvedCosts++;
        }
      }
      var summary = new LinkedHashMap<String, Object>();
      summary.put("passed", passed);
      summary.put("total", rows.size());
      summary.put("passRate", rows.isEmpty() ? null : (double) passed / rows.size());
      summary.put("elapsedLatencyMillis", latencySummary(elapsed, rows.size()));
      summary.put("firstDraftLatencyMillis", latencySummary(firstDraft, rows.size()));
      summary.put("queryEstimatedChf", unresolvedCosts == 0 ? estimatedChf : null);
      summary.put("queryCostAccountingStatus", unresolvedCosts == 0 ? "KNOWN" : "UNRESOLVED");
      summary.put("queryProviderCalls", providerCalls);
      summary.put("unresolvedCaseCosts", unresolvedCosts);
      summaries.put(role, summary);
    }
    return summaries;
  }

  static boolean reportPassed(boolean complete, Throwable primaryFailure, RuntimeException accountingFailure,
      List<Map<String, Object>> records, int expectedCases, JsonNode usage, boolean usageRefreshed) {
    return complete && primaryFailure == null && accountingFailure == null
        && records.size() == expectedCases
        && records.stream().allMatch(record -> Boolean.TRUE.equals(record.get("correct")))
        && "KNOWN".equals(AbstentionEvaluation.costSummary(usage, usageRefreshed)
            .path("accountingStatus").asText());
  }

  static Map<String, Object> latencySummary(List<Double> samples, int expectedSamples) {
    List<Double> sorted = samples.stream().filter(Double::isFinite).filter(value -> value >= 0).sorted().toList();
    var summary = new LinkedHashMap<String, Object>();
    summary.put("sampleCount", sorted.size());
    summary.put("missingSampleCount", Math.max(0, expectedSamples - sorted.size()));
    summary.put("p50Millis", percentile(sorted, 0.50, 1));
    summary.put("p95Millis", percentile(sorted, 0.95, 20));
    summary.put("p99Millis", percentile(sorted, 0.99, 100));
    return summary;
  }

  private static Double percentile(List<Double> sorted, double percentile, int minimumSamples) {
    if (sorted.size() < minimumSamples) return null;
    return sorted.get((int) Math.ceil(sorted.size() * percentile) - 1);
  }

  private static boolean validMillis(JsonNode value) {
    return value.isNumber() && Double.isFinite(value.asDouble()) && value.asDouble() >= 0;
  }

  private JsonNode checkBudget(BigDecimal maxCost) {
    JsonNode usage = session.currentUsageReport();
    requireBudget(usage, maxCost);
    return usage;
  }

  private static void requireBudget(JsonNode usage, BigDecimal maxCost) {
    ModelComparisonEvaluation.requireKnownBudget(usage, maxCost);
  }

  private static String workspaceSetting() {
    String configured = System.getProperty("rag.evaluation.prompt-source-workspace");
    if (configured == null || configured.isBlank()) configured = System.getenv("RAG_EVAL_PROMPT_SOURCE_WORKSPACE_ID");
    try {
      return UUID.fromString(configured).toString();
    } catch (RuntimeException invalidWorkspace) {
      throw new IllegalArgumentException("Set RAG_EVAL_PROMPT_SOURCE_WORKSPACE_ID to a valid source workspace UUID",
          invalidWorkspace);
    }
  }

  private static String evaluationQuestion(String question) {
    return question + "\nUse only indexed evidence. If the requested fact is missing, conflicting, unapproved, "
        + "or requires an unsupported inference, reply exactly: " + AbstentionEvaluation.UNKNOWN
        + "\nOtherwise return only the requested values, separated by '; ' in the order asked. "
        + "Do not add explanations, labels, full sentences, trailing punctuation or additional claims.";
  }
}