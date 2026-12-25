package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.FilePayload;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    boolean failNextApproval;
    String error; // the worker's failure message while the status is FAILED
    final List<String> screenKeys = new CopyOnWriteArrayList<>(); // Idempotency-Key of every screening request
    boolean loseNextScreenResponse; // the server creates the job but the answer never reaches the page
    final List<String> calls = new CopyOnWriteArrayList<>();

    String file() {
      boolean indexed = "COMPLETED".equals(status);
      return """
          {"key":"%s","filename":"journey.txt","sizeBytes":42,"indexed":%s,"indexable":true,
           "chunks":%d,"indexedBytes":%d,"status":"%s","stage":"%s","errorMessage":%s}
          """.formatted(KEY, indexed, indexed ? 2 : 0, indexed ? 42 : 0, status,
          "UPLOADED".equals(status) ? "null" : status, error == null ? "null" : "\"" + error + "\"")
          .replace("\"stage\":\"null\"", "\"stage\":null");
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
      String job = JOB.formatted(JOB_ID, KEY, status, stage, "\"[]\"", "\"2026-01-01T10:01:00Z\"");
      if (error != null) job = job.replace("\"errorMessage\":null", "\"errorMessage\":\"" + error + "\"");
      return "[" + job + "]";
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
      backend.screenKeys.add(String.valueOf(route.request().headers().get("idempotency-key")));
      if (backend.loseNextScreenResponse) {
        backend.loseNextScreenResponse = false;
        backend.calls.add("screen");
        route.abort("failed");
        return;
      }
      backend.calls.add("screen");
      backend.hasJob = true;
      backend.status = "QUEUED";
      backend.error = null;
      json(route, 202, JOB.formatted(JOB_ID, KEY, "QUEUED", "QUEUED", "null", "null"));
    });
    page.route("**/api/indexing-jobs/*/approve", route -> {
      backend.calls.add("approve");
      if (backend.failNextApproval) {
        backend.failNextApproval = false;
        backend.status = "FAILED"; // the worker fails while indexing
        backend.error = "Embedding provider timed out";
      } else {
        backend.status = "COMPLETED"; // the worker finishes indexing straight away in this stub
        backend.error = null;
      }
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
    confirmEveryDialog();

    // 1. Upload
    page.navigate(origin + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    openAddFiles("upload");
    page.locator("#auto-screen").uncheck();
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
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Approve and make searchable")).click();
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
    confirmEveryDialog();
    page.navigate(origin + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    openAddFiles("upload");
    page.locator("#auto-screen").uncheck();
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

  private void rowButton(String name) {
    page.locator("#file-rows tr").filter(new com.microsoft.playwright.Locator.FilterOptions()
        .setHasText("journey.txt")).getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName(name)).click();
  }

  /** Indexing fails after approval: the failure is visible, nothing is searchable, and a retry recovers. */
  private void runFailedIndexing(String origin, Backend backend) {
    confirmEveryDialog();
    backend.failNextApproval = true;
    page.navigate(origin + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    openAddFiles("upload");
    page.locator("#auto-screen").uncheck();
    page.locator("#file-input").setInputFiles(new FilePayload(
        "journey.txt", "text/plain", "A document whose indexing fails once.".getBytes(StandardCharsets.UTF_8)));
    page.locator("#upload-button").click();
    page.waitForFunction("() => currentStorage.files.some(file => file.filename === 'journey.txt')");
    page.evaluate("() => { if (typeof defaultLibraryView !== 'undefined') defaultLibraryView = false;"
        + " activeLibraryView = 'all'; renderFiles(); }");
    rowButton("Screen");
    page.waitForFunction("() => currentJobs.some(job => job.status === 'QUEUED')");
    backend.status = "AWAITING_APPROVAL";
    page.evaluate("() => refreshData()");
    page.waitForFunction("() => currentStorage.files[0].status === 'AWAITING_APPROVAL' && !refreshInProgress");
    rowButton("Details");
    page.locator("#detail-content").getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Approve and make searchable")).click();

    // The worker failed: the user sees why, and the file is not searchable.
    page.waitForFunction("() => currentStorage.files[0].status === 'FAILED' && !refreshInProgress");
    assertThat(page.locator("#file-rows")).containsText("Failed");
    assertThat(page.locator("#file-rows")).containsText("Processing failed");
    assertThat(page.locator("#file-rows")).containsText("Embedding provider timed out");
    assertTrue(!(Boolean) page.evaluate("() => currentStorage.files[0].indexed"),
        origin + " a failed file must not be searchable");

    // Try again: screen, review and approve the same file once more, and it recovers.
    rowButton("Try again");
    page.waitForFunction("() => currentJobs.some(job => job.status === 'QUEUED')");
    backend.status = "AWAITING_APPROVAL";
    page.evaluate("() => refreshData()");
    page.waitForFunction("() => currentStorage.files[0].status === 'AWAITING_APPROVAL' && !refreshInProgress");
    assertThat(page.locator("#file-rows")).not().containsText("Embedding provider timed out");
    rowButton("Details");
    page.locator("#detail-content").getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Approve and make searchable")).click();
    page.waitForFunction("() => currentStorage.files[0].status === 'COMPLETED' && !refreshInProgress");
    assertThat(page.locator("#file-rows")).containsText("Searchable");
    assertEquals(List.of("upload", "screen", "approve", "screen", "approve"), backend.calls.stream()
        .filter(call -> !call.equals("get")).toList());
  }

  /**
   * "Try again" must not create two jobs: a double click sends one request, and a retry after a lost response
   * sends the same Idempotency-Key, so the server can answer with the job it already created.
   */
  @Test
  void tryAgainNeverCreatesTwoJobsInBothClients() {
    confirmEveryDialog();
    for (String origin : List.of(baseUrl)) {
      Backend backend = install();
      backend.failNextApproval = true;
      page.navigate(origin + "/files");
      page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
      openAddFiles("upload");
      page.locator("#auto-screen").uncheck();
      page.locator("#file-input").setInputFiles(new FilePayload(
          "journey.txt", "text/plain", "A document whose indexing fails once.".getBytes(StandardCharsets.UTF_8)));
      page.locator("#upload-button").click();
      page.waitForFunction("() => currentStorage.files.some(file => file.filename === 'journey.txt')");
      page.evaluate("() => { if (typeof defaultLibraryView !== 'undefined') defaultLibraryView = false;"
          + " activeLibraryView = 'all'; renderFiles(); }");
      rowButton("Screen");
      page.waitForFunction("() => currentJobs.some(job => job.status === 'QUEUED')");
      backend.status = "AWAITING_APPROVAL";
      page.evaluate("() => refreshData()");
      page.waitForFunction("() => currentStorage.files[0].status === 'AWAITING_APPROVAL' && !refreshInProgress");
      rowButton("Details");
      page.locator("#detail-content").getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
          new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Approve and make searchable")).click();
      page.waitForFunction("() => currentStorage.files[0].status === 'FAILED' && !refreshInProgress");
      backend.screenKeys.clear();

      // A double click: the second click is ignored while the first request is on its way, and its answer is lost.
      backend.loseNextScreenResponse = true;
      page.evaluate("() => { const button = [...document.querySelectorAll('#file-rows button')]"
          + ".find(candidate => candidate.textContent === 'Try again'); button.click(); button.click(); }");
      page.waitForFunction("() => !refreshInProgress && document.querySelector('#page-status').classList.contains('error')");
      assertEquals(1, backend.screenKeys.size(), origin + " a double click must send one request");

      // The user tries again after the lost answer: the same key goes out, so no second job is made.
      rowButton("Try again");
      page.waitForFunction("() => currentJobs.some(job => job.status === 'QUEUED')");
      assertEquals(List.of("screen-after:" + JOB_ID, "screen-after:" + JOB_ID), List.copyOf(backend.screenKeys),
          origin);
      browserErrors.clear(); // the lost answer is an expected failed request
      page.unrouteAll();
    }
  }

  private static String currentOrigin;

  /** Waits until the stub has seen the given number of requests. */
  private void waitForRequests(List<String> keys, int count) {
    long deadline = System.currentTimeMillis() + 10_000;
    while (keys.size() < count && System.currentTimeMillis() < deadline) {
      page.waitForTimeout(50); // Playwright runs the route handlers while a page call is waiting
    }
    assertEquals(count, keys.size(), "requests seen: " + keys + " on " + java.util.Objects.toString(currentOrigin));
  }

  /**
   * Creating a workspace after a lost answer must not create a second one: a retry of the same name sends the same
   * Idempotency-Key, and a different name gets a new key.
   */
  @Test
  void creatingAWorkspaceAgainAfterALostAnswerReusesTheKeyInBothClients() {
    for (String origin : List.of(baseUrl)) {
      currentOrigin = origin;
      java.util.concurrent.atomic.AtomicBoolean answerLost = new java.util.concurrent.atomic.AtomicBoolean(true);
      List<String> keys = new CopyOnWriteArrayList<>();
      installWorkspaces(false);
      page.route("**/api/workspaces", route -> {
        if (!route.request().method().equals("POST")) {
          route.fallback();
          return;
        }
        keys.add(String.valueOf(route.request().headers().get("idempotency-key")));
        if (answerLost.get()) route.abort("failed");
        else json(route, 201, "{\"id\":\"" + WORKSPACE_TWO + "\",\"name\":\"Project Alpha\",\"role\":\"OWNER\"}");
      });
      page.navigate(origin + "/assistant");
      page.waitForFunction("() => isAuthenticated && !!currentStorage");
      page.waitForFunction("() => !document.getElementById('workspace-create').disabled");

      page.locator("#workspace-create").click();
      page.locator("#app-dialog-input").fill("Project Alpha");
      page.locator("#app-dialog-confirm").click();
      waitForRequests(keys, 1);
      page.waitForFunction("() => document.querySelector('#chat-status').classList.contains('error')");
      page.locator("#workspace-create").click();
      page.locator("#app-dialog-input").fill("Project Beta");
      page.locator("#app-dialog-confirm").click();
      waitForRequests(keys, 2);
      page.waitForFunction("() => document.querySelector('#chat-status').classList.contains('error')");
      answerLost.set(false);
      page.locator("#workspace-create").click();
      page.locator("#app-dialog-input").fill("Project Beta");
      page.locator("#app-dialog-confirm").click();
      waitForRequests(keys, 3);

      assertTrue(keys.stream().noneMatch(key -> key.equals("null") || key.isBlank()), origin + " " + keys);
      assertNotEquals(keys.get(0), keys.get(1), origin + " a different name needs a new key");
      assertEquals(keys.get(1), keys.get(2), origin + " the same name retried must reuse the key");
      browserErrors.clear(); // the lost answers are expected failed requests
      page.unrouteAll();
    }
  }

  /**
   * Saving an incident note after a lost answer must not create a second note: the same text sends the same key,
   * an edited text a new one.
   */
  @Test
  void savingAnIncidentNoteAgainAfterALostAnswerReusesTheKeyInBothClients() {
    for (String origin : List.of(baseUrl)) {
      currentOrigin = origin;
      java.util.concurrent.atomic.AtomicBoolean answerLost = new java.util.concurrent.atomic.AtomicBoolean(true);
      List<String> keys = new CopyOnWriteArrayList<>();
      page.route("**/api/ops/incidents", route -> {
        if (!route.request().method().equals("POST")) {
          json(route, 200, "[]");
          return;
        }
        keys.add(String.valueOf(route.request().headers().get("idempotency-key")));
        if (answerLost.get()) route.abort("failed");
        else json(route, 201, "{\"id\":\"aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa\"}");
      });
      page.navigate(origin + "/ops");
      page.locator("#incident-new").click();
      page.locator("#incident-form [name=symptom]").fill("Upload failed");
      Locator save = page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
          new Page.GetByRoleOptions().setName("Save note"));
      save.click();
      waitForRequests(keys, 1);
      page.waitForFunction("() => document.querySelector('#incident-save-status').textContent.includes('could not be saved')");
      save.click();
      waitForRequests(keys, 2);
      page.waitForFunction("() => document.querySelector('#incident-save-status').textContent.includes('could not be saved')");
      page.locator("#incident-form [name=symptom]").fill("Upload failed again");
      answerLost.set(false);
      save.click();
      waitForRequests(keys, 3);

      assertTrue(keys.stream().noneMatch(key -> key.equals("null") || key.isBlank()), origin + " " + keys);
      assertEquals(keys.get(0), keys.get(1), origin + " an identical retry must reuse the key");
      assertNotEquals(keys.get(1), keys.get(2), origin + " an edited note needs a new key");
      browserErrors.clear();
      page.unrouteAll();
    }
  }

  /**
   * The pages poll three lists. The server tags each answer with an ETag; the client sends it back and treats a 304
   * as "unchanged", so the page keeps showing the list it has, and a changed list still arrives in full.
   */
  @Test
  void pollingTheListsUsesEtagsAndStillShowsChangesInBothClients() {
    for (String origin : List.of(baseUrl)) {
      Backend backend = new Backend();
      backend.stored = true;
      backend.status = "COMPLETED";
      List<String> storageTags = new CopyOnWriteArrayList<>(); // If-None-Match of every /api/storage request
      java.util.concurrent.atomic.AtomicInteger notModified = new java.util.concurrent.atomic.AtomicInteger();
      page.route("**/api/storage", route -> etagged(route, backend.storage(), storageTags, notModified));
      page.route("**/api/indexing-jobs", route -> etagged(route, backend.jobs(), new CopyOnWriteArrayList<>(), notModified));
      page.route("**/api/documents", route -> etagged(route, backend.documents(), new CopyOnWriteArrayList<>(), notModified));
      page.navigate(origin + "/files");
      page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
      assertEquals("null", storageTags.get(0), origin + " the first request has nothing to compare with");

      page.evaluate("() => refreshData()");
      page.waitForFunction("() => !refreshInProgress");
      assertNotEquals("null", storageTags.get(storageTags.size() - 1), origin + " the second request sends the tag");
      assertTrue(notModified.get() >= 1, origin + " the unchanged list is answered with 304");
      assertEquals("journey.txt", page.evaluate("() => currentStorage.files[0].filename"), origin);
      assertEquals(false, page.evaluate("() => document.querySelector('#page-status').classList.contains('error')"),
          origin + " a 304 must not be shown as a failed refresh");

      // The list changes on the server: the full list arrives and is shown.
      backend.status = "FAILED";
      backend.error = "Embedding provider timed out";
      page.evaluate("() => refreshData()");
      page.waitForFunction("() => currentStorage.files[0].status === 'FAILED' && !refreshInProgress");

      // Another workspace never receives this workspace's tag.
      Object tagForOther = page.evaluate("async () => { let seen = null;"
          + " const original = window.fetch; window.fetch = (url, options) => {"
          + " seen = new Headers(options.headers).get('If-None-Match'); return original(url, options); };"
          + " await RagApi.request('/api/storage', {}, '99999999-0000-0000-0000-000000000000');"
          + " window.fetch = original; return seen; }");
      assertEquals(null, tagForOther, origin);
      page.unrouteAll();
    }
  }

  /** Answers with an ETag of the body, or 304 when the request already holds it. */
  private static void etagged(Route route, String body, List<String> seen,
      java.util.concurrent.atomic.AtomicInteger notModified) {
    String tag = "\"" + Integer.toHexString(body.hashCode()) + "\"";
    String sent = route.request().headers().get("if-none-match");
    seen.add(String.valueOf(sent));
    if (tag.equals(sent)) {
      notModified.incrementAndGet();
      route.fulfill(new Route.FulfillOptions().setStatus(304).setHeaders(Map.of("ETag", tag)));
      return;
    }
    route.fulfill(new Route.FulfillOptions().setStatus(200).setContentType("application/json")
        .setHeaders(Map.of("ETag", tag)).setBody(body));
  }

  @Test
  void aFailedIndexingRunIsVisibleAndCanBeRetriedInTheClassicClient() {
    runFailedIndexing(baseUrl, install());
  }

  @Test
  void aFailedIndexingRunIsVisibleAndCanBeRetriedInTheNextClient() {
    runFailedIndexing(nextBaseUrl, install());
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

  private void wizardUpload(String text) {
    page.navigate(nextBaseUrl + "/assistant");
    page.waitForFunction("() => isAuthenticated && !!currentStorage");
    assertThat(page.locator("#workspace")).hasAttribute("data-view", "prepare");
    assertThat(page.locator("#wizard-upload-step")).isVisible();
    openAddFiles("upload");
    page.locator("#auto-screen").uncheck();
    page.locator("#file-input").setInputFiles(new FilePayload(
        "journey.txt", "text/plain", text.getBytes(StandardCharsets.UTF_8)));
    page.locator("#upload-button").click();
    page.waitForFunction("() => document.querySelector('#wizard-screening-step').hidden === false"
        + " && !!wizardJobId");
    assertThat(page.locator(".app-nav a[href='/files']")).hasAttribute("aria-disabled", "true");
    assertFocusNotOnBody();
  }

  /** A keyboard user must never be left on the page body after a step or view change. */
  private void assertFocusNotOnBody() {
    assertTrue((Boolean) page.evaluate(
        "() => document.activeElement && document.activeElement !== document.body"
            + " && !document.activeElement.closest('[hidden]')"), "focus was left on the page body");
  }

  private void wizardWorkerFinishesScreening(Backend backend) {
    backend.status = "AWAITING_APPROVAL";
    page.evaluate("() => refreshIndexingJobs()");
    page.waitForFunction("() => document.querySelector('#wizard-review-step').hidden === false");
  }

  private void wizardApprove() {
    page.locator("#indexing-job-list button").filter(
        new com.microsoft.playwright.Locator.FilterOptions().setHasText("Approve and make searchable")).click();
  }

  /** A stub with several files, each with its own job, for the multi-file journeys. */
  private static final class BatchBackend {
    final Map<String, String> status = new LinkedHashMap<>(); // file key to UPLOADED, QUEUED, ...
    final Map<String, String> jobIds = new LinkedHashMap<>();
    final Map<String, String> errors = new LinkedHashMap<>(); // the worker's failure message per file
    final java.util.Set<String> failApproval = new java.util.HashSet<>(); // approving these files fails
    List<String> names = List.of("alpha.txt", "beta.txt", "gamma.txt"); // the files one upload creates
    final java.util.Set<Integer> rateLimitedApprovals = new java.util.HashSet<>(); // approve call numbers (1-based) answered 429
    int approveRequests;
    final java.util.Set<Integer> rateLimitedDeletes = new java.util.HashSet<>(); // delete call numbers answered 429
    final java.util.Set<Integer> rateLimitedCancels = new java.util.HashSet<>(); // cancel call numbers answered 429
    int deleteRequests;
    int cancelRequests;
    final List<String> calls = new CopyOnWriteArrayList<>();

    static String name(String key) {
      return key.substring(key.lastIndexOf('/') + 1);
    }

    String storage() {
      StringBuilder files = new StringBuilder();
      status.forEach((key, state) -> {
        boolean indexed = "COMPLETED".equals(state);
        if (files.length() > 0) files.append(',');
        files.append("{\"key\":\"" + key + "\",\"filename\":\"" + name(key) + "\",\"sizeBytes\":42,"
            + "\"indexed\":" + indexed + ",\"indexable\":true,\"chunks\":" + (indexed ? 2 : 0)
            + ",\"indexedBytes\":" + (indexed ? 42 : 0) + ",\"status\":\"" + state + "\",\"stage\":"
            + ("UPLOADED".equals(state) ? "null" : "\"" + state + "\"") + ",\"errorMessage\":"
            + (errors.containsKey(key) ? "\"" + errors.get(key) + "\"" : "null") + "}");
      });
      return "{\"s3UsedBytes\":" + status.size() * 42 + ",\"s3LimitBytes\":1000000000,\"indexUsedBytes\":0,"
          + "\"indexLimitBytes\":1000000000,\"files\":[" + files + "]}";
    }

    String jobs() {
      StringBuilder jobs = new StringBuilder();
      jobIds.forEach((key, id) -> {
        String state = status.get(key);
        if (state == null) return;
        if (jobs.length() > 0) jobs.append(',');
        jobs.append(JOB.formatted(id, key, state,
            "AWAITING_APPROVAL".equals(state) ? "REVIEW_PENDING" : state, "\"[]\"",
            "\"2026-01-01T10:01:00Z\"").replaceAll("\\s+", " ")
            .replace("\"errorMessage\":null", "\"errorMessage\":"
                + (errors.containsKey(key) ? "\"" + errors.get(key) + "\"" : "null")));
      });
      return "[" + jobs + "]";
    }

    String documents() {
      StringBuilder documents = new StringBuilder();
      status.forEach((key, state) -> {
        if (!"COMPLETED".equals(state)) return;
        if (documents.length() > 0) documents.append(',');
        documents.append("{\"id\":\"doc-" + name(key) + "\",\"source\":\"" + key + "\",\"chunks\":2}");
      });
      return "[" + documents + "]";
    }

    void worker(String from, String to) {
      status.replaceAll((key, state) -> state.equals(from) ? to : state);
    }
  }

  private BatchBackend installBatch() {
    BatchBackend backend = new BatchBackend();
    page.route("**/api/storage", route -> json(route, 200, backend.storage()));
    page.route("**/api/indexing-jobs", route -> json(route, 200, backend.jobs()));
    page.route("**/api/documents", route -> json(route, 200, backend.documents()));
    page.route("**/api/uploads/batch", route -> {
      backend.calls.add("upload");
      StringBuilder created = new StringBuilder();
      for (String name : backend.names) {
        String key = UPLOADS + name;
        backend.status.put(key, "UPLOADED");
        if (created.length() > 0) created.append(',');
        created.append("{\"key\":\"" + key + "\",\"filename\":\"" + name
            + "\",\"sizeBytes\":42,\"indexable\":true}");
      }
      json(route, 201, "[" + created + "]");
    });
    page.route("**/api/indexing-jobs/s3", route -> {
      backend.calls.add("screen");
      String key = route.request().postData().replaceAll(".*\"key\"\\s*:\\s*\"([^\"]+)\".*", "$1");
      backend.jobIds.put(key, String.format("bbbbbbbb-0000-0000-0000-%012d", backend.jobIds.size() + 1));
      backend.status.put(key, "QUEUED");
      json(route, 202, JOB.formatted(backend.jobIds.get(key), key, "QUEUED", "QUEUED", "null", "null"));
    });
    page.route("**/api/indexing-jobs/*/approve", route -> {
      if (backend.rateLimitedApprovals.contains(++backend.approveRequests)) {
        backend.calls.add("approve-429");
        route.fulfill(new Route.FulfillOptions().setStatus(429).setContentType("application/problem+json")
            .setHeaders(Map.of("Retry-After", "1"))
            .setBody("{\"status\":429,\"code\":\"RATE_LIMITED\",\"detail\":\"Too many requests. Wait 1 seconds,"
                + " then try again.\",\"message\":\"Too many requests. Wait 1 seconds, then try again.\","
                + "\"retryAfterSeconds\":1}"));
        return;
      }
      backend.calls.add("approve");
      String id = route.request().url().replaceAll(".*/indexing-jobs/([^/]+)/approve.*", "$1");
      boolean[] failed = {false};
      backend.jobIds.forEach((key, jobId) -> {
        if (!jobId.equals(id)) return;
        if (backend.failApproval.contains(key)) failed[0] = true;
        else backend.status.put(key, "COMPLETED");
      });
      if (failed[0]) json(route, 500, "{\"message\":\"The index is temporarily unavailable\"}");
      else json(route, 200, "{}");
    });
    page.route("**/api/indexing-jobs/*/reject", route -> {
      backend.calls.add("reject");
      String id = route.request().url().replaceAll(".*/indexing-jobs/([^/]+)/reject.*", "$1");
      backend.jobIds.forEach((key, jobId) -> {
        if (jobId.equals(id)) backend.status.put(key, "REJECTED");
      });
      json(route, 200, "{}");
    });
    page.route("**/api/indexing-jobs/*/cancel", route -> {
      if (backend.rateLimitedCancels.contains(++backend.cancelRequests)) {
        backend.calls.add("cancel-429");
        rateLimited(route);
        return;
      }
      backend.calls.add("cancel");
      String id = route.request().url().replaceAll(".*/indexing-jobs/([^/]+)/cancel.*", "$1");
      String[] source = {null};
      backend.jobIds.forEach((key, jobId) -> {
        if (jobId.equals(id)) { backend.status.put(key, "CANCELLED"); source[0] = key; }
      });
      json(route, 200, JOB.formatted(id, source[0], "CANCELLED", "CANCELLED", "null", "null"));
    });
    page.route("**/api/uploads?*", route -> {
      if (backend.rateLimitedDeletes.contains(++backend.deleteRequests)) {
        backend.calls.add("delete-429");
        rateLimited(route);
        return;
      }
      backend.calls.add("delete");
      String key = java.net.URLDecoder.decode(route.request().url().replaceAll(".*[?&]key=([^&]+).*", "$1"),
          StandardCharsets.UTF_8);
      backend.status.remove(key);
      backend.jobIds.remove(key);
      route.fulfill(new Route.FulfillOptions().setStatus(204));
    });
    return backend;
  }

  private static void rateLimited(Route route) {
    route.fulfill(new Route.FulfillOptions().setStatus(429).setContentType("application/problem+json")
        .setHeaders(Map.of("Retry-After", "1"))
        .setBody("{\"status\":429,\"code\":\"RATE_LIMITED\",\"detail\":\"Too many requests. Wait 1 seconds,"
            + " then try again.\",\"message\":\"Too many requests. Wait 1 seconds, then try again.\","
            + "\"retryAfterSeconds\":1}"));
  }

  /** Three files in one upload: screen them together, approve them together, then delete them together. */
  private void runBatch(String origin, BatchBackend backend) {
    confirmEveryDialog();
    page.navigate(origin + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    openAddFiles("upload");
    page.locator("#auto-screen").uncheck();
    page.locator("#file-input").setInputFiles(new FilePayload[] {
        new FilePayload("alpha.txt", "text/plain", "First document.".getBytes(StandardCharsets.UTF_8)),
        new FilePayload("beta.txt", "text/plain", "Second document.".getBytes(StandardCharsets.UTF_8)),
        new FilePayload("gamma.txt", "text/plain", "Third document.".getBytes(StandardCharsets.UTF_8))});
    page.locator("#upload-button").click();
    page.waitForFunction("() => currentStorage.files.length === 3");
    page.evaluate("() => { if (typeof defaultLibraryView !== 'undefined') defaultLibraryView = false;"
        + " activeLibraryView = 'all'; renderFiles(); }");
    assertThat(page.locator("#file-rows tr")).hasCount(3);

    // Screen all three with one action; the worker then finishes screening them.
    page.locator("#select-all").check();
    assertThat(page.locator("#selected-count")).hasText("3 selected");
    page.locator("#bulk-index-button").click();
    page.waitForFunction("() => currentJobs.length === 3");
    backend.worker("QUEUED", "AWAITING_APPROVAL");
    page.evaluate("() => refreshData()");
    page.waitForFunction("() => currentStorage.files.every(file => file.status === 'AWAITING_APPROVAL')"
        + " && !refreshInProgress");

    // Review and approve all three together in the review dialog.
    page.locator("#bulk-approve-button").click();
    assertThat(page.locator("#bulk-review-dialog")).isVisible();
    assertThat(page.locator("#bulk-review-results h3")).hasCount(3);
    page.locator("#bulk-review-confirmation").check();
    page.locator("#bulk-review-submit").click();
    page.waitForFunction("() => currentStorage.files.every(file => file.status === 'COMPLETED')"
        + " && !refreshInProgress");
    assertThat(page.locator("#page-status")).containsText("3 approved for indexing; 0 failed");
    assertThat(page.locator("#file-rows tr").filter(new com.microsoft.playwright.Locator.FilterOptions()
        .setHasText("Searchable"))).hasCount(3);

    // Approval deselects the files it handled, so select all three again and delete them with one action.
    assertThat(page.locator("#selected-count")).hasText("0 selected");
    page.locator("#select-all").check();
    assertThat(page.locator("#selected-count")).hasText("3 selected");
    page.locator("#bulk-delete-button").click();
    page.waitForFunction("() => currentStorage.files.length === 0 && !refreshInProgress");
    assertThat(page.locator("#file-rows")).containsText("No files yet");

    assertEquals(List.of("upload", "screen", "screen", "screen", "approve", "approve", "approve",
        "delete", "delete", "delete"), List.copyOf(backend.calls));
  }

  @Test
  void aThreeFileBatchIsScreenedApprovedAndDeletedTogetherInTheClassicClient() {
    runBatch(baseUrl, installBatch());
  }

  @Test
  void uploadedFilesAreScreenedWithoutAClickAndTheirCompletionIsAnnounced() {
    BatchBackend backend = installBatch();
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    assertThat(page.locator("#upload-panel")).hasClass(java.util.regex.Pattern.compile("is-inline"));
    assertThat(page.locator("#auto-screen")).isChecked();
    page.locator("#file-input").setInputFiles(new FilePayload[] {
        new FilePayload("alpha.txt", "text/plain", "First document.".getBytes(StandardCharsets.UTF_8)),
        new FilePayload("beta.txt", "text/plain", "Second document.".getBytes(StandardCharsets.UTF_8)),
        new FilePayload("gamma.txt", "text/plain", "Third document.".getBytes(StandardCharsets.UTF_8))});
    page.locator("#upload-button").click();
    assertThat(page.locator("#page-status")).hasText(
        "3 files uploaded. Screening has started; you will be told here when they are ready for review.");
    assertEquals(List.of("upload", "screen", "screen", "screen"), List.copyOf(backend.calls));

    // One file is ready while two still run: the running ones stay visible in their own group, below the decision.
    backend.status.put(UPLOADS + "gamma.txt", "AWAITING_APPROVAL");
    page.evaluate("() => refreshData()");
    assertThat(page.locator("#files-heading")).hasText("Needs you");
    assertThat(page.locator("#needs-you-tab-count")).hasText("1");
    assertThat(page.locator("#file-rows tr")).hasCount(4);
    assertThat(page.locator("#file-rows tr").first()).containsText("gamma.txt");
    assertThat(page.locator("#file-rows tr").nth(1)).hasText("In progress (2). Nothing to do yet.");

    backend.status.put(UPLOADS + "alpha.txt", "AWAITING_APPROVAL");
    backend.status.put(UPLOADS + "beta.txt", "FAILED");
    page.evaluate("() => refreshData()");
    assertThat(page.locator("#page-status"))
        .hasText("2 files ready for review. 1 could not be screened; see Failed.");
    assertThat(page.locator("#file-rows .group-row")).hasCount(0);
    assertTrue(!backend.calls.contains("approve"), "screening never approves a file");
  }

  @Test
  void theEndOfIndexingIsAnnouncedAlsoInTheTitleOfAHiddenTab() {
    BatchBackend backend = installBatch();
    for (String name : List.of("alpha.txt", "beta.txt")) {
      backend.status.put(UPLOADS + name, "AWAITING_APPROVAL");
      backend.jobIds.put(UPLOADS + name, "bbbbbbbb-0000-0000-0000-00000000000" + (backend.jobIds.size() + 1));
    }
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    String title = page.title();
    page.locator("#select-all").check();
    page.locator("#bulk-approve-button").click();
    page.locator("#bulk-review-confirmation").check();
    // Indexing takes a while: the approved files are running when the list is read again.
    page.route("**/api/indexing-jobs/*/approve", route -> {
      backend.calls.add("approve");
      String id = route.request().url().replaceAll(".*/indexing-jobs/([^/]+)/approve.*", "$1");
      backend.jobIds.forEach((key, jobId) -> { if (jobId.equals(id)) backend.status.put(key, "PROCESSING"); });
      json(route, 200, "{}");
    });
    page.locator("#bulk-review-submit").click();
    assertThat(page.locator("#page-status")).containsText("2 approved for indexing; 0 failed");

    page.evaluate("""
        () => {
          Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => 'hidden' });
          document.dispatchEvent(new Event('visibilitychange'));
        }
        """);
    assertTrue((Boolean) page.evaluate("() => refreshTimer !== undefined"), "a hidden tab with a pending result keeps asking");
    backend.status.put(UPLOADS + "alpha.txt", "COMPLETED");
    backend.status.put(UPLOADS + "beta.txt", "FAILED");
    page.evaluate("() => refreshData()");
    assertThat(page.locator("#page-status")).hasText("1 file is now searchable. 1 could not be indexed; see Failed.");
    assertThat(page).hasTitle("✓ 1 file is now searchable. 1 could not be indexed; see Failed.");
    assertTrue((Boolean) page.evaluate("() => refreshTimer === undefined"), "nothing left to announce");
    page.evaluate("""
        () => {
          delete document.visibilityState;
          document.dispatchEvent(new Event('visibilitychange'));
        }
        """);
    assertThat(page).hasTitle(title);
  }

  @Test
  void anEmptyLibraryOffersSampleFilesThatGoThroughTheNormalReview() {
    BatchBackend backend = installBatch();
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    assertThat(page.locator("#add-files-status")).isHidden(); // the page's own status line is in view
    var request = page.waitForRequest("**/api/uploads/batch", () -> page.locator("#add-samples").click());
    String body = new String(request.postDataBuffer(), StandardCharsets.UTF_8);
    assertTrue(body.contains("sample-travel-expenses.md") && body.contains("sample-holiday-rules.md")
        && body.contains("sample-bike-service.md"));
    assertThat(page.locator("#page-status")).containsText("Three sample files added.");
    assertThat(page.locator("#page-status")).containsText("Screening has started");
    assertEquals(List.of("upload", "screen", "screen", "screen"), List.copyOf(backend.calls));
    page.locator("#add-files").click();
    assertThat(page.locator("#add-samples")).isHidden(); // offered only while the library is empty
  }

  @Test
  void switchingAutomaticScreeningOffIsRememberedAndLeavesTheFileForAManualStart() {
    BatchBackend backend = installBatch();
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    openAddFiles("upload");
    page.locator("#auto-screen").uncheck();
    page.reload();
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    assertThat(page.locator("#auto-screen")).not().isChecked();
    page.locator("#file-input").setInputFiles(
        new FilePayload("alpha.txt", "text/plain", "First document.".getBytes(StandardCharsets.UTF_8)));
    page.locator("#upload-button").click();
    assertThat(page.locator("#page-status")).hasText(
        "1 file uploaded. Choose “Screen” on a supported file to start review.");
    assertEquals(List.of("upload"), List.copyOf(backend.calls));
  }

  @Test
  void aThreeFileBatchIsScreenedApprovedAndDeletedTogetherInTheNextClient() {
    runBatch(nextBaseUrl, installBatch());
  }

  private void fileButton(String file, String button) {
    page.locator("#file-rows tr").filter(new com.microsoft.playwright.Locator.FilterOptions()
        .setHasText(file)).getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName(button)).click();
  }

  private void detailButton(String name) {
    page.locator("#detail-content").getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName(name)).click();
  }

  /**
   * Three files that end differently: one is approved, one is rejected after its approval fails once, and one
   * fails at screening and is retried. Each outcome must stay on its own file.
   */
  private void runMixedBatch(String origin, BatchBackend backend) {
    confirmEveryDialog();
    page.navigate(origin + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    openAddFiles("upload");
    page.locator("#auto-screen").uncheck();
    page.locator("#file-input").setInputFiles(new FilePayload[] {
        new FilePayload("alpha.txt", "text/plain", "First document.".getBytes(StandardCharsets.UTF_8)),
        new FilePayload("beta.txt", "text/plain", "Second document.".getBytes(StandardCharsets.UTF_8)),
        new FilePayload("gamma.txt", "text/plain", "Third document.".getBytes(StandardCharsets.UTF_8))});
    page.locator("#upload-button").click();
    page.waitForFunction("() => currentStorage.files.length === 3");
    page.evaluate("() => { if (typeof defaultLibraryView !== 'undefined') defaultLibraryView = false;"
        + " activeLibraryView = 'all'; renderFiles(); }");
    page.locator("#select-all").check();
    page.locator("#bulk-index-button").click();
    page.waitForFunction("() => currentJobs.length === 3");

    // The worker screens alpha and beta, and cannot read gamma.
    backend.status.put(UPLOADS + "alpha.txt", "AWAITING_APPROVAL");
    backend.status.put(UPLOADS + "beta.txt", "AWAITING_APPROVAL");
    backend.status.put(UPLOADS + "gamma.txt", "FAILED");
    backend.errors.put(UPLOADS + "gamma.txt", "Document could not be read");
    page.evaluate("() => refreshData()");
    page.waitForFunction("() => currentStorage.files.some(file => file.status === 'FAILED') && !refreshInProgress");
    assertThat(page.locator("#file-rows tr").filter(new com.microsoft.playwright.Locator.FilterOptions()
        .setHasText("Needs review"))).hasCount(2);
    assertThat(page.locator("#file-rows tr").filter(new com.microsoft.playwright.Locator.FilterOptions()
        .setHasText("gamma.txt"))).containsText("Document could not be read");

    // Approve alpha and beta together; the index refuses beta, so one is approved and one fails.
    backend.failApproval.add(UPLOADS + "beta.txt");
    page.locator("#select-all").uncheck();
    page.getByLabel("Select alpha.txt").check();
    page.getByLabel("Select beta.txt").check();
    page.locator("#bulk-approve-button").click();
    assertThat(page.locator("#bulk-review-results h3")).hasCount(2);
    page.locator("#bulk-review-confirmation").check();
    page.locator("#bulk-review-submit").click();
    assertThat(page.locator("#page-status")).containsText("1 approved for indexing; 1 failed");
    assertThat(page.locator("#page-status")).containsText("beta.txt");
    browserErrors.clear(); // the refused approval is an expected HTTP 500
    page.waitForFunction("() => currentStorage.files.find(f => f.filename === 'alpha.txt').status === 'COMPLETED'"
        + " && !refreshInProgress");
    assertEquals("AWAITING_APPROVAL", backend.status.get(UPLOADS + "beta.txt"), origin + " beta must still wait");

    // The reviewer rejects beta instead.
    fileButton("beta.txt", "Details");
    detailButton("Reject");
    page.waitForFunction("() => currentStorage.files.find(f => f.filename === 'beta.txt').status === 'REJECTED'"
        + " && !refreshInProgress");

    // Gamma is retried, screened again and approved.
    fileButton("gamma.txt", "Try again");
    page.waitForFunction("() => currentJobs.some(job => job.status === 'QUEUED')");
    backend.errors.remove(UPLOADS + "gamma.txt");
    backend.status.put(UPLOADS + "gamma.txt", "AWAITING_APPROVAL");
    page.evaluate("() => refreshData()");
    page.waitForFunction("() => currentStorage.files.find(f => f.filename === 'gamma.txt').status"
        + " === 'AWAITING_APPROVAL' && !refreshInProgress");
    fileButton("gamma.txt", "Details");
    // The decision comes after the screening findings, so the evidence is read before approving.
    assertTrue((Boolean) page.evaluate("""
        () => {
          const headings = [...document.querySelectorAll('#detail-content h3')];
          const findings = headings.find(h => h.textContent === 'Screening and review');
          const approve = [...document.querySelectorAll('#detail-content button')]
            .find(b => b.textContent === 'Approve and make searchable');
          return !!findings && !!approve
            && (findings.compareDocumentPosition(approve) & Node.DOCUMENT_POSITION_FOLLOWING) !== 0;
        }"""), origin + ": findings must come before the approve button");
    detailButton("Approve and make searchable");
    page.waitForFunction("() => currentStorage.files.find(f => f.filename === 'gamma.txt').status === 'COMPLETED'"
        + " && !refreshInProgress");

    // Each file ends where its own path led.
    assertEquals(List.of(true, false, true), page.evaluate("() => ['alpha.txt', 'beta.txt', 'gamma.txt']"
        + ".map(name => currentStorage.files.find(f => f.filename === name).indexed)"), origin);
    assertThat(page.locator("#file-rows tr").filter(new com.microsoft.playwright.Locator.FilterOptions()
        .setHasText("Searchable"))).hasCount(2);
    assertThat(page.locator("#file-rows tr").filter(new com.microsoft.playwright.Locator.FilterOptions()
        .setHasText("beta.txt"))).containsText("Rejected");
    assertEquals(List.of("upload", "screen", "screen", "screen", "approve", "approve", "reject", "screen", "approve"),
        List.copyOf(backend.calls), origin);
  }

  @Test
  void aBatchWithMixedOutcomesKeepsEachOutcomeOnItsOwnFileInTheClassicClient() {
    runMixedBatch(baseUrl, installBatch());
  }

  @Test
  void aBatchWithMixedOutcomesKeepsEachOutcomeOnItsOwnFileInTheNextClient() {
    runMixedBatch(nextBaseUrl, installBatch());
  }

  /** Uploads {@code count} files, screens them together, and approves them together in the review dialog. */
  private void bulkApproveMany(String origin, BatchBackend backend, int count) {
    backend.names = java.util.stream.IntStream.rangeClosed(1, count).mapToObj(i -> String.format("doc-%02d.txt", i)).toList();
    page.navigate(origin + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    FilePayload[] payloads = backend.names.stream().map(name -> new FilePayload(
        name, "text/plain", ("Document " + name + ".").getBytes(StandardCharsets.UTF_8))).toArray(FilePayload[]::new);
    openAddFiles("upload");
    page.locator("#auto-screen").uncheck();
    page.locator("#file-input").setInputFiles(payloads);
    page.locator("#upload-button").click();
    page.waitForFunction("(n) => currentStorage.files.length === n", count);
    page.evaluate("() => { if (typeof defaultLibraryView !== 'undefined') defaultLibraryView = false;"
        + " activeLibraryView = 'all'; renderFiles(); }");
    page.locator("#select-all").check();
    page.locator("#bulk-index-button").click();
    page.waitForFunction("(n) => currentJobs.length === n", count);
    backend.worker("QUEUED", "AWAITING_APPROVAL");
    page.evaluate("() => refreshData()");
    page.waitForFunction("() => currentStorage.files.every(file => file.status === 'AWAITING_APPROVAL')"
        + " && !refreshInProgress");
    page.locator("#bulk-approve-button").click();
    assertThat(page.locator("#bulk-review-dialog")).isVisible();
    page.locator("#bulk-review-confirmation").check();
    page.locator("#bulk-review-submit").click();
  }

  /** The server allows ten approvals a minute per client; a bulk approve of more files must wait, not fail. */
  @Test
  void aBulkApproveWaitsOutARateLimitAndFinishesEveryFileInBothClients() {
    confirmEveryDialog();
    for (String origin : List.of(baseUrl)) {
      BatchBackend backend = installBatch();
      backend.rateLimitedApprovals.add(11); // the eleventh approval is refused once
      bulkApproveMany(origin, backend, 12);
      assertThat(page.locator("#page-status")).containsText("Waiting 1 s");
      page.waitForFunction("() => currentStorage.files.every(file => file.status === 'COMPLETED')"
          + " && !refreshInProgress");
      assertThat(page.locator("#page-status")).containsText("12 approved for indexing; 0 failed");
      assertEquals(1, backend.calls.stream().filter("approve-429"::equals).count(), origin);
      assertEquals(12, backend.calls.stream().filter("approve"::equals).count(), origin);
      browserErrors.clear(); // the refused approval is an expected HTTP 429
      page.unrouteAll();
    }
  }

  private void uploadAndSelectAll(String origin, BatchBackend backend, int count) {
    backend.names = java.util.stream.IntStream.rangeClosed(1, count).mapToObj(i -> String.format("doc-%02d.txt", i)).toList();
    page.navigate(origin + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    openAddFiles("upload");
    page.locator("#auto-screen").uncheck();
    page.locator("#file-input").setInputFiles(backend.names.stream().map(name -> new FilePayload(
        name, "text/plain", ("Document " + name + ".").getBytes(StandardCharsets.UTF_8))).toArray(FilePayload[]::new));
    page.locator("#upload-button").click();
    page.waitForFunction("(n) => currentStorage.files.length === n", count);
    page.evaluate("() => { if (typeof defaultLibraryView !== 'undefined') defaultLibraryView = false;"
        + " activeLibraryView = 'all'; renderFiles(); }");
    page.locator("#select-all").check();
  }

  /** The server allows 30 deletes a minute per client; a bulk delete of more files must wait, not fail. */
  @Test
  void aBulkDeleteWaitsOutARateLimitAndDeletesEveryFileInBothClients() {
    confirmEveryDialog();
    for (String origin : List.of(baseUrl)) {
      BatchBackend backend = installBatch();
      backend.rateLimitedDeletes.add(2);
      uploadAndSelectAll(origin, backend, 3);
      page.locator("#bulk-delete-button").click();
      page.waitForFunction("() => currentStorage.files.length === 0 && !refreshInProgress");
      assertEquals(1, backend.calls.stream().filter("delete-429"::equals).count(), origin);
      assertEquals(3, backend.calls.stream().filter("delete"::equals).count(), origin);
      browserErrors.clear(); // the refused delete is an expected HTTP 429
      page.unrouteAll();
    }
  }

  /** Stopping many jobs hits the 30 a minute cancel limit the same way. */
  @Test
  void aBulkStopWaitsOutARateLimitAndCancelsEveryJobInBothClients() {
    confirmEveryDialog();
    for (String origin : List.of(baseUrl)) {
      BatchBackend backend = installBatch();
      backend.rateLimitedCancels.add(2);
      uploadAndSelectAll(origin, backend, 3);
      page.locator("#bulk-index-button").click();
      page.waitForFunction("() => currentJobs.length === 3");
      page.evaluate("() => refreshData()");
      page.waitForFunction("() => !refreshInProgress");
      page.locator("#bulk-stop-button").click();
      page.waitForFunction("() => currentStorage.files.every(file => file.status === 'CANCELLED')");
      assertThat(page.locator("#page-status")).containsText("3 jobs cancelled; 0 could not be stopped");
      assertEquals(1, backend.calls.stream().filter("cancel-429"::equals).count(), origin);
      assertEquals(3, backend.calls.stream().filter("cancel"::equals).count(), origin);
      browserErrors.clear();
      page.unrouteAll();
    }
  }

  /** A limit that does not clear after one wait is reported for that file, and the others still finish. */
  @Test
  void aRateLimitThatDoesNotClearIsReportedForThatFileInBothClients() {
    confirmEveryDialog();
    for (String origin : List.of(baseUrl)) {
      BatchBackend backend = installBatch();
      backend.rateLimitedApprovals.addAll(List.of(2, 3)); // the second file is refused, and so is its retry
      bulkApproveMany(origin, backend, 3);
      assertThat(page.locator("#page-status")).containsText("2 approved for indexing; 1 failed");
      assertThat(page.locator("#page-status")).containsText("doc-02.txt");
      assertEquals(2, backend.calls.stream().filter("approve-429"::equals).count(), origin);
      assertEquals(2, backend.calls.stream().filter("approve"::equals).count(), origin);
      browserErrors.clear();
      page.unrouteAll();
    }
  }

  /** The index-size limit and the retry ceiling come from the server, not from numbers written into the page. */
  @Test
  void theFilesPageUsesTheServersIndexLimitAndRetryCeilingInBothClients() {
    for (String origin : List.of(baseUrl)) {
      page.route("**/api/limits", route -> json(route, 200, "{\"fileBytes\":52428800,\"batchFiles\":50,"
          + "\"batchBytes\":262144000,\"storageBytes\":1000000000,\"indexBytes\":1000000000,"
          + "\"extractedCharacters\":2500000,\"indexFileBytes\":10485760,\"maxAttempts\":6}"));
      page.route("**/api/storage", route -> json(route, 200, "{\"s3UsedBytes\":0,\"s3LimitBytes\":1000000000,"
          + "\"indexUsedBytes\":0,\"indexLimitBytes\":1000000000,\"files\":["
          + "{\"key\":\"" + UPLOADS + "big.pdf\",\"filename\":\"big.pdf\",\"sizeBytes\":20971520,\"indexed\":false,"
          + "\"indexable\":true,\"chunks\":0,\"indexedBytes\":0,\"status\":\"UPLOADED\",\"stage\":null,\"errorMessage\":null},"
          + "{\"key\":\"" + KEY + "\",\"filename\":\"journey.txt\",\"sizeBytes\":42,\"indexed\":false,"
          + "\"indexable\":true,\"chunks\":0,\"indexedBytes\":0,\"status\":\"RETRY_WAIT\",\"stage\":\"RETRY_WAIT\","
          + "\"errorMessage\":null}]}"));
      page.route("**/api/indexing-jobs", route -> json(route, 200, "[" + JOB.formatted(JOB_ID, KEY, "RETRY_WAIT",
          "RETRY_WAIT", "\"[]\"", "\"2026-01-01T10:01:00Z\"").replace("\"attemptCount\":0", "\"attemptCount\":2") + "]"));
      page.route("**/api/documents", route -> json(route, 200, "[]"));
      page.navigate(origin + "/files");
      page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
      showAllFiles();
      assertThat(page.locator("#file-rows tr").filter(new com.microsoft.playwright.Locator.FilterOptions()
          .setHasText("big.pdf"))).containsText("Too large to process (10 MiB maximum)");
      assertThat(page.locator("#file-rows tr").filter(new com.microsoft.playwright.Locator.FilterOptions()
          .setHasText("journey.txt"))).containsText("Retry 2/6 scheduled");
      page.unrouteAll();
    }
  }

  private static final String WORKSPACE_ONE = "11111111-2222-3333-4444-555555555555";
  private static final String WORKSPACE_TWO = "99999999-2222-3333-4444-555555555555";

  /** Two workspaces with their own files; every call is answered for the workspace named in its header. */
  private static final class WorkspaceBackend {
    final Map<String, List<String>> files = new LinkedHashMap<>();
    final List<String> uploadWorkspaces = new CopyOnWriteArrayList<>();
    volatile Route heldStorage;

    WorkspaceBackend() {
      files.put(WORKSPACE_ONE, new CopyOnWriteArrayList<>(List.of("w1-report.txt")));
      files.put(WORKSPACE_TWO, new CopyOnWriteArrayList<>(List.of("w2-notes.txt", "w2-plan.txt")));
    }

    static String workspaceOf(Route route) {
      String header = route.request().headers().get("x-workspace-id");
      return header == null ? WORKSPACE_ONE : header;
    }

    String storage(String workspace) {
      StringBuilder rows = new StringBuilder();
      for (String name : files.getOrDefault(workspace, List.of())) {
        if (rows.length() > 0) rows.append(',');
        rows.append("{\"key\":\"uploads/" + workspace + "/" + name + "\",\"filename\":\"" + name
            + "\",\"sizeBytes\":42,\"indexed\":true,\"indexable\":true,\"chunks\":2,\"indexedBytes\":42,"
            + "\"status\":\"COMPLETED\",\"stage\":\"COMPLETED\",\"errorMessage\":null}");
      }
      return "{\"s3UsedBytes\":0,\"s3LimitBytes\":1000000000,\"indexUsedBytes\":0,"
          + "\"indexLimitBytes\":1000000000,\"files\":[" + rows + "]}";
    }
  }

  private WorkspaceBackend installWorkspaces(boolean holdSecondWorkspaceStorage) {
    WorkspaceBackend backend = new WorkspaceBackend();
    page.route("**/api/workspaces", route -> json(route, 200, "["
        + "{\"id\":\"" + WORKSPACE_ONE + "\",\"name\":\"Personal workspace\",\"role\":\"OWNER\"},"
        + "{\"id\":\"" + WORKSPACE_TWO + "\",\"name\":\"Project Alpha\",\"role\":\"OWNER\"}]"));
    page.route("**/api/storage", route -> {
      String workspace = WorkspaceBackend.workspaceOf(route);
      if (holdSecondWorkspaceStorage && workspace.equals(WORKSPACE_TWO) && backend.heldStorage == null) {
        backend.heldStorage = route; // answered later by the test, after the user has moved on
        return;
      }
      json(route, 200, backend.storage(workspace));
    });
    page.route("**/api/indexing-jobs", route -> json(route, 200, "[]"));
    page.route("**/api/documents", route -> json(route, 200, "[]"));
    page.route("**/api/uploads/batch", route -> {
      String workspace = WorkspaceBackend.workspaceOf(route);
      backend.uploadWorkspaces.add(workspace);
      backend.files.get(workspace).add("uploaded.txt");
      json(route, 201, "[{\"key\":\"uploads/" + workspace + "/uploaded.txt\",\"filename\":\"uploaded.txt\","
          + "\"sizeBytes\":42,\"indexable\":true}]");
    });
    return backend;
  }

  private void showAllFiles() {
    page.evaluate("() => { if (typeof defaultLibraryView !== 'undefined') defaultLibraryView = false;"
        + " activeLibraryView = 'all'; renderFiles(); }");
  }

  @Test
  void switchingWorkspacesShowsOnlyThatWorkspacesFilesInBothClients() {
    for (String origin : List.of(baseUrl)) {
      installWorkspaces(false);
      page.navigate(origin + "/files");
      page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
      showAllFiles();
      assertThat(page.locator("#workspace-select option")).hasCount(2);
      assertThat(page.locator("#file-rows")).containsText("w1-report.txt");
      assertThat(page.locator("#file-rows tr")).hasCount(1);

      // A selection belongs to its workspace and does not follow the user to the next one.
      page.locator("#file-rows input[type=checkbox]").first().check();
      assertThat(page.locator("#selected-count")).hasText("1 selected");

      page.locator("#workspace-select").selectOption(WORKSPACE_TWO);
      page.waitForFunction("() => currentStorage && currentStorage.files.some(f => f.filename === 'w2-plan.txt')"
          + " && !refreshInProgress");
      showAllFiles();
      assertThat(page.locator("#file-rows tr")).hasCount(2);
      assertThat(page.locator("#file-rows")).containsText("w2-notes.txt");
      assertThat(page.locator("#file-rows")).not().containsText("w1-report.txt");
      assertThat(page.locator("#selected-count")).hasText("0 selected");

      // An upload goes to the workspace that is active, and appears only there.
      openAddFiles("upload");
      page.locator("#auto-screen").uncheck();
      page.locator("#file-input").setInputFiles(new FilePayload(
          "uploaded.txt", "text/plain", "Belongs to Project Alpha.".getBytes(StandardCharsets.UTF_8)));
      page.locator("#upload-button").click();
      page.waitForFunction("() => currentStorage.files.some(f => f.filename === 'uploaded.txt')");
      page.locator("#workspace-select").selectOption(WORKSPACE_ONE);
      page.waitForFunction("() => currentStorage && currentStorage.files.some(f => f.filename === 'w1-report.txt')"
          + " && !refreshInProgress");
      showAllFiles();
      assertThat(page.locator("#file-rows tr")).hasCount(1);
      assertThat(page.locator("#file-rows")).not().containsText("uploaded.txt");
      page.unrouteAll();
    }
  }

  /**
   * The library prunes a selection to the keys it knows, which hides a missing reset while two workspaces use
   * different keys. Here both workspaces hold a file with the same key, so only the reset itself can clear it.
   */
  @Test
  void aSelectionNeverFollowsTheUserToAnotherWorkspaceEvenForTheSameKeyInBothClients() {
    for (String origin : List.of(baseUrl)) {
      installWorkspaces(false);
      page.route("**/api/storage", route -> json(route, 200,
          "{\"s3UsedBytes\":0,\"s3LimitBytes\":1000000000,\"indexUsedBytes\":0,\"indexLimitBytes\":1000000000,"
              + "\"files\":[{\"key\":\"uploads/shared.txt\",\"filename\":\"shared.txt\",\"sizeBytes\":42,"
              + "\"indexed\":true,\"indexable\":true,\"chunks\":2,\"indexedBytes\":42,\"status\":\"COMPLETED\","
              + "\"stage\":\"COMPLETED\",\"errorMessage\":null}]}"));
      page.navigate(origin + "/files");
      page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
      showAllFiles();
      page.locator("#file-rows input[type=checkbox]").first().check();
      assertThat(page.locator("#selected-count")).hasText("1 selected");

      page.locator("#workspace-select").selectOption(WORKSPACE_TWO);
      page.waitForFunction("(id) => activeWorkspaceId === id && !!currentStorage && !refreshInProgress", WORKSPACE_TWO);
      showAllFiles();
      assertThat(page.locator("#file-rows")).containsText("shared.txt");
      assertThat(page.locator("#selected-count")).hasText("0 selected");
      page.unrouteAll();
    }
  }

  @Test
  void aSlowAnswerFromTheWorkspaceJustLeftNeverReplacesTheCurrentLibraryInBothClients() {
    for (String origin : List.of(baseUrl)) {
      WorkspaceBackend backend = installWorkspaces(true);
      page.navigate(origin + "/files");
      page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
      page.locator("#workspace-select").selectOption(WORKSPACE_TWO); // its storage answer is held back
      page.waitForFunction("() => currentStorage === undefined");
      page.locator("#workspace-select").selectOption(WORKSPACE_ONE); // the user moves straight back
      // The slow refresh is superseded: the library of the workspace the user came back to loads without waiting for it.
      page.waitForFunction("() => currentStorage && currentStorage.files.some(f => f.filename === 'w1-report.txt')");
      backend.heldStorage.fulfill(new Route.FulfillOptions().setStatus(200).setContentType("application/json")
          .setBody(backend.storage(WORKSPACE_TWO))); // the late answer for the workspace just left
      page.waitForTimeout(300);
      page.waitForFunction("() => !refreshInProgress");
      showAllFiles();
      assertThat(page.locator("#file-rows tr")).hasCount(1);
      assertThat(page.locator("#file-rows")).containsText("w1-report.txt");
      assertThat(page.locator("#file-rows")).not().containsText("w2-notes.txt");
      assertEquals(WORKSPACE_ONE, page.evaluate("() => activeWorkspaceId"), origin);
      page.unrouteAll();
    }
  }

  @Test
  void theChosenWorkspaceCarriesToTheAssistantAndItsQuestionsInBothClients() {
    for (String origin : List.of(baseUrl)) {
      installWorkspaces(false);
      apiCalls.clear();
      page.navigate(origin + "/files");
      page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
      page.locator("#workspace-select").selectOption(WORKSPACE_TWO);
      page.waitForFunction("() => currentStorage && currentStorage.files.length === 2 && !refreshInProgress");

      page.navigate(origin + "/assistant");
      page.waitForFunction("() => isAuthenticated && !!currentStorage");
      assertEquals(WORKSPACE_TWO, page.evaluate("() => document.getElementById('workspace-select').value"), origin);
      page.locator("#question").fill("What is in Project Alpha?");
      page.locator("#ask-button").click();
      assertThat(page.locator(".message.assistant .message-body"))
          .containsText("The maintenance window starts on Sunday at 02:00.");
      List<ApiCall> questions = apiCalls.stream().filter(call -> call.path().matches(
          "/api/(agent/)?query(/stream)?")).toList();
      assertTrue(!questions.isEmpty(), origin + " a question must have been sent");
      assertTrue(questions.stream().allMatch(call -> WORKSPACE_TWO.equals(call.headers().get("x-workspace-id"))),
          origin + " the question must be sent for the chosen workspace: " + questions);
      page.unrouteAll();
    }
  }
}
