package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Route;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Classic Files page: the live processing panel, drawn from the progress fields of the job list. The Next client shows the same progress inside the Library rows (FrontendLibraryTableTest). */
@Tag("frontend")
class FrontendLiveProgressTest extends FrontendSmokeSupport {
  private static final String KEY = UPLOADS + "handbook.pdf";

  private final AtomicInteger jobRequests = new AtomicInteger();

  private static String job(String status, String stage, boolean reviewed, String progress) {
    return "{\"id\":\"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa\",\"source\":\"" + KEY + "\",\"status\":\"" + status
        + "\",\"stage\":\"" + stage + "\",\"chunks\":0,\"errorMessage\":null,\"jobType\":\"INDEX\","
        + "\"reviewFindings\":\"[]\",\"screenedAt\":null,\"submittedBy\":\"u\",\"uploadedBy\":\"u\","
        + "\"uploadedAt\":\"2026-01-01T00:00:00Z\",\"reviewedBy\":null,\"reviewedAt\":"
        + (reviewed ? "\"2026-01-01T00:01:00Z\"" : "null")
        + ",\"indexedDocumentId\":null,\"indexedAt\":null,\"attemptCount\":1,\"nextAttemptAt\":null" + progress + "}";
  }

  private static String storage(String status, String stage) {
    return "{\"s3UsedBytes\":2048,\"s3LimitBytes\":1000000000,\"indexUsedBytes\":0,\"indexLimitBytes\":1000000000,"
        + "\"files\":[{\"key\":\"" + KEY + "\",\"filename\":\"handbook.pdf\",\"sizeBytes\":2048,\"indexed\":false,"
        + "\"indexable\":true,\"chunks\":0,\"indexedBytes\":0,\"status\":\"" + status + "\",\"stage\":\"" + stage
        + "\",\"errorMessage\":null}]}";
  }

  private void serve(String status, String stage, java.util.function.IntFunction<String> jobAt) {
    jobRequests.set(0);
    page.route("**/api/storage", route -> route.fulfill(new Route.FulfillOptions()
        .setContentType("application/json").setBody(storage(status, stage))));
    page.route("**/api/indexing-jobs", route -> {
      int poll = jobRequests.incrementAndGet();
      route.fulfill(new Route.FulfillOptions().setContentType("application/json")
          .setBody("[" + jobAt.apply(poll) + "]"));
    });
  }

  private void open(String origin) {
    page.navigate(origin + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
  }

  @Test
  void aStepWithCountsShowsItsNameABarThePercentageAndTheTimeLeftInBothClients() {
    for (String origin : List.of(baseUrl)) {
      serve("PROCESSING", "EMBEDDING", poll -> job("PROCESSING", "EMBEDDING", true,
          ",\"progressDone\":120,\"progressTotal\":480,\"stageElapsedMillis\":30000"));
      open(origin);

      assertThat(page.locator("#live-progress")).isVisible();
      assertThat(page.locator("#live-progress .live-file")).hasText("handbook.pdf");
      assertThat(page.locator("#live-progress .live-steps li")).hasText(
          new String[] {"Queued", "Chunking", "Embedding", "Saving"});
      assertThat(page.locator("#live-progress .live-steps li").nth(0)).hasAttribute("data-state", "done");
      assertThat(page.locator("#live-progress .live-steps li").nth(1)).hasAttribute("data-state", "done");
      assertThat(page.locator("#live-progress .live-steps li").nth(2)).hasAttribute("data-state", "current");
      assertThat(page.locator("#live-progress .live-steps li").nth(2)).hasAttribute("aria-current", "step");
      assertThat(page.locator("#live-progress .live-steps li").nth(3)).hasAttribute("data-state", "todo");
      assertThat(page.locator("#live-progress .live-active-name")).hasText("Embedding");
      assertThat(page.locator("#live-progress .live-active-name")).hasAttribute("aria-live", "polite");
      assertThat(page.locator("#live-progress progress")).hasAttribute("value", "120");
      assertThat(page.locator("#live-progress progress")).hasAttribute("max", "480");
      assertThat(page.locator("#live-progress progress")).hasAttribute("aria-label", "Embedding progress");
      assertThat(page.locator("#live-progress .live-active-text"))
          .hasText("120 of 480 chunks · 25 % · about 2 min left");
      page.unrouteAll();
    }
  }

  @Test
  void aStepWithoutCountsIsShownAsRunningWithItsElapsedTimeAndAnOlderServerStillWorks() {
    for (String origin : List.of(baseUrl)) {
      serve("PROCESSING", "READING", poll -> job("PROCESSING", "READING", false,
          ",\"progressDone\":null,\"progressTotal\":null,\"stageElapsedMillis\":14000"));
      open(origin);
      assertThat(page.locator("#live-progress .live-steps li")).hasText(
          new String[] {"Queued", "Virus scan", "Reading the file", "Screening"});
      assertThat(page.locator("#live-progress .live-active-name")).hasText("Docling text extraction");
      assertTrue(page.locator("#live-progress progress").getAttribute("value") == null,
          "An indeterminate bar must have no value");
      assertThat(page.locator("#live-progress .live-active-text")).hasText("running · 14 s");
      page.unrouteAll();

      serve("PROCESSING", "SCREENING", poll -> job("PROCESSING", "SCREENING", false, "")); // no new fields at all
      open(origin);
      assertThat(page.locator("#live-progress .live-active-name")).hasText("Screening");
      assertThat(page.locator("#live-progress .live-active-text")).hasText("running");
      page.unrouteAll();
    }
  }

  @Test
  void theListIsPolledEverySecondWhileAJobRunsAndNotAtAllWhenIdle() {
    for (String origin : List.of(baseUrl)) {
      serve("PROCESSING", "EMBEDDING", poll -> job("PROCESSING", "EMBEDDING", true,
          ",\"progressDone\":10,\"progressTotal\":100,\"stageElapsedMillis\":" + (1000 * poll)));
      open(origin);
      int afterLoad = jobRequests.get();
      page.waitForTimeout(3_500);
      assertTrue(jobRequests.get() - afterLoad >= 2,
          "Expected polls about a second apart, saw " + (jobRequests.get() - afterLoad) + " in 3.5 s");
      page.unrouteAll();

      serve("COMPLETED", "COMPLETED", poll -> job("COMPLETED", "COMPLETED", true, ""));
      open(origin);
      assertThat(page.locator("#live-progress")).isHidden();
      int idle = jobRequests.get();
      page.waitForTimeout(2_500);
      assertEquals(idle, jobRequests.get(), "An idle page must not poll");
      page.unrouteAll();
    }
  }

  @Test
  void ticksUpdateInPlaceWithoutRebuildingTheTableOrTheAnnouncedStepName() {
    for (String origin : List.of(baseUrl)) {
      serve("PROCESSING", "EMBEDDING", poll -> job("PROCESSING", "EMBEDDING", true,
          ",\"progressDone\":" + Math.min(poll * 10, 100) + ",\"progressTotal\":100,\"stageElapsedMillis\":" + (1000 * poll)));
      open(origin);
      page.evaluate("""
          () => {
            document.querySelector('#file-rows tr').dataset.marker = 'kept';
            document.querySelector('#live-progress .live-job').dataset.marker = 'kept';
            document.querySelector('#live-progress .live-active-name').dataset.marker = 'kept';
          }
          """);
      assertThat(page.locator("#live-progress progress")).not().hasAttribute("value", "10");
      int before = jobRequests.get();
      page.waitForTimeout(2_600);
      assertTrue(jobRequests.get() - before >= 2);
      assertEquals("kept|kept|kept", page.evaluate("""
          () => [document.querySelector('#file-rows tr').dataset.marker,
                 document.querySelector('#live-progress .live-job').dataset.marker,
                 document.querySelector('#live-progress .live-active-name').dataset.marker].join('|')
          """));
      assertThat(page.locator("#live-progress progress")).hasAttribute("value", Pattern.compile("[2-9]0|100"));
      page.unrouteAll();
    }
  }

  @Test
  void whenTheStepChangesTheBarMovesFromCountsBackToRunningAndTheStepsAdvance() {
    for (String origin : List.of(baseUrl)) {
      serve("PROCESSING", "EMBEDDING", poll -> poll < 3
          ? job("PROCESSING", "EMBEDDING", true,
              ",\"progressDone\":50,\"progressTotal\":100,\"stageElapsedMillis\":5000")
          : job("PROCESSING", "SAVING", true,
              ",\"progressDone\":null,\"progressTotal\":null,\"stageElapsedMillis\":1000"));
      open(origin);
      assertThat(page.locator("#live-progress progress")).hasAttribute("value", "50");

      assertThat(page.locator("#live-progress .live-active-name")).hasText("Saving");
      assertTrue(page.locator("#live-progress progress").getAttribute("value") == null,
          "The counts of the previous step must not stay on the bar");
      assertThat(page.locator("#live-progress .live-active-text")).hasText("running · 1 s");
      assertThat(page.locator("#live-progress .live-steps li").nth(3)).hasAttribute("data-state", "current");
      assertThat(page.locator("#live-progress .live-steps li").nth(2)).hasAttribute("data-state", "done");
      page.unrouteAll();
    }
  }
}
