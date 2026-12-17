package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.FilePayload;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * One continuous journey per client against a small stateful stub: upload a file, screen it, review and
 * approve it, ask a question about it, then delete it. The stub plays the backend and the worker, so
 * every page reads the state that the previous step created.
 */
@Tag("frontend")
class FrontendUserJourneyTest extends FrontendSmokeSupport {
  private static final String JOB_ID = "bbbbbbbb-0000-0000-0000-000000000001";
  private static final String KEY = UPLOADS + "journey.txt";

  /** The backend and worker state of one journey. */
  private static final class Backend {
    boolean stored;
    String status = "UPLOADED"; // UPLOADED, QUEUED, AWAITING_APPROVAL, COMPLETED
    boolean hasJob;
    final List<String> calls = new CopyOnWriteArrayList<>();

    String file() {
      boolean indexed = "COMPLETED".equals(status);
      return """
          {"key":"%s","filename":"journey.txt","sizeBytes":42,"indexed":%s,"indexable":true,
           "chunks":%d,"indexedBytes":%d,"status":"%s","stage":"%s","errorMessage":null}
          """.formatted(KEY, indexed, indexed ? 2 : 0, indexed ? 42 : 0, status,
          "UPLOADED".equals(status) ? "null" : status).replace("\"stage\":\"null\"", "\"stage\":null");
    }

    String storage() {
      return """
          {"s3UsedBytes":%d,"s3LimitBytes":1000000000,"indexUsedBytes":%d,"indexLimitBytes":1000000000,
           "files":[%s]}
          """.formatted(stored ? 42 : 0, "COMPLETED".equals(status) ? 42 : 0, stored ? file() : "");
    }

    String jobs() {
      if (!hasJob) return "[]";
      String stage = "AWAITING_APPROVAL".equals(status) ? "REVIEW_PENDING" : status;
      return "[" + JOB.formatted(JOB_ID, KEY, status, stage, "\"[]\"", "\"2026-01-01T10:01:00Z\"") + "]";
    }

    String documents() {
      return "COMPLETED".equals(status)
          ? "[{\"id\":\"doc-1\",\"source\":\"" + KEY + "\",\"chunks\":2}]" : "[]";
    }
  }

  private Backend install() {
    Backend backend = new Backend();
    page.route("**/api/storage", route -> json(route, 200, backend.storage()));
    page.route("**/api/indexing-jobs", route -> json(route, 200, backend.jobs()));
    page.route("**/api/documents", route -> json(route, 200, backend.documents()));
    page.route("**/api/uploads/batch", route -> {
      backend.calls.add("upload");
      backend.stored = true;
      json(route, 201, "[{\"key\":\"" + KEY + "\",\"filename\":\"journey.txt\",\"sizeBytes\":42,"
          + "\"indexable\":true}]");
    });
    page.route("**/api/indexing-jobs/s3", route -> {
      backend.calls.add("screen");
      backend.hasJob = true;
      backend.status = "QUEUED";
      json(route, 202, JOB.formatted(JOB_ID, KEY, "QUEUED", "QUEUED", "null", "null"));
    });
    page.route("**/api/indexing-jobs/*/approve", route -> {
      backend.calls.add("approve");
      backend.status = "COMPLETED"; // the worker finishes indexing straight away in this stub
      json(route, 200, "{}");
    });
    page.route("**/api/indexing-jobs/*/reject", route -> {
      backend.calls.add("reject");
      backend.status = "REJECTED";
      json(route, 200, "{}");
    });
    page.route("**/api/uploads?*", route -> {
      backend.calls.add(route.request().method().toLowerCase());
      if (route.request().method().equals("DELETE")) {
        backend.stored = false;
        backend.hasJob = false;
        backend.status = "UPLOADED";
      }
      route.fulfill(new Route.FulfillOptions().setStatus(204));
    });
    return backend;
  }

  private static void json(Route route, int status, String body) {
    route.fulfill(new Route.FulfillOptions().setStatus(status).setContentType("application/json").setBody(body));
  }

  private void runJourney(String origin, Backend backend) {
    page.onDialog(dialog -> dialog.accept());

    // 1. Upload
    page.navigate(origin + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    page.locator("#file-input").setInputFiles(new FilePayload(
        "journey.txt", "text/plain", "A short document about the maintenance window.".getBytes(StandardCharsets.UTF_8)));
    page.locator("#upload-button").click();
    page.waitForFunction("() => currentStorage.files.some(file => file.filename === 'journey.txt')");
    page.evaluate("() => { if (typeof defaultLibraryView !== 'undefined') defaultLibraryView = false;"
        + " activeLibraryView = 'all'; renderFiles(); }");
    assertThat(page.locator("#file-rows")).containsText("journey.txt");
    assertThat(page.locator("#file-rows")).containsText("Uploaded");

    // 2. Screen it; the worker finishes screening and the file waits for review
    page.locator("#file-rows tr").filter(new com.microsoft.playwright.Locator.FilterOptions()
        .setHasText("journey.txt")).getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Screen")).click();
    page.waitForFunction("() => currentJobs.some(job => job.status === 'QUEUED')");
    backend.status = "AWAITING_APPROVAL";
    page.evaluate("() => refreshData()");
    page.waitForFunction("() => currentStorage.files[0].status === 'AWAITING_APPROVAL' && !refreshInProgress");
    assertThat(page.locator("#file-rows")).containsText("Needs review");

    // 3. Review and approve; indexing completes and the file becomes searchable
    page.locator("#file-rows tr").filter(new com.microsoft.playwright.Locator.FilterOptions()
        .setHasText("journey.txt")).getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Details")).click();
    page.locator("#detail-content").getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Approve and index")).click();
    page.waitForFunction("() => currentStorage.files[0].status === 'COMPLETED' && !refreshInProgress");
    assertThat(page.locator("#file-rows")).containsText("Searchable");

    // 4. Ask a question and get a cited answer
    page.navigate(origin + "/assistant");
    page.waitForFunction("() => isAuthenticated && !!currentStorage");
    page.locator("#question").fill("When is the maintenance window?");
    page.locator("#ask-button").click();
    assertThat(page.locator(".message.assistant .message-body"))
        .containsText("The maintenance window starts on Sunday at 02:00.");
    assertThat(page.locator(".message.assistant .source-reference")).hasCount(1);

    // 5. Delete the file; the library is empty again
    page.navigate(origin + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    page.evaluate("() => { if (typeof defaultLibraryView !== 'undefined') defaultLibraryView = false;"
        + " activeLibraryView = 'all'; renderFiles(); }");
    page.locator("#file-rows tr").filter(new com.microsoft.playwright.Locator.FilterOptions()
        .setHasText("journey.txt")).getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Details")).click();
    page.locator("#detail-content").getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Delete file")).click();
    page.waitForFunction("() => currentStorage.files.length === 0 && !refreshInProgress");
    assertThat(page.locator("#file-rows")).containsText("No files yet");

    assertEquals(List.of("upload", "screen", "approve", "delete"), backend.calls.stream()
        .filter(call -> !call.equals("get")).toList());
  }

  /** Upload and screen a file, then reject it at review: it must never become searchable. */
  private void runRejection(String origin, Backend backend) {
    page.onDialog(dialog -> dialog.accept());
    page.navigate(origin + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    page.locator("#file-input").setInputFiles(new FilePayload(
        "journey.txt", "text/plain", "Content that will be rejected.".getBytes(StandardCharsets.UTF_8)));
    page.locator("#upload-button").click();
    page.waitForFunction("() => currentStorage.files.some(file => file.filename === 'journey.txt')");
    page.evaluate("() => { if (typeof defaultLibraryView !== 'undefined') defaultLibraryView = false;"
        + " activeLibraryView = 'all'; renderFiles(); }");
    page.locator("#file-rows tr").filter(new com.microsoft.playwright.Locator.FilterOptions()
        .setHasText("journey.txt")).getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Screen")).click();
    page.waitForFunction("() => currentJobs.some(job => job.status === 'QUEUED')");
    backend.status = "AWAITING_APPROVAL";
    page.evaluate("() => refreshData()");
    page.waitForFunction("() => currentStorage.files[0].status === 'AWAITING_APPROVAL' && !refreshInProgress");
    page.locator("#file-rows tr").filter(new com.microsoft.playwright.Locator.FilterOptions()
        .setHasText("journey.txt")).getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Details")).click();
    page.locator("#detail-content").getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Reject")).click();
    page.waitForFunction("() => currentStorage.files[0].status === 'REJECTED' && !refreshInProgress");
    assertThat(page.locator("#file-rows")).containsText("Rejected");
    assertTrue(!(Boolean) page.evaluate("() => currentStorage.files[0].indexed"), origin + " must not be indexed");
    assertEquals(List.of("upload", "screen", "reject"), backend.calls.stream()
        .filter(call -> !call.equals("get")).toList());
  }

  @Test
  void rejectingAtReviewKeepsTheFileOutOfTheIndexInTheClassicClient() {
    runRejection(baseUrl, install());
  }

  @Test
  void rejectingAtReviewKeepsTheFileOutOfTheIndexInTheNextClient() {
    runRejection(nextBaseUrl, install());
  }

  @Test
  void uploadScreenApproveAskAndDeleteInTheClassicClient() {
    runJourney(baseUrl, install());
  }

  @Test
  void uploadScreenApproveAskAndDeleteInTheNextClient() {
    runJourney(nextBaseUrl, install());
  }
}
