package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.LoadState;
import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** BibTeX for imported papers: copied from the file details and Ask source cards, exported for the workspace. */
@Tag("frontend")
class FrontendBibtexTest extends FrontendSmokeSupport {
  private static final String ARXIV_PAPER = "{\"key\":\"" + UPLOADS + "attention.pdf\",\"type\":\"ARXIV\","
      + "\"externalId\":\"1706.03762\",\"title\":\"Attention Is All You Need\","
      + "\"authors\":\"Ashish Vaswani; Noam Shazeer\",\"publishedYear\":2017,\"license\":\"cc-by\","
      + "\"url\":\"https://arxiv.org/abs/1706.03762\"}";
  private static final String DOI_PAPER = "{\"key\":\"" + UPLOADS + "study.pdf\",\"type\":\"UNPAYWALL_OA\","
      + "\"externalId\":\"10.1371/journal.pone.0000308\",\"title\":\"Costs {and} 100% of _care_ in Zürich\","
      + "\"authors\":\"Jürgen Müller\",\"publishedYear\":2007,\"license\":\"cc-by\","
      + "\"url\":\"https://doi.org/10.1371/journal.pone.0000308\"}";

  private static String file(String name) {
    return "{\"key\":\"" + UPLOADS + name + "\",\"filename\":\"" + name + "\",\"sizeBytes\":2048,"
        + "\"indexed\":true,\"indexable\":true,\"chunks\":3,\"indexedBytes\":900,\"status\":\"COMPLETED\","
        + "\"stage\":\"COMPLETED\",\"errorMessage\":null}";
  }

  private void storage(String papers) {
    page.route("**/api/storage", route -> route.fulfill(new Route.FulfillOptions().setContentType("application/json")
        .setBody("{\"s3UsedBytes\":4096,\"s3LimitBytes\":1000000000,\"indexUsedBytes\":1800,"
            + "\"indexLimitBytes\":1000000000,\"files\":[" + file("attention.pdf") + "," + file("study.pdf") + ","
            + file("notes.txt") + "],\"paperSources\":[" + papers + "]}")));
  }

  private void allowClipboard() {
    context.grantPermissions(List.of("clipboard-read", "clipboard-write"),
        new BrowserContext.GrantPermissionsOptions().setOrigin(baseUrl));
  }

  private void openLibrary() {
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
  }

  @Test
  void theLibraryExportsEveryImportedPaperAsOneBibFile() throws Exception {
    storage(ARXIV_PAPER + "," + DOI_PAPER);
    openLibrary();
    var export = page.locator("#export-bibtex");
    assertThat(export).isVisible();
    assertThat(export).hasText("Export BibTeX (2 papers)");

    var download = page.waitForDownload(export::click);

    assertEquals("workspace-papers.bib", download.suggestedFilename());
    String bib = Files.readString(download.path());
    assertTrue(bib.contains("@misc{vaswani2017attention,\n  title = {Attention Is All You Need},\n"
        + "  author = {Ashish Vaswani and Noam Shazeer},\n  year = {2017},\n  eprint = {1706.03762},\n"
        + "  archivePrefix = {arXiv},\n  url = {https://arxiv.org/abs/1706.03762}\n}"), bib);
    assertTrue(bib.contains("@article{muller2007costs,\n  title = {Costs \\{and\\} 100\\% of \\_care\\_ in Zürich},\n"
        + "  author = {Jürgen Müller},\n  year = {2007},\n  doi = {10.1371/journal.pone.0000308},"), bib);
  }

  @Test
  void withoutImportedPapersThereIsNoBibtexExport() {
    storage("");
    openLibrary();
    assertThat(page.locator("#export-bibtex")).isHidden();
  }

  @Test
  void thePaperDetailsCopyItsBibtex() {
    allowClipboard();
    storage(ARXIV_PAPER);
    openLibrary();
    page.evaluate("key => selectFile(key)", UPLOADS + "attention.pdf");
    var copy = page.locator("#detail-content .detail-bibtex");
    assertThat(copy).hasText("Copy BibTeX");

    copy.click();

    assertThat(copy).hasText("BibTeX copied");
    assertTrue(String.valueOf(page.evaluate("() => navigator.clipboard.readText()"))
        .startsWith("@misc{vaswani2017attention,"));
  }

  @Test
  void anAskSourceCardOfAnImportedPaperCopiesItsBibtexAndOtherCardsDoNot() {
    allowClipboard();
    storage(ARXIV_PAPER);
    String sources = "[{\"documentId\":\"doc-1\",\"source\":\"" + UPLOADS + "attention.pdf\",\"chunk\":0,"
        + "\"excerpt\":\"attention\"},{\"documentId\":\"doc-2\",\"source\":\"" + UPLOADS + "notes.txt\",\"chunk\":0,"
        + "\"excerpt\":\"notes\"}]";
    String result = "{\"answer\":\"Transformers use attention [1] and notes [2].\",\"sources\":" + sources
        + ",\"steps\":[],\"maxSteps\":5,\"executionMetadata\":{\"answerModelId\":\"m\",\"groundingModelId\":\"g\","
        + "\"answerCacheHit\":false,\"grounding\":\"SUPPORTED\"}}";
    for (String path : List.of("**/api/query/stream", "**/api/agent/query/stream")) {
      page.route(path, route -> route.fulfill(new Route.FulfillOptions().setContentType("text/event-stream;charset=UTF-8")
          .setBody("event: result\ndata: " + result + "\n\n")));
    }
    page.navigate(nextBaseUrl + "/assistant");
    page.waitForLoadState(LoadState.NETWORKIDLE);
    page.waitForFunction("() => !!currentStorage");
    page.locator("#question").fill("What do transformers use?");
    page.locator("#ask-button").click();

    var cards = page.locator("#chat-log .source-reference");
    assertThat(cards).hasCount(2);
    assertThat(cards.nth(1).locator(".source-bibtex")).hasCount(0);
    cards.nth(0).locator(".source-bibtex").click();

    assertThat(cards.nth(0).locator(".source-bibtex")).hasText("BibTeX copied");
    assertTrue(String.valueOf(page.evaluate("() => navigator.clipboard.readText()")).contains("eprint = {1706.03762}"));
  }
}
