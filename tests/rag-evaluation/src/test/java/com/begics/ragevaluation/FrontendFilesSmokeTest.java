package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Page;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Files page: library, screening and approval batches, and the advisory budget. */
@Tag("frontend")
class FrontendFilesSmokeTest extends FrontendSmokeSupport {
  @Test
  void fileDetailsDoNotOfferInvoiceExtraction() {
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage");
    page.evaluate("() => selectFile(currentStorage.files[0].key)");
    assertThat(page.locator("#detail-content")).not().containsText("invoice");
  }

  @Test
  void anEmptyLibraryLeadsWithTheUploadStep() {
    // Records every focus change, with the code that blurred, for the failure message below.
    // Also records the load, readyState changes and class/hidden/style/inert changes on the heading or its ancestors.
    page.addInitScript("""
        window.__focusLog = [];
        const log = text => window.__focusLog.push(performance.now().toFixed(0) + ' ' + text);
        const label = element => element?.id || element?.tagName || String(element);
        document.addEventListener('focusin', event => log('in ' + label(event.target)), true);
        document.addEventListener('focusout', event => log('out ' + label(event.target)
            + ' to ' + label(event.relatedTarget) + ' at ' + new Error().stack.split('\\n').slice(2, 5).join(' < ')),
            true);
        document.addEventListener('readystatechange', () => log('readyState ' + document.readyState));
        window.addEventListener('load', () => log('load'));
        new MutationObserver(changes => changes.forEach(change => {
          const heading = document.getElementById('upload-heading');
          if (heading && change.target.contains(heading)) {
            log('attr ' + label(change.target) + '.' + change.attributeName + '=' + change.target.getAttribute(change.attributeName));
          }
        })).observe(document, {subtree: true, attributes: true, attributeFilter: ['class', 'hidden', 'style', 'inert']});
        """);
    page.route("**/api/storage", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("{\"s3UsedBytes\":0,\"s3LimitBytes\":1000000000,\"indexUsedBytes\":0,"
                + "\"indexLimitBytes\":1000000000,\"files\":[]}")));
    page.navigate(baseUrl + "/files#upload-panel");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && currentStorage.files.length === 0");
    try {
      page.waitForFunction("() => document.activeElement?.id === 'upload-heading'", null,
          new Page.WaitForFunctionOptions().setTimeout(15_000));
    } catch (com.microsoft.playwright.TimeoutError timeout) {
      throw new AssertionError("The upload heading never kept focus: " + page.evaluate("""
          () => JSON.stringify({active: document.activeElement?.id || document.activeElement?.tagName,
            handled: uploadAnchorHandled, hash: location.hash, hasFocus: document.hasFocus(),
            visibility: document.visibilityState, headingVisible: !!document.getElementById('upload-heading')
              ?.checkVisibility(), log: window.__focusLog})"""), timeout);
    }
    // A later refresh arranges the page again; that must not move the sections and drop the focus.
    page.evaluate("() => refreshData()");
    assertEquals("upload-heading", page.evaluate("() => document.activeElement?.id"));

    assertThat(page.locator("#upload-panel")).isVisible();
    assertThat(page.locator(".library-layout")).isHidden();
    assertThat(page.locator(".usage-grid")).isHidden();
    assertTrue((Boolean) page.evaluate("() => document.querySelector('main').classList.contains('is-empty-library')"));
    assertTrue((Boolean) page.evaluate("() => (document.querySelector('#upload-panel').compareDocumentPosition("
        + "document.querySelector('.library-layout')) & Node.DOCUMENT_POSITION_FOLLOWING) !== 0"));
  }

  @Test
  void anIndexedFileOffersAskAndArrivesInAskAsTheOnlySelectedSource() {
    page.route("**/api/storage", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("{\"s3UsedBytes\":100,\"s3LimitBytes\":1000000000,\"indexUsedBytes\":100,"
                + "\"indexLimitBytes\":1000000000,\"files\":[{\"key\":\"" + UPLOADS + "handbook.pdf\","
                + "\"filename\":\"handbook.pdf\",\"sizeBytes\":100,\"indexed\":true,\"indexable\":true,"
                + "\"chunks\":1,\"indexedBytes\":100,\"status\":\"COMPLETED\",\"stage\":\"COMPLETED\","
                + "\"errorMessage\":null}]}")));
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && currentStorage.files.length === 1 && !refreshInProgress");
    var ask = page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new Page.GetByRoleOptions().setName("Ask about handbook.pdf"));
    assertThat(ask).isVisible();
    ask.click();

    page.waitForURL(baseUrl + "/assistant");
    assertThat(page.locator("#mention-chips .mention-chip")).hasText("handbook.pdf ×");
    assertEquals(List.of(UPLOADS + "handbook.pdf"), page.evaluate("() => AskScope.sources()"));
  }

  @Test
  void anUnchangedRefreshKeepsTheRenderedRows() {
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && fileRows.children.length > 0");
    page.evaluate("() => { fileRows.firstElementChild.dataset.marker = 'kept'; }");
    page.evaluate("async () => { await refreshData(); await refreshData(); }");
    assertEquals("kept", page.evaluate("() => fileRows.firstElementChild.dataset.marker"));
  }

  private static String library(int count) {
    StringBuilder files = new StringBuilder();
    for (int i = 0; i < count; i++) {
      if (i > 0) files.append(',');
      files.append("{\"key\":\"" + UPLOADS + "file-" + String.format("%04d", i) + ".txt\","
          + "\"filename\":\"file-" + String.format("%04d", i) + ".txt\",\"sizeBytes\":100,\"indexed\":true,"
          + "\"indexable\":true,\"chunks\":1,\"indexedBytes\":100,\"status\":\"COMPLETED\","
          + "\"stage\":\"COMPLETED\",\"errorMessage\":null}");
    }
    return "{\"s3UsedBytes\":" + count * 100 + ",\"s3LimitBytes\":1000000000,\"indexUsedBytes\":"
        + count * 100 + ",\"indexLimitBytes\":1000000000,\"files\":[" + files + "]}";
  }

  @Test
  void aLargeLibraryRendersAWindowOfRowsAndGrowsOnRequestInBothClients() {
    for (String origin : List.of(baseUrl)) {
      page.route("**/api/storage", route -> route.fulfill(
          new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
              .setBody(library(250))));
      page.navigate(origin + "/files");
      page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
      page.evaluate("() => { if (typeof defaultLibraryView !== 'undefined') defaultLibraryView = false;"
          + " activeLibraryView = 'all'; renderFiles(); }");
      assertThat(page.locator("#file-rows tr")).hasCount(100);
      assertThat(page.locator("#visible-count")).hasText("Showing 100 of 250 files");
      assertThat(page.locator("#show-more-files")).hasText("Show 100 more (150 not shown)");

      page.locator("#show-more-files").click();
      assertThat(page.locator("#file-rows tr")).hasCount(200);
      assertEquals("file-0100.txt", page.evaluate(
          "() => document.activeElement.closest('tr').querySelector('.file-name').textContent"),
          origin + " focus moves to the first added row");
      assertThat(page.locator("#show-more-files")).hasText("Show 50 more (50 not shown)");
      page.locator("#show-more-files").click();
      assertThat(page.locator("#file-rows tr")).hasCount(250);
      assertThat(page.locator("#files-more")).isHidden();
      assertThat(page.locator("#visible-count")).hasText("250 files");

      // A new search starts again from the first window.
      page.locator("#search-input").fill("file-0");
      assertThat(page.locator("#file-rows tr")).hasCount(100);
      page.locator("#search-input").fill("");
      assertThat(page.locator("#file-rows tr")).hasCount(100);

      // Selecting a file beyond the window keeps it rendered; select all still covers every match.
      page.evaluate("() => selectFile(currentStorage.files[240].key)");
      assertThat(page.locator("#file-rows tr")).hasCount(241);
      page.locator("#select-all").check();
      assertThat(page.locator("#selected-count")).hasText("250 selected");
      page.unrouteAll();
    }
  }

  @Test
  void aRefreshRebuildsOnlyTheRowsThatChangedInBothClients() {
    for (String origin : List.of(baseUrl)) {
      AtomicReference<String> storage = new AtomicReference<>(STORAGE);
      page.route("**/api/storage", route -> route.fulfill(
          new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
              .setBody(storage.get())));
      page.navigate(origin + "/files");
      page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
      page.evaluate("() => { if (typeof defaultLibraryView !== 'undefined') defaultLibraryView = false;"
          + " activeLibraryView = 'all'; renderFiles(); }");
      page.waitForFunction("() => fileRows.children.length === 3");
      page.evaluate("() => Array.from(fileRows.children).forEach((row, i) => { row.dataset.marker = 'row' + i; })");
      @SuppressWarnings("unchecked")
      List<String> before = (List<String>) page.evaluate(
          "() => Array.from(fileRows.children).map(row => row.querySelector('.file-name').textContent)");

      storage.set(STORAGE.replace("\"status\":\"UPLOADED\"", "\"status\":\"QUEUED\""));
      page.evaluate("() => refreshData()");
      page.waitForFunction("() => !refreshInProgress");
      @SuppressWarnings("unchecked")
      List<String> markers = (List<String>) page.evaluate(
          "() => Array.from(fileRows.children).map(row => row.dataset.marker || 'rebuilt')");
      assertEquals(List.of("row0", "row1", "rebuilt"), markers,
          origin + " only the changed row may be rebuilt, in the same order");
      assertEquals(before, page.evaluate(
          "() => Array.from(fileRows.children).map(row => row.querySelector('.file-name').textContent)"),
          origin + " order");

      page.unrouteAll();
    }
  }

  @Test
  void aTimerPollReadsOnlyTheJobListUnlessAJobChangesStatusInBothClients() {
    for (String origin : List.of(baseUrl)) {
      AtomicReference<String> jobs = new AtomicReference<>("[" + QUEUED_JOB + "]");
      page.route("**/api/indexing-jobs", route -> route.fulfill(
          new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
              .setBody(jobs.get())));
      List<String> requested = new CopyOnWriteArrayList<>();
      page.onRequest(request -> {
        String path = java.net.URI.create(request.url()).getPath();
        if (path.startsWith("/api/")) requested.add(path);
      });
      page.navigate(origin + "/files");
      page.waitForFunction("() => isAuthenticated && !!currentStorage && currentJobs.length === 1 && !refreshInProgress");

      requested.clear();
      jobs.set("[" + QUEUED_JOB.replace("\"stage\":\"QUEUED\"", "\"stage\":\"SCANNING\"") + "]");
      page.evaluate("() => pollJobs()");
      page.waitForTimeout(300);
      assertEquals(List.of("/api/indexing-jobs"), List.copyOf(requested),
          origin + " a stage change must not refetch storage or documents");
      assertEquals("SCANNING", page.evaluate("() => currentJobs[0].stage"), origin);

      requested.clear();
      jobs.set("[" + QUEUED_JOB.replace("\"status\":\"QUEUED\"", "\"status\":\"PROCESSING\"") + "]");
      page.evaluate("() => pollJobs()");
      page.waitForFunction("() => currentJobs[0].status === 'PROCESSING' && !refreshInProgress");
      assertTrue(requested.contains("/api/storage") && requested.contains("/api/documents"),
          origin + " a status change must trigger a full refresh: " + requested);

      requested.clear();
      page.evaluate("() => { pollsSinceFullRefresh = fullRefreshEveryPolls - 1; return pollJobs(); }");
      page.waitForFunction("() => !refreshInProgress");
      assertTrue(requested.contains("/api/storage"), origin + " every Nth poll is a full refresh");
      page.unrouteAll();
      page.offRequest(request -> { });
    }
  }

  @Test
  void enforcesUploadBoundaries() {
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage");
    for (String[] scenario : new String[][] {
        {"50", "1", "Upload 50 files"},
        {"51", "1", "Select at most 50 files"},
        {"1", "52428800", "Upload 1 file"},
        {"1", "52428801", "1 file(s) exceed 52.4 MB"},
        {"5", "52428800", "Upload 5 files"},
        {"6", "52428800", "Batch exceeds 262.1 MB"}
    }) {
      page.evaluate("""
          ([count, size]) => {
            Object.defineProperty(document.getElementById('file-input'), 'files', {
              configurable: true,
              value: Array.from({length: Number(count)}, (_, i) =>
                ({name: `file-${i}.txt`, size: Number(count) === 6 && i === 5 ? 1 : Number(size)}))
            });
            renderUploadQueue();
          }

          """, List.of(scenario[0], scenario[1]));
      assertThat(page.locator("#upload-button")).hasText(scenario[2]);
    }
  }

  @Test
  void displaysAndEnforcesConfiguredUploadLimits() {
    page.route("**/api/limits", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("{\"fileBytes\":4,\"batchFiles\":2,\"batchBytes\":6,"
                + "\"storageBytes\":100,\"indexBytes\":100,\"extractedCharacters\":5}")));
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage");
    assertThat(page.locator("#upload-limits")).containsText("4 B/file · 6 B/batch · 2 files");
    page.evaluate("""
        () => {
          Object.defineProperty(document.getElementById('file-input'), 'files', {
            configurable: true, value: [{name: 'big.txt', size: 5}]
          });
          renderUploadQueue();
        }
        """);
    assertThat(page.locator("#upload-button")).hasText("1 file(s) exceed 4 B");
  }

  @Test
  void addFilesIsADialogThatRepeatsMessagesAndReturnsTheFocus() {
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    assertThat(page.locator("#upload-panel")).isHidden();
    page.locator("#add-files").click();
    assertThat(page.locator("#upload-heading")).isFocused();
    assertThat(page.locator("#drop-zone")).isVisible();
    assertThat(page.locator("#add-tab-import")).isHidden(); // the default limits offer no import and no catalogs
    assertThat(page.locator("#add-tab-catalog")).isHidden();
    page.evaluate("() => showNotice('Something went wrong.', true)");
    assertThat(page.locator("#add-files-status")).hasText("Something went wrong.");
    page.keyboard().press("Escape");
    assertThat(page.locator("#upload-panel")).isHidden();
    assertThat(page.locator("#add-files")).isFocused();

    // A link from another page opens it at once; a file list exists, so the page stays behind the dialog.
    page.navigate(baseUrl + "/files#upload-panel");
    page.reload();
    assertThat(page.locator("#upload-heading")).isFocused();
    page.locator("#add-files-close").click();
    assertThat(page.locator("#upload-panel")).isHidden();
  }

  @Test
  void splitsLargeUploadSelectionIntoSmallerRequests() {
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage");
    page.evaluate("""
        () => {
          const files = Array.from({length: 2}, (_, index) => {
            const file = new File(["x"], `large-${index}.txt`, {type: "text/plain"});
            Object.defineProperty(file, "size", {configurable: true, value: 50 * 1024 * 1024});
            return file;
          });
          Object.defineProperty(document.getElementById("file-input"), "files", {
            configurable: true, value: files
          });
          renderUploadQueue();
        }
        """);

    openAddFiles("upload");
    page.locator("#upload-button").click();
    page.waitForFunction("() => !isUploading");

    List<ApiCall> uploads = apiCalls.stream()
        .filter(call -> call.method().equals("POST") && call.path().equals("/api/uploads/batch"))
        .toList();
    assertEquals(2, uploads.size());
    assertTrue(uploads.get(0).body().contains("filename=\"large-0.txt\""));
    assertTrue(uploads.get(0).body().contains("name=\"relativePaths\""));
    assertTrue(uploads.get(1).body().contains("filename=\"large-1.txt\""));
    assertNotNull(uploads.get(0).headers().get("idempotency-key"));
    assertNotEquals(uploads.get(0).headers().get("idempotency-key"),
        uploads.get(1).headers().get("idempotency-key"));
  }

  @Test
  void filesAlreadyInTheWorkspaceAreNamedAndNotCountedAsUploaded() {
    page.route("**/api/uploads/batch", route -> route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
        .setStatus(201).setContentType("application/json").setBody("""
            [{"key":"uploads/w/1/a.txt","filename":"a.txt","contentType":"text/plain","sizeBytes":1,"indexable":true,
              "duplicateOf":null},
             {"key":"uploads/w/0/report.txt","filename":"<b>copy</b>.txt","contentType":"text/plain","sizeBytes":1,
              "indexable":true,"duplicateOf":"report.txt"}]""")));
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage");
    page.evaluate("""
        () => {
          const files = ["a.txt", "copy.txt"].map(name => new File(["x"], name, {type: "text/plain"}));
          Object.defineProperty(document.getElementById("file-input"), "files", {configurable: true, value: files});
          renderUploadQueue();
        }
        """);

    openAddFiles("upload");
    page.locator("#upload-button").click();
    page.waitForFunction("() => !isUploading");

    assertThat(page.getByText("1 file uploaded. Not stored again because the same file is already in this "
        + "workspace: <b>copy</b>.txt (already here as report.txt).")).isVisible();
    List<ApiCall> screened = apiCalls.stream()
        .filter(call -> call.path().equals("/api/indexing-jobs/s3") && call.method().equals("POST")).toList();
    assertEquals(1, screened.size(), "only the new file is screened, never the copy that was already there");
    assertTrue(screened.getFirst().body().contains("uploads/w/1/a.txt"));
  }

  @Test
  void nextStorageMetersUseTheReportedQuotaRatherThanTheDefault() {
    page.route("**/api/storage", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("{\"s3UsedBytes\":25,\"s3LimitBytes\":100,"
                + "\"indexUsedBytes\":50,\"indexLimitBytes\":200,\"files\":[]}")));
    page.navigate(nextBaseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage");
    assertEquals(100.0, ((Number) page.locator("#s3-usage-bar").evaluate("bar => bar.max")).doubleValue());
    assertEquals(25.0, ((Number) page.locator("#s3-usage-bar").evaluate("bar => bar.value")).doubleValue());
    assertEquals(200.0, ((Number) page.locator("#index-usage-bar").evaluate("bar => bar.max")).doubleValue());
    assertEquals(50.0, ((Number) page.locator("#index-usage-bar").evaluate("bar => bar.value")).doubleValue());
  }

  private void openLibraryShowingAll() {
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    page.locator("[data-library-view='all']").click();
  }

  @Test
  void filesShowsAdvisoryBudgetAndSubmitsAnApprovalRequest() {
    page.navigate(baseUrl + "/ops");
    assertThat(page.locator("#budget-amount")).hasText("CHF 1.00");
    assertThat(page.locator("#budget-status")).containsText("Budget reached or exceeded");
    assertThat(page.locator("#budget-status")).containsText("CHF 1.250000000001");
    assertThat(page.locator("#budget-status")).containsText("unknown cost or retries");
    assertThat(page.locator("#budget-admin")).isHidden();
    page.locator("#budget-request-amount").fill("5.00");
    page.waitForResponse(response -> response.url().endsWith("/api/budget/requests")
            && response.request().method().equals("POST"),
        () -> page.locator("#budget-request-form button").click());
    assertThat(page.locator("#budget-request-status")).containsText("pending");
    assertTrue(apiCalls.stream().anyMatch(call -> call.method().equals("POST")
        && call.path().equals("/api/budget/requests")
        && call.headers().get("x-xsrf-token").equals(CSRF_TOKEN)
        && call.body().contains("\"requestedChf\":\"5.00\"")));
  }

  @Test
  void administratorCanApproveABudgetRequest() {
    page.route("**/api/me", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("{\"subject\":\"admin\",\"authorities\":[\"ROLE_ADMIN\"]}")));
    page.route("**/api/admin/budgets/requests", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("[{\"id\":\"aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa\","
                + "\"userSubject\":\"alice\",\"requestedChf\":5.00}]")));
    page.route("**/api/admin/budgets/requests/*/approve", route -> {
      assertEquals(CSRF_TOKEN, route.request().headers().get("x-xsrf-token"));
      route.fulfill(new com.microsoft.playwright.Route.FulfillOptions().setStatus(204));
    });
    page.navigate(baseUrl + "/ops");
    assertThat(page.locator("#budget-admin")).isVisible();
    assertThat(page.locator("#budget-admin-requests")).containsText("alice · CHF 5.00");
    page.waitForResponse(response -> response.url().endsWith("/approve"),
        () -> page.locator("#budget-admin-requests").getByText("Approve").click());
  }

  @Test
  void stopsStalledScreeningBatchAndCancelsOnlyAttemptedFiles() {
    page.route("**/api/indexing-jobs", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("[" + QUEUED_JOB + "]")));
    List<String> cancelled = new CopyOnWriteArrayList<>();
    page.route("**/api/indexing-jobs/*/cancel", route -> {
      cancelled.add(route.request().url());
      assertEquals(WORKSPACE_ID, route.request().headers().get("x-workspace-id"));
      assertEquals(CSRF_TOKEN, route.request().headers().get("x-xsrf-token"));
      route.fulfill(new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
          .setBody(QUEUED_JOB.replace("\"QUEUED\"", "\"CANCELLED\"")));
    });
    openLibraryShowingAll();
    page.locator("#search-input").fill("notes");
    page.locator("#select-all").check();
    // The first enqueue is still awaiting a response, but the server has created its job.
    page.evaluate("""
        () => {
          const original = window.fetch;
          window.fetch = (url, options) => url === '/api/indexing-jobs/s3'
            ? new Promise((resolve, reject) => options.signal.addEventListener('abort',
                () => reject(new DOMException('Stopped', 'AbortError')), {once:true}))
            : original(url, options);
        }
        """);
    confirmEveryDialog();
    page.locator("#bulk-index-button").click();
    page.locator("#bulk-stop-button").click();
    assertThat(page.locator("#page-status")).containsText("1 jobs cancelled");
    assertEquals(1, cancelled.size());
    assertThat(page.locator("#workspace-select")).isEnabled();
    assertThat(page.locator("#selected-count")).hasText("1 selected");
    assertThat(page.locator("#file-rows")).containsText("Stopped");
  }

  @Test
  void stopsApprovalBatchWithoutCancellingUnattemptedReview() {
    String first = "aaaaaaaa-0000-0000-0000-000000000001";
    String second = "aaaaaaaa-0000-0000-0000-000000000003";
    page.route("**/api/indexing-jobs", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("[" + REVIEW_JOB + ","
                + REVIEW_JOB.replace(first, second).replace("contract.docx", "notes.txt") + "]")));
    List<String> cancelled = new CopyOnWriteArrayList<>();
    page.route("**/api/indexing-jobs/*/cancel", route -> {
      cancelled.add(route.request().url());
      route.fulfill(new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
          .setBody(REVIEW_JOB.replace("\"AWAITING_APPROVAL\"", "\"CANCELLED\"")
              .replace("\"REVIEW_PENDING\"", "\"CANCELLED\"")));
    });
    openLibraryShowingAll();
    page.locator("#select-all").check();
    page.locator("#bulk-approve-button").click();
    page.locator("#bulk-review-confirmation").check();
    page.evaluate("""
        () => {
          const original = window.fetch;
          window.fetch = (url, options) => url.endsWith('/approve')
            ? new Promise((resolve, reject) => options.signal.addEventListener('abort',
                () => reject(new DOMException('Stopped', 'AbortError')), {once:true}))
            : original(url, options);
        }
        """);
    page.locator("#bulk-review-submit").click();
    page.locator("#bulk-stop-button").click();
    assertThat(page.locator("#page-status")).containsText("1 jobs cancelled");
    assertEquals(1, cancelled.size());
    assertTrue(cancelled.getFirst().contains(first));
    assertThat(page.locator("#workspace-select")).isEnabled();
    assertThat(page.locator("#selected-count")).hasText("3 selected");
  }

  @Test
  void selectsVisibleFilesAndScreensOnlyEligibleSelections() {
    page.navigate(baseUrl + "/files");
    assertThat(page.locator("#select-all")).isVisible();
    page.locator("#search-input").fill("notes");
    page.locator("#select-all").check();
    assertThat(page.locator("#selected-count")).hasText("1 selected");
    confirmEveryDialog();
    page.locator("#bulk-index-button").click();
    assertThat(page.locator("#page-status")).containsText("1 file submitted for screening");
    List<ApiCall> submissions = apiCalls.stream()
        .filter(call -> call.path().equals("/api/indexing-jobs/s3") && call.method().equals("POST")).toList();
    assertEquals(1, submissions.size());
    assertTrue(submissions.getFirst().body().contains("notes.txt"));
    assertEquals(WORKSPACE_ID, submissions.getFirst().headers().get("x-workspace-id"));
    assertEquals(CSRF_TOKEN, submissions.getFirst().headers().get("x-xsrf-token"));
  }

  @Test
  void bulkApprovalRequiresReviewAndReportsPartialFailures() {
    String first = "aaaaaaaa-0000-0000-0000-000000000001";
    String second = "aaaaaaaa-0000-0000-0000-000000000003";
    List<String> approvals = new CopyOnWriteArrayList<>();
    page.route("**/api/indexing-jobs", route -> route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
        .setContentType("application/json").setBody("[" + REVIEW_JOB + ","
            + REVIEW_JOB.replace(first, second).replace("contract.docx", "notes.txt") + "]")));
    page.route("**/api/indexing-jobs/*/approve", route -> {
      approvals.add(route.request().url());
      assertEquals(WORKSPACE_ID, route.request().headers().get("x-workspace-id"));
      assertEquals(CSRF_TOKEN, route.request().headers().get("x-xsrf-token"));
      boolean fail = route.request().url().contains(second);
      route.fulfill(new com.microsoft.playwright.Route.FulfillOptions().setStatus(fail ? 409 : 200)
          .setContentType("application/json").setBody(fail ? "{\"detail\":\"Already reviewed\"}" : "{}"));
    });
    openLibraryShowingAll();
    page.locator("#select-all").check();
    page.locator("#bulk-approve-button").click();
    assertThat(page.locator("#bulk-review-results")).containsText("2 ready for approval; 1 selected files skipped");
    assertThat(page.locator("#bulk-review-submit")).isDisabled();
    page.locator("#bulk-review-cancel").click();
    assertTrue(approvals.isEmpty());
    page.locator("#bulk-approve-button").click();
    page.locator("#bulk-review-confirmation").check();
    page.locator("#bulk-review-submit").click();
    assertThat(page.locator("#page-status")).containsText("1 approved for indexing; 1 failed");
    assertThat(page.locator("#page-status")).containsText("Already reviewed");
    assertThat(page.locator("#page-status")).hasClass("page-status error");
    assertThat(page.locator("#selected-count")).hasText("2 selected");
    assertThat(page.locator("#workspace-select")).isEnabled();
    assertEquals(2, approvals.size());
    assertTrue(browserErrors.stream().anyMatch(error -> error.contains("409")));
    browserErrors.removeIf(error -> error.equals("HTTP 409: " + baseUrl
        + "/api/indexing-jobs/" + second + "/approve")
        || error.equals("console error: Failed to load resource: the server responded with a status of 409 (Conflict)"));
  }

  @Test
  void unreadableScreeningCannotBeBulkApproved() {
    page.route("**/api/indexing-jobs", route -> route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
        .setContentType("application/json").setBody("[" + REVIEW_JOB.replace("\"[]\"", "\"invalid-json\"") + "]")));
    page.navigate(baseUrl + "/files");
    page.locator("#select-all").check();
    assertThat(page.locator("#bulk-approve-button")).isDisabled();
  }

  @Test
  void filesLibraryAsksAnonymousVisitorsToSignIn() {
    signedIn = false;

    page.navigate(baseUrl + "/files");

    assertThat(page.locator("#action-heading")).hasText("Your library is private");
    assertThat(page.locator("#sign-in-link")).isVisible();
    assertThat(page.locator("#sign-in-link")).hasAttribute("href", "/sign-in?returnTo=files");
    assertThat(page.locator("#upload-button")).isDisabled();
    assertThat(page.locator("#file-rows")).containsText("Sign in to view workspace files.");
    assertThat(page.locator("#all-tab-count")).hasText("—");
  }

  @Test
  void filesLibraryListsWorkspaceFilesFiltersThemAndSubmitsOneForScreening() {
    openLibraryShowingAll();

    assertThat(page.locator("#page-status")).hasText("3 files in this workspace.");
    assertThat(page.locator("#workspace-select")).hasValue(WORKSPACE_ID);
    assertThat(page.locator("[data-library-view]"))
        .hasText(new String[] {"All 3", "Needs you 2", "Running 0", "Searchable 1", "Failed 0"});
    assertThat(page.locator("#file-rows .status-badge")).hasText(new String[] {
        "Searchable", "Needs review", "Uploaded"});
    assertThat(page.locator("#file-rows tr").first()).containsText("4 searchable chunks");
    assertThat(page.locator("#action-panel")).isHidden();

    page.locator("#search-input").fill("notes");

    assertThat(page.locator("#visible-count")).hasText("1 of 3 files");
    assertThat(page.locator("#file-rows .file-name")).hasText(new String[] {"notes.txt"});

    page.locator("#file-rows tr").first()
        .getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
            new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Screen").setExact(true))
        .click();

    // The outcome stays readable after the refresh instead of being replaced by the file count.
    assertThat(page.locator("#page-status")).hasText("notes.txt was submitted. Review it after screening completes.");
    ApiCall submission = singleCall("POST", "/api/indexing-jobs/s3");
    assertEquals(CSRF_TOKEN, submission.headers().get("x-xsrf-token"));
    assertEquals(WORKSPACE_ID, submission.headers().get("x-workspace-id"));
    assertNotNull(submission.headers().get("idempotency-key"));
    assertEquals("{\"key\":\"" + UPLOADS + "notes.txt\"}", submission.body());
  }

  @Test
  void filesLibraryShowsDocumentStatisticsAndUnknownDetections() {
    openLibraryShowingAll();
    page.locator("#file-rows tr").first()
        .getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
            new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Details").setExact(true))
        .click();
    page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new Page.GetByRoleOptions().setName("Load document statistics")).click();

    assertThat(page.locator("#detail-content [role=status]")).containsText("15 words");
    assertThat(page.locator("#detail-content [role=status]")).containsText("PDF pages reported by converter: 4");
    assertThat(page.locator("#detail-content [role=status]"))
        .containsText("Presentation slides reported by converter: 3");
    assertThat(page.locator("#detail-content [role=status]")).containsText("Detected pictures: 0");
    assertThat(page.locator("#detail-content [role=status]")).containsText("Detected tables: unknown");
    assertEquals(WORKSPACE_ID, singleCall("GET", "/api/documents/doc-1/statistics").headers().get("x-workspace-id"));
  }

  @Test
  void filesLibraryDistinguishesUnavailableTextFromAvailableLayout() {
    documentStatistics = """
        {"available":false,"characters":null,"letters":null,"words":null,
         "physicalPages":null,"detectedPictures":null,"detectedTables":null,"slideCount":2}
        """;
    openLibraryShowingAll();
    page.locator("#file-rows tr").first()
        .getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
            new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Details").setExact(true))
        .click();
    page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new Page.GetByRoleOptions().setName("Load document statistics")).click();

    assertThat(page.locator("#detail-content [role=status]")).containsText("Text counts are unavailable");
    assertThat(page.locator("#detail-content [role=status]"))
        .containsText("Presentation slides reported by converter: 2");
  }
}
