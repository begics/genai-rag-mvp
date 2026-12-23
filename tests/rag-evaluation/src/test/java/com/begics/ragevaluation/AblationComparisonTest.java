package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AblationComparisonTest {
  private static final ObjectMapper JSON = new ObjectMapper();

  private static String report(String arm, String runId, boolean... correct) {
    StringBuilder cases = new StringBuilder();
    for (int i = 0; i < correct.length; i++) {
      if (i > 0) cases.append(',');
      boolean negative = i == correct.length - 1;
      cases.append(String.format("{\"id\":\"q%d\",\"negative\":%b,\"correct\":%b,\"abstained\":%b,\"millis\":%d}",
          i, negative, correct[i], negative || !correct[i], 100 * (i + 1)));
    }
    return "{\"arm\":\"" + arm + "\",\"usageRunId\":\"" + runId + "\",\"cases\":[" + cases + "]}";
  }

  @Test
  void theExactMcNemarTestUsesOnlyTheDiscordantPairs() {
    assertEquals(1.0, AblationComparison.mcNemarExact(0, 0));
    assertEquals(1.0, AblationComparison.mcNemarExact(3, 3));
    assertEquals(0.0625, AblationComparison.mcNemarExact(0, 5), 1e-12);
    assertEquals(2 * 11 / 1024.0, AblationComparison.mcNemarExact(1, 9), 1e-12);
    assertEquals(AblationComparison.mcNemarExact(9, 1), AblationComparison.mcNemarExact(1, 9), 1e-12);
  }

  @Test
  void percentilesUseTheNearestRank() {
    assertEquals(0, AblationComparison.percentile(List.of(), 95));
    assertEquals(300, AblationComparison.percentile(List.of(500L, 100L, 300L, 200L, 400L), 50));
    assertEquals(500, AblationComparison.percentile(List.of(500L, 100L, 300L, 200L, 400L), 95));
  }

  @Test
  void comparesArmsPairedOnTheSameQuestionsWithTheirCost(@TempDir Path dir) throws Exception {
    Path usage = Files.createDirectories(dir.resolve("usage"));
    Files.writeString(usage.resolve("run-a0-ablation-live.json"),
        "{\"suite\":{\"totals\":{\"estimatedChf\":0.0021,\"calls\":40}}}");
    var a0 = AblationComparison.arm(JSON.readTree(report("A0", "run-a0", false, false, true, true)), usage);
    var a1 = AblationComparison.arm(JSON.readTree(report("A1", "run-a1", true, false, true, true)), usage);

    assertEquals(2, a0.correct());
    assertEquals(0.0021, a0.chf());
    assertEquals(40L, a0.calls());
    assertNull(a1.chf());
    // Abstentions: two wrong answers counted as abstentions in A0, one right one on the negative case.
    assertEquals(1.0 / 3, a0.abstentionPrecision(), 1e-9);
    var step = AblationComparison.step(a0, a1);
    assertEquals(4, step.paired());
    assertEquals(2, step.both());
    assertEquals(0, step.onlyFrom());
    assertEquals(1, step.onlyTo());
    assertEquals(1, step.neither());
    assertEquals(1.0, step.pValue());
  }

  @Test
  void writesTheComparisonForEveryReportedArmAndOnlyTheStepsItCanPair(@TempDir Path dir) throws Exception {
    Files.writeString(dir.resolve("ablation-A0-report.json"), report("A0", "x", false, true, true));
    Files.writeString(dir.resolve("ablation-A3-report.json"), report("A3", "y", true, true, true));
    Files.writeString(dir.resolve("ablation-comparison.json"), "{}");

    AblationComparison.main(new String[] {dir.toString(), dir.resolve("usage").toString()});

    var comparison = JSON.readTree(dir.resolve("ablation-comparison.json").toFile());
    assertEquals(2, comparison.path("arms").size());
    assertEquals(1, comparison.path("steps").size());
    assertEquals("A0", comparison.path("steps").get(0).path("from").asText());
    assertEquals("A3", comparison.path("steps").get(0).path("to").asText());
    String table = Files.readString(dir.resolve("ablation-comparison.md"));
    assertTrue(table.contains("| A0 → A3 | 3 | 2 | 1 | 0 | 0 | 0 | 1.000 |"), table);
    assertTrue(table.contains("| A3 | 1 | 3 | 3.0 | 3 | 0 |"), table);
  }

  @Test
  void countsTheGroundingRetriesEachArmRan(@TempDir Path dir) throws Exception {
    String report = "{\"arm\":\"R\",\"usageRunId\":\"r\",\"cases\":["
        + "{\"id\":\"q0\",\"correct\":true,\"millis\":1,\"groundingRetry\":\"ACCEPTED\"},"
        + "{\"id\":\"q1\",\"correct\":false,\"millis\":1,\"groundingRetry\":\"REJECTED\"},"
        + "{\"id\":\"q2\",\"correct\":true,\"millis\":1,\"groundingRetry\":null},"
        + "{\"id\":\"q3\",\"correct\":true,\"millis\":1}]}";

    var arm = AblationComparison.arm(JSON.readTree(report), dir);

    assertEquals(2, arm.groundingRetries());
    assertEquals(1, arm.groundingRetriesAccepted());
    assertTrue(AblationComparison.markdown(AblationComparison.summaries(List.of(arm)), List.of())
        .contains("| R | 1 | 3 | 3.0 | 4 | 0 | 1.00 | 2 (1) |"));
  }

  private static String run(String arm, String label, String... cases) {
    return "{\"arm\":\"" + arm + "\",\"run\":\"" + label + "\",\"usageRunId\":\"" + arm + label
        + "\",\"cases\":[" + String.join(",", cases) + "]}";
  }

  private static String item(String id, boolean correct, String preset) {
    return "{\"id\":\"" + id + "\",\"correct\":" + correct + ",\"millis\":1,\"preset\":\"" + preset + "\"}";
  }

  @Test
  void repeatedRunsAreComparedPerQuestionAndRoutedQuestionsSeparately(@TempDir Path dir) throws Exception {
    // A3: q1 flips between its runs. D: the router sent q2 and q3 to FAST.
    Files.writeString(dir.resolve("ablation-A3-r1-report.json"), run("A3", "1",
        item("q1", true, "BALANCED"), item("q2", true, "BALANCED"), item("q3", true, "BALANCED")));
    Files.writeString(dir.resolve("ablation-A3-r2-report.json"), run("A3", "2",
        item("q1", false, "BALANCED"), item("q2", true, "BALANCED"), item("q3", true, "BALANCED")));
    Files.writeString(dir.resolve("ablation-D-r1-report.json"), run("D", "1",
        item("q1", true, "BALANCED"), item("q2", false, "FAST"), item("q3", true, "FAST")));
    Files.writeString(dir.resolve("ablation-D-r2-report.json"), run("D", "2",
        item("q1", false, "BALANCED"), item("q2", false, "FAST"), item("q3", true, "FAST")));

    AblationComparison.main(new String[] {dir.toString(), dir.resolve("usage").toString()});

    var comparison = JSON.readTree(dir.resolve("ablation-comparison.json").toFile());
    var a3 = comparison.path("arms").get(0);
    assertEquals("A3", a3.path("arm").asText());
    assertEquals(2, a3.path("runs").asInt());
    assertEquals(2.5, a3.path("meanCorrect").asDouble());
    assertEquals(1, a3.path("unstableQuestions").asInt());
    var step = comparison.path("steps").get(0);
    // q1: right in half the runs of both arms (mixed); q2: worse after; q3: right in both.
    assertEquals(3, step.path("paired").asInt());
    assertEquals(1, step.path("mixed").asInt());
    assertEquals(1, step.path("onlyFrom").asInt());
    assertEquals(1, step.path("both").asInt());
    assertEquals(1.0, step.path("pValue").asDouble());
    var routed = step.path("routed");
    assertEquals(2, routed.path("paired").asInt());
    assertEquals(1, routed.path("onlyFrom").asInt());
    String table = Files.readString(dir.resolve("ablation-comparison.md"));
    assertTrue(table.contains("| A3 | 2 | 3, 2 | 2.5 | 3 | 1 |"), table);
    assertTrue(table.contains("| A3 → D (preset changed) | 2 | 1 | 0 | 1 | 0 | 0 | 1.000 |"), table);
  }
}
