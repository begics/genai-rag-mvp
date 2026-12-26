package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.microsoft.playwright.Route;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Library: searching public catalogs, filtering the results, and importing or opening them. */
@Tag("frontend")
class FrontendCatalogSearchTest extends FrontendSmokeSupport {
  private static final String LIMITS = "{\"fileBytes\":52428800,\"batchFiles\":50,\"batchBytes\":262144000,"
      + "\"storageBytes\":1000000000,\"indexBytes\":1000000000,\"extractedCharacters\":2500000,"
      + "\"paperImport\":{\"arxiv\":true,\"doi\":%s},\"catalogSearch\":%s}";

  private static final String ARXIV = "{\"source\":\"ARXIV\",\"sourceLabel\":\"arXiv\",\"fullText\":true,\"id\":\"1706.03762\","
      + "\"title\":\"Attention <b>Is</b> All You Need\",\"authors\":[\"A. Vaswani\",\"N. Shazeer\",\"N. Parmar\",\"J. Uszkoreit\"],"
      + "\"year\":2017,\"snippet\":\"The dominant models\",\"url\":\"https://arxiv.org/abs/1706.03762\",\"importKind\":\"ARXIV\","
      + "\"importId\":\"1706.03762\",\"alsoIn\":%s,\"score\":0.18}";
  private static final String CROSSREF = "{\"source\":\"CROSSREF\",\"sourceLabel\":\"Crossref\",\"fullText\":false,\"id\":\"10.1/x\","
      + "\"title\":\"A newer study\",\"authors\":[],\"year\":2021,\"snippet\":\"\",\"url\":\"https://doi.org/10.1/x\","
      + "\"importKind\":\"DOI\",\"importId\":\"10.1/x\",\"alsoIn\":[],\"score\":0.09}";
  private static final String WIKI = "{\"source\":\"WIKIPEDIA\",\"sourceLabel\":\"Wikipedia\",\"fullText\":true,\"id\":\"Attention\","
      + "\"title\":\"Attention (machine learning)\",\"authors\":[],\"year\":null,\"snippet\":\"<i>In</i> models\","
      + "\"url\":\"https://en.wikipedia.org/wiki/Attention\",\"importKind\":\"NONE\",\"importId\":null,\"alsoIn\":[],\"score\":0.08}";

  private final List<JsonObject> searches = new CopyOnWriteArrayList<>();
  private final List<String> imports = new CopyOnWriteArrayList<>();

  private void offer(boolean doi, boolean catalog) {
    routeJson("**/api/limits", () -> LIMITS.formatted(doi, catalog));
  }

  private static String event(String name, String json) {
    return "event: " + name + "\ndata: " + json + "\n\n";
  }

  private void answerSearches(java.util.function.IntFunction<String> streamForPage) {
    page.route("**/api/catalog/search/stream", route -> {
      JsonObject body = JsonParser.parseString(route.request().postData()).getAsJsonObject();
      searches.add(body);
      route.fulfill(new Route.FulfillOptions().setContentType("text/event-stream;charset=UTF-8")
          .setBody(streamForPage.apply(body.get("page").getAsInt())));
    });
  }

  private static String firstPage() {
    return event("results", "{\"source\":\"ARXIV\",\"sourceLabel\":\"arXiv\",\"results\":[" + ARXIV.formatted("[]") + "]}")
        + event("failed", "{\"source\":\"CROSSREF\",\"sourceLabel\":\"Crossref\",\"reason\":\"did not answer in time\"}")
        + event("results", "{\"source\":\"WIKIPEDIA\",\"sourceLabel\":\"Wikipedia\",\"results\":[" + WIKI + "]}")
        + event("done", "{\"asked\":[\"arXiv\",\"Crossref\",\"Wikipedia\"],\"results\":["
            + ARXIV.formatted("[\"OpenAlex\"]") + "," + CROSSREF + "," + WIKI + "]}");
  }

  private void openLibrary() {
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    openAddFiles("catalog"); // falls back to Upload where catalog search is not offered
  }

  private void search(String topic) {
    page.locator("#catalog-topic").fill(topic);
    page.locator("#catalog-submit").click();
  }

  @Test
  void thePanelIsShownOnlyToFullAccessAccountsOnServersThatOfferIt() {
    offer(false, false);
    openLibrary();
    assertThat(page.locator("#catalog-search")).isHidden();
    page.unroute("**/api/limits");

    offer(false, true);
    openLibrary();
    assertThat(page.locator("#catalog-search")).isVisible();
    assertThat(page.locator("#catalog-note")).containsText("Your search words are sent to the catalogs you choose");

    routeJson("**/api/me", "{\"subject\":\"smoke-user\",\"authorities\":[\"ROLE_USER\"]}");
    openLibrary();
    assertThat(page.locator("#catalog-search")).isHidden();
  }

  @Test
  void aSearchSendsTheFormAndShowsTheRankedResultsAsTextWithWhatDidNotAnswer() {
    offer(true, true);
    answerSearches(page -> firstPage());
    openLibrary();
    page.locator("#catalog-author").fill("Vaswani");
    page.locator("#catalog-year-from").fill("2015");
    page.locator("#catalog-year-to").fill("2022");
    page.locator("[data-catalog-group=all]").click();
    page.locator("#catalog-choose > summary").click();
    page.locator("#catalog-limit").selectOption("6");
    search("attention");

    assertThat(page.locator("#catalog-status"))
        .hasText("3 results from 3 catalogs. Not answered: Crossref (did not answer in time).");
    var body = searches.getFirst();
    assertEquals("attention", body.get("topic").getAsString());
    assertEquals("Vaswani", body.get("author").getAsString());
    assertEquals(2015, body.get("yearFrom").getAsInt());
    assertEquals(2022, body.get("yearTo").getAsInt());
    assertEquals("all", body.get("sources").getAsString());
    assertEquals(6, body.get("limit").getAsInt());
    assertEquals(1, body.get("page").getAsInt());
    assertTrue(!body.has("siteUrl"));

    var items = page.locator("#catalog-results .catalog-result");
    assertThat(items).hasCount(3);
    assertThat(items.first().locator(".catalog-title")).hasText("Attention <b>Is</b> All You Need");
    assertThat(page.locator("#catalog-results b, #catalog-results i")).hasCount(0);
    assertThat(items.first().locator(".catalog-meta")).containsText("Also in OpenAlex");
    assertThat(items.first().locator(".catalog-details")).hasText("A. Vaswani, N. Shazeer, N. Parmar et al. · 2017");
    var open = items.first().locator("a.catalog-open");
    assertThat(open).hasAttribute("href", "https://arxiv.org/abs/1706.03762");
    assertThat(open).hasAttribute("rel", "noopener noreferrer");
    assertThat(open).hasAttribute("target", "_blank");
    assertThat(items.nth(2).locator(".catalog-snippet")).hasText("<i>In</i> models");
    assertThat(items.nth(2).locator("button.catalog-import")).hasCount(0);
  }

  @Test
  void chipsSortAndTheFullTextFilterNarrowTheList() {
    offer(true, true);
    answerSearches(page -> firstPage());
    openLibrary();
    search("attention");
    assertThat(page.locator("#catalog-chips .catalog-chip")).hasText(new String[] {"All 3", "arXiv 1", "Crossref 1", "Wikipedia 1"});
    page.locator("#catalog-chips .catalog-chip", new com.microsoft.playwright.Page.LocatorOptions().setHasText("Crossref")).click();
    assertThat(page.locator("#catalog-results .catalog-title")).hasText(new String[] {"A newer study"});
    page.locator("#catalog-chips .catalog-chip").first().click();
    page.locator("#catalog-sort").selectOption("newest");
    assertThat(page.locator("#catalog-results .catalog-title"))
        .hasText(new String[] {"A newer study", "Attention <b>Is</b> All You Need", "Attention (machine learning)"});
    page.locator("#catalog-full-text").check();
    assertThat(page.locator("#catalog-results .catalog-title"))
        .hasText(new String[] {"Attention <b>Is</b> All You Need", "Attention (machine learning)"});
  }

  @Test
  void importingUsesThePaperImportForArxivIdsAndDoisWhenTheServerOffersThem() {
    offer(true, true);
    answerSearches(page -> firstPage());
    page.route("**/api/uploads/{arxiv,doi}", route -> {
      imports.add(route.request().url().replaceAll(".*/api/uploads/", "") + " " + route.request().postData()
          + " " + route.request().headers().get("x-workspace-id"));
      route.fulfill(new Route.FulfillOptions().setStatus(201).setContentType("application/json")
          .setBody("{\"key\":\"" + UPLOADS + "paper.pdf\",\"filename\":\"paper.pdf\",\"sizeBytes\":10}"));
    });
    openLibrary();
    search("attention");
    var items = page.locator("#catalog-results .catalog-result");
    items.first().locator("button.catalog-import").click();
    assertThat(items.first().locator(".catalog-import-status"))
        .hasText("Imported as “paper.pdf”. Its progress is shown in the library.");
    assertThat(items.first().locator("button.catalog-import")).hasText("Imported");
    assertThat(items.first().locator("button.catalog-import")).isDisabled();
    items.nth(1).locator("button.catalog-import").click();
    assertThat(items.nth(1).locator("button.catalog-import")).hasText("Imported");
    assertEquals(List.of("arxiv {\"arxivId\":\"1706.03762\"} " + WORKSPACE_ID, "doi {\"doi\":\"10.1/x\"} " + WORKSPACE_ID), imports);
  }

  @Test
  void openTextsAreImportedByCatalogAndIdOnlyWhenTheServerOffersIt() {
    String book = "{\"source\":\"GUTENBERG\",\"sourceLabel\":\"Project Gutenberg\",\"fullText\":true,\"id\":\"1342\","
        + "\"title\":\"Pride and Prejudice\",\"authors\":[\"Austen, Jane\"],\"year\":null,\"snippet\":\"Public domain\","
        + "\"url\":\"https://www.gutenberg.org/ebooks/1342\",\"importKind\":\"TEXT\",\"importId\":\"1342\","
        + "\"alsoIn\":[],\"score\":0.1}";
    routeJson("**/api/limits", () -> LIMITS.formatted(true, true).replace("\"doi\":true}", "\"doi\":true,\"catalogText\":true}"));
    answerSearches(page -> event("done", "{\"asked\":[\"Project Gutenberg\"],\"results\":[" + book + "]}"));
    page.route("**/api/uploads/catalog-text", route -> {
      imports.add(route.request().postData());
      route.fulfill(new Route.FulfillOptions().setStatus(201).setContentType("application/json")
          .setBody("{\"key\":\"" + UPLOADS + "pride.txt\",\"filename\":\"Pride and Prejudice - gutenberg-1342.txt\","
              + "\"sizeBytes\":10}"));
    });
    openLibrary();
    search("pride");
    var item = page.locator("#catalog-results .catalog-result").first();

    item.locator("button.catalog-import").click();

    assertThat(item.locator(".catalog-import-status"))
        .hasText("Imported as “Pride and Prejudice - gutenberg-1342.txt”. Its progress is shown in the library.");
    assertEquals(List.of("{\"source\":\"GUTENBERG\",\"id\":\"1342\"}"), imports);

    // The import status appears before automatic screening. Wait for screening before navigating away.
    assertThat(page.locator("#page-status")).containsText("Screening has started");
    assertEquals(UPLOADS + "pride.txt", JsonParser.parseString(singleCall("POST", "/api/indexing-jobs/s3").body())
        .getAsJsonObject().get("key").getAsString());
    page.unrouteAll();
    offer(true, true); // a server without the catalog-text import
    answerSearches(page -> event("done", "{\"asked\":[\"Project Gutenberg\"],\"results\":[" + book + "]}"));
    openLibrary();
    search("pride");
    var again = page.locator("#catalog-results .catalog-result").first();
    assertThat(again.locator(".catalog-title")).hasText("Pride and Prejudice");
    assertThat(again.locator("a.catalog-open")).isVisible();
    assertThat(again.locator("button.catalog-import")).hasCount(0);
  }

  @Test
  void withoutDoiImportDoiResultsOnlyOpenAndAFailedImportCanBeRetried() {
    offer(false, true);
    answerSearches(page -> firstPage());
    page.route("**/api/uploads/arxiv", route -> route.fulfill(new Route.FulfillOptions().setStatus(422)
        .setContentType("application/problem+json").setBody("{\"detail\":\"The licence does not allow storing it.\"}")));
    openLibrary();
    search("attention");
    var items = page.locator("#catalog-results .catalog-result");
    assertThat(page.locator("#catalog-status")).containsText("3 results");
    assertThat(items).hasCount(3);
    assertThat(items.nth(1).locator(".catalog-title")).hasText("A newer study");
    assertThat(items.nth(1).locator("button.catalog-import")).hasCount(0);
    items.first().locator("button.catalog-import").click();
    assertThat(items.first().locator(".catalog-import-status")).hasText("Not imported. The licence does not allow storing it.");
    assertThat(items.first().locator("button.catalog-import")).isEnabled();
    browserErrors.removeIf(error -> error.contains("422") || error.contains("uploads/arxiv"));
  }

  @Test
  void eachResultCopiesItsBibtex() {
    context.grantPermissions(List.of("clipboard-read", "clipboard-write"),
        new com.microsoft.playwright.BrowserContext.GrantPermissionsOptions().setOrigin(baseUrl));
    offer(true, true);
    answerSearches(page -> firstPage());
    openLibrary();
    search("attention");
    var arxiv = page.locator("#catalog-results .catalog-result").first();

    arxiv.locator(".catalog-bibtex").click();

    assertThat(arxiv.locator(".catalog-bibtex")).hasText("BibTeX copied");
    String bib = String.valueOf(page.evaluate("() => navigator.clipboard.readText()"));
    assertTrue(bib.startsWith("@misc{vaswani2017attention,"), bib);
    assertTrue(bib.contains("title = {Attention <b>Is</b> All You Need}"), bib);
    assertTrue(bib.contains("author = {A. Vaswani and N. Shazeer and N. Parmar and J. Uszkoreit}"), bib);
    assertTrue(bib.contains("eprint = {1706.03762}"), bib);
  }

  @Test
  void loadMoreAsksForTheNextPageAndAddsOnlyNewResults() {
    offer(true, true);
    answerSearches(page -> page == 1 ? firstPage()
        : event("done", "{\"asked\":[\"Crossref\"],\"results\":[" + CROSSREF + ","
            + CROSSREF.replace("10.1/x", "10.1/y").replace("A newer study", "Page two study") + "]}"));
    openLibrary();
    search("attention");
    assertThat(page.locator("#catalog-more")).isVisible();
    page.locator("#catalog-more").click();
    assertThat(page.locator("#catalog-results .catalog-result")).hasCount(4);
    assertThat(page.locator("#catalog-results .catalog-title").last()).hasText("Page two study");
    assertEquals(2, searches.get(1).get("page").getAsInt());
    assertEquals("attention", searches.get(1).get("topic").getAsString());
  }

  @Test
  void theFormSaysWhatIsMissingBeforeAskingAnyCatalog() {
    offer(true, true);
    answerSearches(page -> firstPage());
    openLibrary();
    page.locator("#catalog-submit").click();
    assertThat(page.locator("#catalog-topic-error")).hasText("Enter a topic or an author.");
    assertThat(page.locator("#catalog-topic")).isFocused();
    page.locator("#catalog-year-from").fill("20x5");
    search("attention");
    assertThat(page.locator("#catalog-topic-error")).isHidden();
    assertThat(page.locator("#catalog-year-from-error")).hasText("Enter four digits, for example 2020.");
    assertThat(page.locator("#catalog-year-from")).hasAttribute("aria-invalid", "true");
    assertThat(page.locator("#catalog-year-from")).isFocused();
    page.locator("#catalog-year-from").fill("2020");
    page.locator("#catalog-year-to").fill("2010");
    search("attention");
    assertThat(page.locator("#catalog-year-to-error")).hasText("This is before the first year.");
    assertEquals(0, searches.size());
  }

  @Test
  void singleCatalogsReplaceTheGroupAndAGroupReplacesThem() {
    offer(true, true);
    answerSearches(page -> firstPage());
    openLibrary();
    page.locator("#catalog-choose > summary").click();
    page.locator("#catalog-single input[value=arxiv]").check();
    page.locator("#catalog-single input[value=crossref]").check();
    assertThat(page.locator("#catalog-choose-summary")).hasText("Choose catalogs (2 chosen)");
    assertThat(page.locator("[data-catalog-group][aria-pressed=true]")).hasCount(0);
    search("attention");
    assertThat(page.locator("#catalog-status")).containsText("3 results");
    assertEquals("arxiv,crossref", searches.getLast().get("sources").getAsString());

    page.locator("[data-catalog-group=legal]").click();
    assertThat(page.locator("#catalog-single input:checked")).hasCount(0);
    search("attention");
    assertThat(page.locator("#catalog-status")).containsText("3 results");
    assertEquals("legal", searches.getLast().get("sources").getAsString());
  }

  @Test
  void aWebpageNeedsOnlyItsAddress() {
    offer(true, true);
    answerSearches(page -> firstPage());
    openLibrary();
    page.locator("#webpage-links > summary").click();
    page.locator("#catalog-site").fill("http://course.example/");
    page.locator("#webpage-submit").click();
    assertThat(page.locator("#catalog-site-error")).hasText("Enter an address that starts with https://");
    assertEquals(0, searches.size());
    page.locator("#catalog-site").fill("https://course.example/");
    page.locator("#webpage-submit").click();
    assertThat(page.locator("#catalog-status")).containsText("3 results");
    assertEquals("https://course.example/", searches.getFirst().get("siteUrl").getAsString());
    assertEquals("webpage", searches.getFirst().get("sources").getAsString());
    assertTrue(!searches.getFirst().has("topic"));
  }

  @Test
  void automaticSaysWhichFieldItChoseAndWhichCatalogsItAsked() {
    offer(true, true);
    answerSearches(page -> event("results", "{\"source\":\"WIKIPEDIA\",\"sourceLabel\":\"Wikipedia\",\"results\":["
        + WIKI + "]}") + event("done", "{\"asked\":[\"EUR-Lex\",\"Wikipedia\"],\"route\":\"Legal\",\"results\":["
        + WIKI + "]}"));
    openLibrary();
    assertThat(page.locator("[data-catalog-group]").first()).hasText("Automatic");
    assertThat(page.locator("[data-catalog-group][aria-pressed=true]")).hasText("Automatic");
    search("GDPR fines");

    assertThat(page.locator("#catalog-status")).hasText("Automatic chose Legal: EUR-Lex, Wikipedia. 1 result from 2 catalogs.");
    assertEquals("auto", searches.getFirst().get("sources").getAsString());
  }

  @Test
  void aRefusedSearchIsShownAsAnError() {
    offer(true, true);
    page.route("**/api/catalog/search/stream", route -> route.fulfill(new Route.FulfillOptions().setStatus(429)
        .setContentType("application/problem+json").setBody("{\"detail\":\"Too many requests. Wait a minute.\"}")));
    openLibrary();
    search("attention");
    assertThat(page.locator("#catalog-status")).hasText("The search failed. Too many requests. Wait a minute.");
    assertThat(page.locator("#catalog-status")).hasClass(java.util.regex.Pattern.compile(".*error.*"));
    assertThat(page.locator("#catalog-submit")).isEnabled();
    browserErrors.removeIf(error -> error.contains("429") || error.contains("catalog/search"));
  }

  @Test
  void onAPhoneTheControlsAreTouchSizedAndNothingScrollsSideways() {
    page.setViewportSize(375, 800);
    offer(true, true);
    answerSearches(page -> firstPage());
    openLibrary();
    search("attention");
    assertThat(page.locator("#catalog-results .catalog-result")).hasCount(3);
    Object small = page.evaluate("""
        () => [...document.querySelectorAll('#catalog-search input:not([type=checkbox]), #catalog-search select, '
            + '#catalog-search button, #catalog-search a.catalog-open')]
          .filter(el => el.offsetParent !== null && el.getBoundingClientRect().height < 44)
          .map(el => (el.id || el.className) + ':' + Math.round(el.getBoundingClientRect().height))
        """);
    assertEquals(List.of(), small);
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));
  }
}
