package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.LoadState;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Next client Library: stage chips with counts, one Next action per file, progress inside the row. */
@Tag("frontend")
class FrontendLibraryTableTest extends FrontendSmokeSupport {
  private static String file(String name, String status, String stage, boolean indexed) {
    return "{\"key\":\"" + UPLOADS + name + "\",\"filename\":\"" + name + "\",\"sizeBytes\":2048,\"indexed\":" + indexed
        + ",\"indexable\":true,\"chunks\":" + (indexed ? 3 : 0) + ",\"indexedBytes\":0,\"status\":\"" + status
        + "\",\"stage\":" + (stage == null ? "null" : "\"" + stage + "\"") + ",\"errorMessage\":"
        + (status.equals("FAILED") ? "\"boom\"" : "null") + "}";
  }

  private static String job(String id, String name, String status, String stage, String extra) {
    return "{\"id\":\"" + id + "\",\"source\":\"" + UPLOADS + name + "\",\"status\":\"" + status + "\",\"stage\":\"" + stage
        + "\",\"chunks\":0,\"errorMessage\":" + (status.equals("FAILED") ? "\"boom\"" : "null")
        + ",\"jobType\":\"INDEX\",\"reviewFindings\":\"[]\",\"screenedAt\":null,\"submittedBy\":\"u\",\"uploadedBy\":\"u\","
        + "\"uploadedAt\":\"2026-01-01T00:00:00Z\",\"reviewedBy\":null,\"reviewedAt\":\"2026-01-01T00:01:00Z\","
        + "\"indexedDocumentId\":null,\"indexedAt\":null,\"attemptCount\":1,\"nextAttemptAt\":null" + extra + "}";
  }

  private void library() {
    String files = String.join(",", file("new.txt", "UPLOADED", null, false), file("review.pdf", "AWAITING_APPROVAL", "REVIEW_PENDING", false),
        file("running.pdf", "PROCESSING", "EMBEDDING", false), file("ready.pdf", "COMPLETED", "COMPLETED", true),
        file("broken.pdf", "FAILED", "FAILED", false));
    String jobs = String.join(",",
        job("a1", "review.pdf", "AWAITING_APPROVAL", "REVIEW_PENDING", ""),
        job("a2", "running.pdf", "PROCESSING", "EMBEDDING", ",\"progressDone\":40,\"progressTotal\":160,\"stageElapsedMillis\":20000"),
        job("a3", "ready.pdf", "COMPLETED", "COMPLETED", ""),
        job("a4", "broken.pdf", "FAILED", "FAILED", ""));
    page.route("**/api/storage", route -> route.fulfill(new Route.FulfillOptions().setContentType("application/json")
        .setBody("{\"s3UsedBytes\":10240,\"s3LimitBytes\":1000000000,\"indexUsedBytes\":0,\"indexLimitBytes\":1000000000,\"files\":[" + files + "]}")));
    page.route("**/api/indexing-jobs", route -> route.fulfill(new Route.FulfillOptions().setContentType("application/json")
        .setBody("[" + jobs + "]")));
    page.navigate(nextBaseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    page.waitForLoadState(LoadState.NETWORKIDLE);
  }

  private void chip(String view) {
    page.locator("[data-library-view='" + view + "']").click();
  }

  private List<String> shownFiles() {
    return page.locator("#file-rows tr .file-name").allInnerTexts();
  }

  @Test
  void chipsShowCountsThatMatchTheRowsTheyShow() {
    library();
    assertThat(page.locator("[data-library-view]")).hasText(new String[] {"All 5", "Needs you 3", "Running 1", "Searchable 1", "Failed 1"});
    chip("all");
    assertEquals(5, shownFiles().size());
    chip("needs-you");
    // The three counted files come first; what still runs follows under its own heading.
    assertEquals(List.of("broken.pdf", "new.txt", "review.pdf"), shownFiles().stream().limit(3).sorted().toList());
    assertThat(page.locator("#file-rows tr").nth(3)).hasText("In progress (1). Nothing to do yet.");
    assertEquals("running.pdf", shownFiles().get(3));
    chip("active");
    assertEquals(List.of("running.pdf"), shownFiles());
    chip("indexed");
    assertEquals(List.of("ready.pdf"), shownFiles());
    chip("failed");
    assertEquals(List.of("broken.pdf"), shownFiles());
  }

  @Test
  void theLibraryOpensOnWhatNeedsYou() {
    library();
    assertThat(page.locator("[data-library-view='needs-you']")).hasAttribute("aria-pressed", "true");
    assertThat(page.locator("#files-heading")).hasText("Needs you");
  }

  @Test
  void eachRowOffersOneNextActionFittingItsStatus() {
    library();
    chip("all");
    for (String[] expected : new String[][] {{"new.txt", "Screen"}, {"review.pdf", "Review"}, {"broken.pdf", "Try again"},
        {"running.pdf", ""}, {"ready.pdf", ""}}) {
      var row = page.locator("#file-rows tr[data-key='" + UPLOADS + expected[0] + "']");
      assertEquals(expected[1], String.join("|", row.locator("td.next-action button").allInnerTexts()), expected[0]);
    }
    page.locator("#file-rows tr[data-key='" + UPLOADS + "review.pdf'] td.next-action button").click();
    assertThat(page.locator("#detail-content h2").first()).hasText("review.pdf");
  }

  @Test
  void aRunningFileShowsItsStepAndProgressInItsRowAndThereIsNoSeparatePanel() {
    library();
    chip("active");
    var row = page.locator("#file-rows tr[data-key='" + UPLOADS + "running.pdf']");
    assertThat(row.locator(".row-progress .live-active-name")).hasText("Embedding");
    assertThat(row.locator(".row-progress progress")).hasAttribute("value", "40");
    assertThat(row.locator(".row-progress progress")).hasAttribute("max", "160");
    assertThat(row.locator(".row-progress .live-active-text")).hasText("40 of 160 chunks · 25 % · about 60 s left");
    assertThat(page.locator("#live-progress")).hasCount(0);
  }

  private final java.util.concurrent.atomic.AtomicInteger jobRequests = new java.util.concurrent.atomic.AtomicInteger();

  private void servingRunning(java.util.function.IntFunction<String> jobAt) {
    jobRequests.set(0);
    page.route("**/api/storage", route -> route.fulfill(new Route.FulfillOptions().setContentType("application/json")
        .setBody("{\"s3UsedBytes\":2048,\"s3LimitBytes\":1000000000,\"indexUsedBytes\":0,\"indexLimitBytes\":1000000000,\"files\":["
            + file("running.pdf", "PROCESSING", "EMBEDDING", false) + "]}")));
    page.route("**/api/indexing-jobs", route -> {
      int poll = jobRequests.incrementAndGet();
      route.fulfill(new Route.FulfillOptions().setContentType("application/json").setBody("[" + jobAt.apply(poll) + "]"));
    });
    page.navigate(nextBaseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    page.waitForLoadState(LoadState.NETWORKIDLE);
    chip("active");
  }

  @Test
  void progressTicksInPlaceEverySecondWithoutRebuildingTheRowOrTheAnnouncedName() {
    servingRunning(poll -> job("a2", "running.pdf", "PROCESSING", "EMBEDDING",
        ",\"progressDone\":" + Math.min(poll * 10, 100) + ",\"progressTotal\":100,\"stageElapsedMillis\":" + (1000 * poll)));
    page.evaluate("""
        () => {
          const row = document.querySelector('#file-rows tr[data-key]');
          row.dataset.marker = 'kept';
          row.querySelector('.live-active-name').dataset.marker = 'kept';
        }
        """);
    int before = jobRequests.get();
    page.waitForTimeout(3_000);
    assertTrue(jobRequests.get() - before >= 2, "Expected polls about a second apart, saw " + (jobRequests.get() - before));
    assertEquals("kept|kept", page.evaluate("""
        () => { const row = document.querySelector('#file-rows tr[data-key]');
                return [row.dataset.marker, row.querySelector('.live-active-name').dataset.marker].join('|'); }
        """));
    assertThat(page.locator("#file-rows .row-progress progress")).hasAttribute("value", java.util.regex.Pattern.compile("[2-9]0|100"));
  }

  @Test
  void aRowBuiltFromScratchShowsItsProgressWithoutWaitingForTheNextPoll() {
    library();
    assertEquals("40", page.evaluate("""
        () => { const file = currentStorage.files.find(f => f.filename === 'running.pdf');
                const row = buildFileRow(file, statusOf(file), jobForFile(file));
                return row.querySelector('.row-progress progress')?.getAttribute('value'); }
        """));
  }

  @Test
  void redrawingTheTableWhileProgressMovesKeepsTheSameRowElement() {
    servingRunning(poll -> job("a2", "running.pdf", "PROCESSING", "EMBEDDING",
        ",\"progressDone\":" + Math.min(poll * 10, 100) + ",\"progressTotal\":100,\"stageElapsedMillis\":" + (1000 * poll)));
    page.evaluate("() => { document.querySelector('#file-rows tr[data-key]').dataset.marker = 'kept'; }");
    page.waitForTimeout(2_500);
    assertEquals("kept", page.evaluate("""
        () => { renderFiles(); return document.querySelector('#file-rows tr[data-key]').dataset.marker; }
        """));
  }

  @Test
  void aStepChangeMovesTheRowFromCountsBackToRunning() {
    servingRunning(poll -> poll < 3
        ? job("a2", "running.pdf", "PROCESSING", "EMBEDDING", ",\"progressDone\":50,\"progressTotal\":100,\"stageElapsedMillis\":5000")
        : job("a2", "running.pdf", "PROCESSING", "SAVING", ",\"progressDone\":null,\"progressTotal\":null,\"stageElapsedMillis\":1000"));
    assertThat(page.locator("#file-rows .row-progress .live-active-name")).hasText("Saving");
    assertTrue(page.locator("#file-rows .row-progress progress").getAttribute("value") == null);
    assertThat(page.locator("#file-rows .row-progress .live-active-text")).hasText("running · 1 s");
  }

  @Test
  void anOlderServerWithoutProgressFieldsStillShowsARunningRow() {
    servingRunning(poll -> job("a2", "running.pdf", "PROCESSING", "EMBEDDING", ""));
    assertThat(page.locator("#file-rows .row-progress .live-active-name")).hasText("Embedding");
    assertThat(page.locator("#file-rows .row-progress .live-active-text")).hasText("running");
  }

  /** One failed poll used to stop live progress for good, until the tab was hidden or Refresh was pressed. */
  @Test
  void aFailedPollIsRetriedSoLiveProgressKeepsGoing() {
    jobRequests.set(0);
    page.route("**/api/storage", route -> route.fulfill(new Route.FulfillOptions().setContentType("application/json")
        .setBody("{\"s3UsedBytes\":2048,\"s3LimitBytes\":1000000000,\"indexUsedBytes\":0,\"indexLimitBytes\":1000000000,\"files\":["
            + file("running.pdf", "PROCESSING", "EMBEDDING", false) + "]}")));
    page.route("**/api/indexing-jobs", route -> {
      int request = jobRequests.incrementAndGet();
      if (request == 3) {
        route.fulfill(new Route.FulfillOptions().setStatus(500).setContentType("application/json")
            .setBody("{\"status\":500,\"message\":\"temporarily unavailable\"}"));
      } else {
        route.fulfill(new Route.FulfillOptions().setContentType("application/json").setBody("["
            + job("a2", "running.pdf", "PROCESSING", "EMBEDDING", ",\"progressDone\":" + request + ",\"progressTotal\":100")
            + "]"));
      }
    });
    page.navigate(nextBaseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage");

    page.waitForCondition(() -> jobRequests.get() >= 5,
        new Page.WaitForConditionOptions().setTimeout(15_000));

    // The failed request is reported by the browser; it is the point of this test.
    browserErrors.clear();
  }

  @Test
  void anIdleLibraryDoesNotPoll() {
    jobRequests.set(0);
    page.route("**/api/storage", route -> route.fulfill(new Route.FulfillOptions().setContentType("application/json")
        .setBody("{\"s3UsedBytes\":2048,\"s3LimitBytes\":1000000000,\"indexUsedBytes\":0,\"indexLimitBytes\":1000000000,\"files\":["
            + file("ready.pdf", "COMPLETED", "COMPLETED", true) + "]}")));
    page.route("**/api/indexing-jobs", route -> {
      jobRequests.incrementAndGet();
      route.fulfill(new Route.FulfillOptions().setContentType("application/json")
          .setBody("[" + job("a3", "ready.pdf", "COMPLETED", "COMPLETED", "") + "]"));
    });
    page.navigate(nextBaseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    page.waitForLoadState(LoadState.NETWORKIDLE);
    int idle = jobRequests.get();
    page.waitForTimeout(2_500);
    assertEquals(idle, jobRequests.get(), "An idle Library must not poll");
  }
}
