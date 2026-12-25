package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import com.microsoft.playwright.Request;
import com.microsoft.playwright.Route;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Files page: importing an open-access paper by arXiv identifier or DOI, in both clients. */
@Tag("frontend")
class FrontendPaperImportTest extends FrontendSmokeSupport {
  private static final String LIMITS = "{\"fileBytes\":52428800,\"batchFiles\":50,\"batchBytes\":262144000,"
      + "\"storageBytes\":1000000000,\"indexBytes\":1000000000,\"extractedCharacters\":2500000%s}";

  private static final String UPLOAD = "{\"key\":\"" + UPLOADS + "%1$s\",\"filename\":\"%1$s\",\"sizeBytes\":2048}";

  private final List<Request> imports = new CopyOnWriteArrayList<>();

  private void offer(boolean arxiv, boolean doi) {
    page.route("**/api/limits", route -> route.fulfill(new Route.FulfillOptions()
        .setContentType("application/json")
        .setBody(LIMITS.formatted(",\"paperImport\":{\"arxiv\":" + arxiv + ",\"doi\":" + doi + "}"))));
  }

  private void answerImports(int status, String body) {
    page.unroute("**/api/uploads/{arxiv,doi}");
    page.route("**/api/uploads/{arxiv,doi}", route -> {
      imports.add(route.request());
      route.fulfill(new Route.FulfillOptions().setStatus(status).setContentType("application/json").setBody(body));
    });
  }

  private void openFiles(String origin) {
    page.navigate(origin + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    openAddFiles("import"); // falls back to Upload where import is not offered
  }

  private void importPaper(String value) {
    page.locator("#paper-import-id").fill(value);
    page.locator("#paper-import-button").click();
  }

  private static String bodyOf(Request request) {
    return JsonParser.parseString(request.postData()).toString();
  }

  private long storageReads() {
    return apiCalls.stream().filter(call -> call.path().equals("/api/storage")).count();
  }

  @Test
  void theImportFormStaysHiddenUnlessTheServerOffersArxivImport() {
    for (String origin : List.of(baseUrl)) {
      openFiles(origin); // the default limits say nothing about paper import, as older servers do
      assertThat(page.locator("#paper-import-form")).isHidden();

      offer(false, true);
      openFiles(origin);
      assertThat(page.locator("#paper-import-form")).isHidden();

      offer(true, false);
      openFiles(origin);
      assertThat(page.locator("#paper-import-form")).isVisible();
      page.evaluate("() => showAuthenticationRequired()");
      assertThat(page.locator("#paper-import-form")).isHidden();
      page.unroute("**/api/limits");
    }
  }

  @Test
  void importsAnArxivPaperShowsTheResultAfterTheRefreshAndClearsTheField() {
    for (String origin : List.of(baseUrl)) {
      imports.clear();
      offer(true, false);
      answerImports(201, UPLOAD.formatted("arxiv-2401.01234.pdf"));
      openFiles(origin);
      assertThat(page.locator("#paper-import-help")).hasText("An arXiv identifier such as 2401.01234."
          + " Only papers with an open licence are imported, and they are screened like any upload.");
      long readsBefore = storageReads();

      importPaper(" 2401.01234 ");

      assertThat(page.locator("#page-status"))
          .hasText("Imported “arxiv-2401.01234.pdf”. Screening has started; you will be told here when it is ready for review.");
      assertThat(page.locator("#page-status")).not().hasClass(java.util.regex.Pattern.compile("\\berror\\b"));
      assertThat(page.locator("#paper-import-id")).hasValue("");
      assertThat(page.locator("#paper-import-button")).isEnabled();
      assertEquals(1, imports.size());
      Request request = imports.getFirst();
      assertTrue(request.url().endsWith("/api/uploads/arxiv"), request.url());
      assertEquals("{\"arxivId\":\"2401.01234\"}", bodyOf(request));
      assertEquals(CSRF_TOKEN, request.headers().get("x-xsrf-token"));
      assertEquals(WORKSPACE_ID, request.headers().get("x-workspace-id"));
      assertTrue(storageReads() > readsBefore, "The library was not refreshed after the import");
      page.unrouteAll();
    }
  }

  @Test
  void withoutDoiSupportOnlyArxivDoisAreSent() {
    for (String origin : List.of(baseUrl)) {
      imports.clear();
      offer(true, false);
      answerImports(201, UPLOAD.formatted("arxiv-1706.03762.pdf"));
      openFiles(origin);

      importPaper("https://doi.org/10.1371/journal.pone.0000308");
      assertThat(page.locator("#page-status"))
          .hasText("DOI import is not set up on this server. Enter an arXiv identifier instead.");
      assertThat(page.locator("#page-status")).hasClass(java.util.regex.Pattern.compile("\\berror\\b"));
      assertEquals(List.of(), imports);

      importPaper("10.48550/arXiv.1706.03762");
      assertThat(page.locator("#page-status")).hasText(
          "Imported “arxiv-1706.03762.pdf”. Screening has started; you will be told here when it is ready for review.");
      assertEquals(1, imports.size());
      assertTrue(imports.getFirst().url().endsWith("/api/uploads/doi"), imports.getFirst().url());
      assertEquals("{\"doi\":\"10.48550/arXiv.1706.03762\"}", bodyOf(imports.getFirst()));
      page.unrouteAll();
    }
  }

  @Test
  void importsByDoiAndReportsKnownPapersRefusalsAndLostAnswers() {
    for (String origin : List.of(baseUrl)) {
      imports.clear();
      offer(true, true);
      answerImports(200, UPLOAD.formatted("unpaywall-10.1371-journal.pone.0000308.pdf"));
      openFiles(origin);
      assertThat(page.locator("#paper-import-help")).containsText("or a DOI such as 10.1371/journal.pone.0000308.");

      importPaper("doi:10.1371/journal.pone.0000308");
      assertThat(page.locator("#page-status"))
          .hasText("“unpaywall-10.1371-journal.pone.0000308.pdf” is already in this workspace.");
      assertTrue(imports.getFirst().url().endsWith("/api/uploads/doi"), imports.getFirst().url());
      assertEquals("{\"doi\":\"doi:10.1371/journal.pone.0000308\"}", bodyOf(imports.getFirst()));

      answerImports(422, "{\"detail\":\"The paper's licence is not open.\"}");
      importPaper("10.1000/closed");
      assertThat(page.locator("#page-status"))
          .hasText("The paper was not imported. The paper's licence is not open.");
      assertThat(page.locator("#page-status")).hasClass(java.util.regex.Pattern.compile("\\berror\\b"));
      assertThat(page.locator("#paper-import-id")).hasValue("10.1000/closed");
      assertThat(page.locator("#paper-import-button")).isEnabled();

      page.unroute("**/api/uploads/{arxiv,doi}");
      page.route("**/api/uploads/{arxiv,doi}", Route::abort);
      importPaper("2401.01234");
      assertThat(page.locator("#page-status")).hasText("The answer did not arrive. Refresh the library to see"
          + " whether the paper was imported; importing it again is safe.");
      assertThat(page.locator("#paper-import-button")).isEnabled();
      page.unrouteAll();
      // The refusal and the dropped connection above are the scenario, not page faults.
      browserErrors.removeIf(error -> error.contains("/api/uploads/") || error.contains("status of 422")
          || error.contains("net::ERR_FAILED"));
    }
  }

  private static String file(String name) {
    return "{\"key\":\"" + UPLOADS + name + "\",\"filename\":\"" + name + "\",\"sizeBytes\":2048,"
        + "\"indexed\":false,\"indexable\":true,\"chunks\":0,\"indexedBytes\":0,\"status\":\"UPLOADED\","
        + "\"stage\":null,\"errorMessage\":null}";
  }

  private void storage(String paperSources) {
    page.route("**/api/storage", route -> route.fulfill(new Route.FulfillOptions()
        .setContentType("application/json")
        .setBody("{\"s3UsedBytes\":2053,\"s3LimitBytes\":1000000000,\"indexUsedBytes\":0,"
            + "\"indexLimitBytes\":1000000000,\"files\":[" + file("notes.txt") + "," + file("paper.pdf") + "]"
            + paperSources + "}")));
  }

  private void select(String origin, String name) {
    page.navigate(origin + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    page.evaluate("key => selectFile(key)", UPLOADS + name);
  }

  @Test
  void theFileDetailsNameTheSourceAndLicenceOfAnImportedPaperOnly() {
    String paper = "{\"key\":\"" + UPLOADS + "paper.pdf\",\"type\":\"ARXIV\",\"externalId\":\"1706.03762\","
        + "\"title\":\"Attention <img src=x onerror=window.pwned=1> Is All You Need\","
        + "\"authors\":\"Ashish Vaswani; Noam Shazeer\",\"publishedYear\":2017,"
        + "\"license\":\"arxiv-nonexclusive-distrib\",\"url\":\"https://arxiv.org/abs/1706.03762\"}";
    for (String origin : List.of(baseUrl)) {
      storage(",\"paperSources\":[" + paper + "]");
      select(origin, "paper.pdf");
      var source = page.locator("#detail-content .detail-section:has(.detail-source)");
      assertThat(page.locator("#detail-content h3").filter(new com.microsoft.playwright.Locator.FilterOptions()
          .setHasText("Source"))).hasCount(1);
      assertThat(source).containsText("Imported from");
      assertThat(source).containsText("arXiv 1706.03762");
      assertThat(source).containsText("Attention <img src=x onerror=window.pwned=1> Is All You Need");
      assertThat(source).containsText("Ashish Vaswani; Noam Shazeer");
      assertThat(source).containsText("2017");
      assertThat(source).containsText("arXiv non-exclusive licence");
      assertThat(source.locator("a")).hasAttribute("href", "https://arxiv.org/abs/1706.03762");
      assertThat(source.locator("a")).hasAttribute("rel", "noopener noreferrer");
      assertThat(source.locator("img")).hasCount(0);
      assertEquals(null, page.evaluate("() => window.pwned ?? null"));

      select(origin, "notes.txt");
      assertThat(page.locator("#detail-content h3").filter(new com.microsoft.playwright.Locator.FilterOptions()
          .setHasText("Source"))).hasCount(0);
      page.unrouteAll();
    }
  }

  @Test
  void aSourceWithoutASafeLinkOrALicenceStillShowsAndAnOlderServerShowsNothing() {
    String paper = "{\"key\":\"" + UPLOADS + "paper.pdf\",\"type\":\"UNPAYWALL_OA\","
        + "\"externalId\":\"10.1371/journal.pone.0000308\",\"title\":null,\"authors\":null,"
        + "\"publishedYear\":null,\"license\":\"cc-by-nc-sa\",\"url\":\"javascript:window.pwned=1\"}";
    for (String origin : List.of(baseUrl)) {
      storage(",\"paperSources\":[" + paper + "]");
      select(origin, "paper.pdf");
      var detail = page.locator("#detail-content");
      assertThat(detail).containsText("DOI (open access, found through Unpaywall) 10.1371/journal.pone.0000308");
      assertThat(detail).containsText("CC BY-NC-SA");
      assertThat(detail.locator(".detail-source dt")).hasText(new String[] {"Imported from", "Licence"});
      assertThat(detail.locator(".detail-source + p a")).hasCount(0);
      page.unrouteAll();

      storage(""); // a server from before this field existed
      select(origin, "paper.pdf");
      assertThat(page.locator("#detail-content h2")).hasText("paper.pdf");
      assertThat(page.locator("#detail-content .detail-source")).hasCount(0);
      page.unrouteAll();
    }
  }

  @Test
  void theImportControlsAreLargeEnoughToTouchOnAPhone() {
    page.setViewportSize(390, 844);
    for (String origin : List.of(baseUrl)) {
      offer(true, true);
      openFiles(origin);
      assertThat(page.locator("#paper-import-form")).isVisible();
      String small = String.valueOf(page.evaluate(SMALL_TARGETS));
      assertTrue(!small.contains("paper-import"), origin + " small targets: " + small);
      page.unrouteAll();
    }
  }
}
