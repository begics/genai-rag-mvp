package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The shared model that turns an indexing job into steps, an active step, a percentage and a time left. */
@Tag("frontend")
class FrontendProgressModelTest extends FrontendSmokeSupport {
  private static final String STEP_LABELS = "job => ProgressModel.describe(job).steps.map(s => s.label + ':' + s.state).join(',')";

  private Object evaluate(String origin, String expression, Object argument) {
    if (!page.url().startsWith(origin + "/files")) {
      page.navigate(origin + "/files");
      // Leaving the page while its first requests are in flight would be reported as failed requests.
      page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
    }
    page.waitForFunction("() => typeof ProgressModel !== 'undefined'");
    return page.evaluate(expression, argument);
  }

  @Test
  void screeningAndIndexingJobsListTheStepsThatApplyToThemWithTheCurrentOneMarked() {
    for (String origin : List.of(baseUrl)) {
      assertEquals("Queued:done,Virus scan:current,Reading the file:todo,Screening:todo",
          evaluate(origin, STEP_LABELS, java.util.Map.of("stage", "SCANNING", "status", "PROCESSING")));
      assertEquals("Queued:done,Virus scan:done,Reading the file:done,Screening:current",
          evaluate(origin, STEP_LABELS, java.util.Map.of("stage", "SCREENING", "status", "PROCESSING")));
      assertEquals("Queued:done,Chunking:done,Embedding:current,Saving:todo",
          evaluate(origin, STEP_LABELS, java.util.Map.of(
              "stage", "EMBEDDING", "status", "PROCESSING", "reviewedAt", "2026-01-01T00:00:00Z")));
      assertEquals("Queued:current,Chunking:todo,Embedding:todo,Saving:todo",
          evaluate(origin, STEP_LABELS, java.util.Map.of(
              "stage", "QUEUED", "status", "QUEUED", "reviewedAt", "2026-01-01T00:00:00Z")));
      assertEquals("Queued:current,Virus scan:todo,Reading the file:todo,Screening:todo",
          evaluate(origin, STEP_LABELS, java.util.Map.of("stage", "QUEUED", "status", "QUEUED")));
      assertEquals("Re-embedding:current", evaluate(origin, STEP_LABELS, java.util.Map.of(
          "stage", "REINDEXING", "status", "PROCESSING", "jobType", "REEMBED")));
    }
  }

  @Test
  void theReadingStepIsNamedByWhatIsReallyRunning() {
    String label = "job => ProgressModel.describe(job).active.label";
    for (String origin : List.of(baseUrl)) {
      for (String[] pair : new String[][] {
          {"READING", "Docling text extraction"}, {"TRANSCRIBING", "Transcription"},
          {"OCR", "Image text recognition"}, {"VISUAL_ANALYSIS", "Visual analysis"},
          {"ORIGINAL_REVIEW", "Original review"}, {"SCANNING", "Virus scan"}, {"SCREENING", "Screening"}}) {
        assertEquals(pair[1], evaluate(origin, label, java.util.Map.of("stage", pair[0], "status", "PROCESSING")),
            pair[0]);
      }
      assertEquals("Saving", evaluate(origin, label, java.util.Map.of(
          "stage", "SAVING", "status", "PROCESSING", "reviewedAt", "2026-01-01T00:00:00Z")));
    }
  }

  @Test
  void aStepWithCountsGivesAPercentageAUnitAndATimeLeftFromThePaceSoFar() {
    String describe = "job => { const a = ProgressModel.describe(job).active; "
        + "return [a.determinate, a.done, a.total, a.unit, a.percent, a.elapsedMillis, a.remainingMillis].join('|'); }";
    for (String origin : List.of(baseUrl)) {
      assertEquals("true|120|480|chunk|25|30000|90000", evaluate(origin, describe, java.util.Map.of(
          "stage", "EMBEDDING", "status", "PROCESSING", "reviewedAt", "2026-01-01T00:00:00Z",
          "progressDone", 120, "progressTotal", 480, "stageElapsedMillis", 30000)));
      assertEquals("true|3|8|part|37|40000|66667", evaluate(origin, describe, java.util.Map.of(
          "stage", "SCREENING", "status", "PROCESSING",
          "progressDone", 3, "progressTotal", 8, "stageElapsedMillis", 40000)));
    }
  }

  @Test
  void noTimeLeftIsGivenWithoutEnoughToGoOnAndItIsNeverNegativeOrInfinite() {
    String remaining = "job => ProgressModel.describe(job).active.remainingMillis";
    for (String origin : List.of(baseUrl)) {
      for (int[] counts : new int[][] {{0, 8}, {1, 1}, {8, 8}, {9, 8}, {-1, 8}, {3, 0}}) {
        assertNull(evaluate(origin, remaining, java.util.Map.of(
            "stage", "SCREENING", "status", "PROCESSING", "progressDone", counts[0], "progressTotal", counts[1],
            "stageElapsedMillis", 40000)), counts[0] + "/" + counts[1]);
      }
      assertNull(evaluate(origin, remaining, java.util.Map.of(
          "stage", "SCREENING", "status", "PROCESSING", "progressDone", 3, "progressTotal", 8)));
      assertNull(evaluate(origin, remaining, java.util.Map.of(
          "stage", "SCREENING", "status", "PROCESSING", "progressDone", 3, "progressTotal", 8,
          "stageElapsedMillis", 0)));
    }
  }

  @Test
  void aJobFromAnOlderServerIsRunningWithoutCounts() {
    String describe = "job => { const a = ProgressModel.describe(job).active; "
        + "return [a.determinate, a.percent, a.unit, a.elapsedMillis, a.remainingMillis].join('|'); }";
    for (String origin : List.of(baseUrl)) {
      assertEquals("false||||", evaluate(origin, describe, java.util.Map.of("stage", "READING", "status", "PROCESSING")));
    }
  }

  @Test
  void elapsedAndRemainingTimesAreWorded() {
    for (String origin : List.of(baseUrl)) {
      page.navigate(origin + "/files");
      page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
      page.waitForFunction("() => typeof ProgressModel !== 'undefined'");
      assertEquals("0 s|14 s|1 min 5 s|12 min 0 s", page.evaluate(
          "() => [0, 14000, 65000, 720000].map(ProgressModel.formatElapsed).join('|')"));
      assertEquals("a few seconds|about 40 s|about 2 min|about 12 min|about 2 h", page.evaluate(
          "() => [5000, 40000, 90000, 720000, 7200000].map(ProgressModel.formatRemaining).join('|')"));
    }
  }
}
