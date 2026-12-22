package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Opt-in evaluation harness (P8, HSLU M3) that acts as an external MCP client against {@code /api/mcp}: it performs
 * the protocol handshake, lists tools, verifies workspace search and grounded answers on a synthetic subset, confirms
 * tool-level error reporting for invalid arguments, and writes a structured JSON report.
 */
final class McpEvaluation {
  private static final ObjectMapper JSON = new ObjectMapper();
  static final Path REPORT = Path.of("target", "mcp-evaluation-report.json");
  private static final String DATASET = "/golden/mcp-subset-v1.json";
  static final List<String> REQUIRED_TOOLS = List.of("search_workspace", "ask", "catalog_search");

  private McpEvaluation() {}

  record SearchOutcome(String id, boolean matchedExpectedSource, int hitCount, List<String> sources,
                       long latencyMillis) {}

  record QuestionOutcome(String id, boolean expectedAbstain, boolean actualAbstain, boolean correct,
                         boolean citedExpectedSource, List<String> sources, long latencyMillis) {}

  record SuiteResult(McpEvaluationClient.InitializeResult init, List<String> tools,
                       boolean invalidArgumentReportedAsToolError, List<SearchOutcome> searches,
                       List<QuestionOutcome> questions) {}

  static void run(RagEvaluationSession session) throws IOException {
    JsonNode dataset = loadDataset();
    for (JsonNode document : dataset.path("documents")) {
      session.indexText(document.path("source").asText(), document.path("content").asText());
    }
    McpEvaluationClient client = McpEvaluationClient.fromSession(session);
    SuiteResult result = evaluate(client, dataset, () -> session.pauseBetweenQuestions(1_000));

    ObjectNode report = report(result);
    Files.createDirectories(REPORT.getParent());
    Files.writeString(REPORT, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report));
    System.out.println("MCP evaluation report: " + REPORT.toAbsolutePath());
    System.out.println(report.path("summary").toPrettyString());

    assertPassed(result);
  }

  static SuiteResult evaluate(McpEvaluationClient client, JsonNode dataset, Runnable pauseBetweenQuestions)
      throws IOException {
    var init = client.initialize();
    client.ping();
    List<String> tools = client.listTools().stream().map(McpEvaluationClient.ToolDescriptor::name).toList();
    boolean invalidArgIsToolError = client.callTool("ask", Map.of()).isError();

    List<SearchOutcome> searches = new ArrayList<>();
    for (JsonNode item : dataset.path("searches")) {
      String expectedSource = item.path("expectedSource").asText("");
      long start = System.nanoTime();
      var hits = client.searchWorkspace(item.path("query").asText(), 5);
      long latencyMillis = (System.nanoTime() - start) / 1_000_000L;
      List<String> sources = hits.stream().map(McpEvaluationClient.SearchHit::source).toList();
      boolean matched = !expectedSource.isBlank()
          && sources.stream().anyMatch(source -> matchesSource(source, expectedSource));
      searches.add(new SearchOutcome(item.path("id").asText(), matched, hits.size(), sources, latencyMillis));
    }

    List<QuestionOutcome> questions = new ArrayList<>();
    for (JsonNode item : dataset.path("questions")) {
      if (pauseBetweenQuestions != null) pauseBetweenQuestions.run();
      boolean expectedAbstain = item.path("abstain").asBoolean(false);
      String expectedSource = item.path("expectedSource").asText("");
      List<String> required = new ArrayList<>();
      item.path("required").forEach(value -> required.add(value.asText()));
      long start = System.nanoTime();
      var answer = client.ask(item.path("question").asText());
      long latencyMillis = (System.nanoTime() - start) / 1_000_000L;
      boolean actualAbstain = EvaluationAssertions.isAbstention(answer.answer());
      List<String> sources = answer.sources().stream().map(McpEvaluationClient.AskSource::source).toList();
      boolean citedExpected = expectedAbstain
          || (!expectedSource.isBlank()
              && sources.stream().anyMatch(source -> matchesSource(source, expectedSource)));
      boolean correct = expectedAbstain
          ? actualAbstain
          : (!actualAbstain && containsAll(answer.answer(), required));
      questions.add(new QuestionOutcome(item.path("id").asText(), expectedAbstain, actualAbstain,
          correct, citedExpected, sources, latencyMillis));
    }

    return new SuiteResult(init, tools, invalidArgIsToolError, searches, questions);
  }

  static void assertPassed(SuiteResult result) {
    assertEquals(McpEvaluationClient.PROTOCOL_VERSION, result.init().protocolVersion(),
        "MCP server must negotiate protocol version " + McpEvaluationClient.PROTOCOL_VERSION);
    assertTrue(result.init().supportsTools(), "MCP server must advertise tools capability.");
    for (String required : REQUIRED_TOOLS) {
      assertTrue(result.tools().contains(required), "MCP tools/list must include " + required);
    }
    assertTrue(result.invalidArgumentReportedAsToolError(),
        "MCP tools/call with missing required argument must return isError=true.");
    for (SearchOutcome search : result.searches()) {
      assertTrue(search.matchedExpectedSource(),
          "MCP search_workspace case '" + search.id() + "' did not return expected source (got "
              + search.sources() + ").");
    }
    for (QuestionOutcome question : result.questions()) {
      assertEquals(question.expectedAbstain(), question.actualAbstain(),
          "MCP ask case '" + question.id() + "' returned wrong answer/abstain decision.");
      assertTrue(question.correct(),
          "MCP ask case '" + question.id() + "' did not contain expected answer content.");
      assertTrue(question.citedExpectedSource(),
          "MCP ask case '" + question.id() + "' did not cite expected source (got " + question.sources() + ").");
    }
  }

  static ObjectNode report(SuiteResult result) {
    ObjectNode report = JSON.createObjectNode();
    ObjectNode server = report.putObject("server");
    server.put("protocolVersion", result.init().protocolVersion());
    server.put("name", result.init().serverName());
    server.put("version", result.init().serverVersion());
    server.put("supportsTools", result.init().supportsTools());
    ArrayNode toolsNode = report.putArray("tools");
    result.tools().forEach(toolsNode::add);
    report.put("invalidArgumentReportedAsToolError", result.invalidArgumentReportedAsToolError());

    ArrayNode searchesNode = report.putArray("searches");
    result.searches().forEach(s -> searchesNode.add(JSON.valueToTree(s)));
    ArrayNode questionsNode = report.putArray("questions");
    result.questions().forEach(q -> questionsNode.add(JSON.valueToTree(q)));

    ObjectNode summary = report.putObject("summary");
    summary.put("searches", result.searches().size());
    summary.put("searchesMatched", result.searches().stream().filter(SearchOutcome::matchedExpectedSource).count());
    summary.put("questions", result.questions().size());
    summary.put("questionsCorrect", result.questions().stream()
        .filter(q -> q.correct() && q.citedExpectedSource()).count());
    summary.put("abstentionsCorrect", result.questions().stream()
        .filter(q -> q.expectedAbstain() && q.actualAbstain()).count());
    return report;
  }

  static JsonNode loadDataset() throws IOException {
    try (var input = McpEvaluation.class.getResourceAsStream(DATASET)) {
      if (input == null) throw new IllegalStateException("Missing MCP evaluation dataset: " + DATASET);
      return JSON.readTree(input);
    }
  }

  private static boolean matchesSource(String actual, String expected) {
    if (actual == null || actual.isBlank()) return false;
    String normalized = actual.substring(actual.lastIndexOf('/') + 1);
    return normalized.equalsIgnoreCase(expected) || actual.toLowerCase(Locale.ROOT).endsWith(expected.toLowerCase(Locale.ROOT));
  }

  private static boolean containsAll(String answer, List<String> required) {
    String lower = answer == null ? "" : answer.toLowerCase(Locale.ROOT);
    return required.stream().allMatch(term -> lower.contains(term.toLowerCase(Locale.ROOT)));
  }
}
