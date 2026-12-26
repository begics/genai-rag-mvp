package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.LoadState;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Next client Ask page: questions and answers only; documents are added in the Library. */
@Tag("frontend")
class FrontendAskWithoutWizardTest extends FrontendSmokeSupport {
  private static String file(int index, boolean indexed) {
    String name = "file-" + String.format("%04d", index) + ".txt";
    return "{\"key\":\"" + UPLOADS + name + "\",\"filename\":\"" + name + "\",\"sizeBytes\":100,\"indexed\":" + indexed
        + ",\"indexable\":true,\"chunks\":" + (indexed ? 1 : 0) + ",\"indexedBytes\":100,\"status\":\""
        + (indexed ? "COMPLETED" : "UPLOADED") + "\",\"stage\":" + (indexed ? "\"COMPLETED\"" : "null")
        + ",\"errorMessage\":null}";
  }

  private void storage(int files, boolean indexed) {
    StringBuilder list = new StringBuilder();
    for (int i = 0; i < files; i++) {
      if (i > 0) list.append(',');
      list.append(file(i, indexed));
    }
    routeJson("**/api/storage", () -> storageJson(list.toString()));
  }

  private void open() {
    page.navigate(nextBaseUrl + "/assistant");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.waitForLoadState(LoadState.NETWORKIDLE);
  }

  @Test
  void askShowsTheChatAtOnceWithNoUploadOrApprovalControlsAndPointsToTheLibrary() {
    storage(0, false);
    open();
    page.waitForFunction("() => !!currentStorage && currentStorage.files.length === 0");
    assertThat(page.locator("#workspace")).hasAttribute("data-view", "ask");
    assertThat(page.locator("#chat-panel")).isVisible();
    assertThat(page.locator("#question")).isVisible();
    for (String gone : new String[] {"#file-input", "#folder-input", "#upload-button", "#drop-zone", "#indexing-job-list",
        ".wizard-step", "#wizard-status", "#file-list", "#indexed-file-list", "#s3-usage-bar"}) {
      assertThat(page.locator(gone)).hasCount(0);
    }
    var link = page.locator("#prepare-document");
    assertThat(link).isHidden();
    assertThat(page.locator("#empty-state .empty-link")).hasText("Add your first document");
    assertThat(page.locator("#empty-state .empty-link")).hasAttribute("href", "/files#upload-panel");
  }

  @Test
  void theEmptyChatSaysWhatToDoNextInTheLibrary() {
    page.setViewportSize(320, 812);
    storage(0, false);
    open();
    assertThat(page.locator("#empty-state h3")).hasText("Start with a file");
    assertThat(page.locator("#workspace .primary-link:visible")).hasText("Add your first document");
    assertThat(page.locator("#source-count")).hasText("0 sources");
    assertEquals("[]", String.valueOf(page.evaluate(SMALL_TARGETS)));
    assertThat(page.locator("#empty-state .empty-link")).hasText("Add your first document");
    assertThat(page.locator("#empty-state .empty-link")).hasAttribute("href", "/files#upload-panel");
    assertThat(page.locator("#prepare-document")).isHidden();
    assertThat(page.locator("#answers-panel")).isHidden();
    assertTrue((Boolean) page.evaluate("() => document.getElementById('workspace').classList.contains('is-empty-workspace')"));
    assertThat(page.locator("#open-compare")).isHidden();
    assertThat(page.locator("#open-memo")).isHidden();
    assertThat(page.locator("#suggestions")).isHidden();
    page.unroute("**/api/storage");

    storage(3, false);
    open();
    assertThat(page.locator("#empty-state h3")).hasText("Ready for screening");
    assertThat(page.locator("#empty-description")).containsText("screen");
    assertThat(page.locator("#empty-description")).containsText("approve");
    assertThat(page.locator("#empty-state .empty-link")).hasText("Open the Library");
    assertThat(page.locator("#empty-state .empty-link")).hasAttribute("href", "/files");
    assertThat(page.locator("#answers-panel")).isHidden();
    page.unroute("**/api/storage");

    storage(3, true);
    open();
    assertThat(page.locator("#empty-state h3")).hasText("Ask about your documents");
    assertThat(page.locator("#source-count")).hasText("3 sources");
    assertThat(page.locator("#empty-state .empty-link")).hasCount(0);
    assertThat(page.locator("#answers-panel")).isVisible();
    assertThat(page.locator("#suggestions")).isVisible();
  }

  @Test
  void askOnlyPromptsForApprovalAfterScreening() {
    routeJson("**/api/storage", () -> storageJson(file(0, false)
        .replace("UPLOADED", "PROCESSING").replace("\"stage\":null", "\"stage\":\"SCREENING\"")));
    open();
    assertThat(page.locator("#empty-state h3")).hasText("Screening in progress");
    assertThat(page.locator("#empty-state .empty-link")).hasText("Check progress");
    page.unroute("**/api/storage");
    routeJson("**/api/storage", () -> storageJson(file(0, false).replace("UPLOADED", "AWAITING_APPROVAL")));
    page.evaluate("() => loadStorage()");
    assertThat(page.locator("#empty-state h3")).hasText("Waiting for your review");
    assertThat(page.locator("#empty-state .empty-link")).hasText("Review uploaded files");
    assertThat(page.locator("#empty-state .empty-link")).hasAttribute("href", "/files");
    assertThat(page.locator("#source-count")).hasText("0 sources");
  }

  @Test
  void aPendingSourceFromAnotherWorkspaceIsNotSelected() {
    storage(3, true);
    page.addInitScript("() => sessionStorage.setItem('rag-pending-source-selection', JSON.stringify({"
        + "workspaceId: 'another-workspace', key: '" + UPLOADS + "file-0000.txt'}))");
    open();
    assertThat(page.locator("#mention-chips .mention-chip")).hasCount(0);
    assertNull(page.evaluate("() => sessionStorage.getItem('rag-pending-source-selection')"));
  }

  @Test
  void thePointerToTheLibraryGoesAwayOnceADocumentBecomesSearchable() {
    storage(0, false);
    open();
    assertThat(page.locator("#empty-state .empty-link")).hasCount(1);
    page.unroute("**/api/storage");
    storage(2, true);
    page.evaluate("() => loadStorage()");
    assertThat(page.locator("#empty-state h3")).hasText("Ask about your documents");
    assertThat(page.locator("#empty-state .empty-link")).hasCount(0);
  }

  @Test
  void aFailedFileListIsSaidInThePlaceTheUserIsLooking() {
    page.route("**/api/storage", route -> route.fulfill(new Route.FulfillOptions().setStatus(500)
        .setContentType("application/problem+json").setBody("{\"detail\":\"boom\"}")));
    open();
    assertThat(page.locator("#empty-description")).containsText("Could not load your files");
    assertThat(page.locator("#source-count")).hasText("Source count unavailable");
    assertThat(page.locator("#empty-state .empty-link")).hasCount(0);
    page.locator("#clear-chat").click();
    assertThat(page.locator("#empty-state h3")).hasText("Documents unavailable");
    assertThat(page.locator("#empty-description")).containsText("Could not load your files");
    browserErrors.removeIf(error -> error.contains("/api/storage") || error.contains("status of 500")
        || error.contains("Could not load the workspace files"));
  }

  @Test
  void aLargeLibraryNoLongerWeighsOnTheAskPage() {
    storage(400, true);
    open();
    int nodes = ((Number) page.evaluate("() => document.getElementsByTagName('*').length")).intValue();
    assertTrue(nodes < 1500, "The Ask page must not build a list of the workspace's files: " + nodes + " nodes");
    assertEquals(0, ((Number) page.evaluate("() => document.querySelectorAll('li.file-row').length")).intValue());
  }
}
