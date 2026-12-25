package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Route;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Library: search inside the text of the searchable files. */
@Tag("frontend")
class FrontendPassageSearchTest extends FrontendSmokeSupport {
  private static final String FOUND = """
      {"results":[
       {"documentId":"doc-1","source":"handbook.pdf","passage":3,"page":2,"score":0.8,"text":"<img src=x onerror=window.pwned=1> The notice period is three months."},
       {"documentId":"gone","source":"old.txt","passage":1,"page":null,"score":0.4,"text":"Another passage."}]}""";

  private void answer(int status, String body) {
    page.route("**/api/search", route -> route.fulfill(new Route.FulfillOptions().setStatus(status)
        .setContentType("application/json").setBody(body)));
  }

  private void openLibrary() {
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
  }

  @Test
  void findsPassagesAndOpensOneInItsFile() {
    answer(200, FOUND);
    page.route("**/api/documents/doc-1/content?chunk=2", route -> route.fulfill(new Route.FulfillOptions()
        .setContentType("application/json").setBody("{\"text\":\"The notice period is three months.\"}")));
    openLibrary();
    page.locator("#search-input").fill("notice period");
    var request = page.waitForRequest("**/api/search", () -> page.locator("#passage-search-button").click());
    assertEquals("{\"query\":\"notice period\"}", request.postData());
    assertEquals(WORKSPACE_ID, request.headerValue("X-Workspace-ID"));

    assertThat(page.locator("#passage-heading")).hasText("Passages for “notice period”");
    assertThat(page.locator("#passage-status")).hasText("2 passages, best match first.");
    var items = page.locator("#passage-list li");
    assertThat(items).hasCount(2);
    assertThat(items.first()).containsText("Passage 3 · page 2");
    assertThat(items.first().locator("img")).hasCount(0);
    assertThat(items.nth(1).locator("button")).hasCount(0); // the file is not in this list any more
    assertThat(page.locator(".table-wrap")).isHidden();

    items.first().getByText("Open passage").click();
    assertThat(page.locator("#detail-panel")).containsText("handbook.pdf");
    assertThat(page.locator("#detail-panel")).containsText("The notice period is three months.");
    assertThat(items).hasCount(2); // the results stay for the next one

    page.locator("#passage-close").click();
    assertThat(page.locator("#passage-results")).isHidden();
    assertThat(page.locator(".table-wrap")).isVisible();
    assertThat(page.locator("#search-input")).isFocused();
  }

  @Test
  void enterSearchesAndNothingFoundSaysWhatIsSearched() {
    answer(200, "{\"results\":[]}");
    openLibrary();
    page.locator("#passage-search-button").click();
    assertThat(page.locator("#passage-results")).isHidden();
    assertThat(page.locator("#page-status")).containsText("Enter what to look for");
    page.locator("#search-input").fill("unicorn");
    page.locator("#search-input").press("Enter");
    assertThat(page.locator("#passage-status"))
        .hasText("No passage found. Only files marked Searchable are searched.");
    page.locator("[data-library-view=all]").click(); // choosing a tab or filter goes back to the files
    assertThat(page.locator("#passage-results")).isHidden();
    assertThat(page.locator(".table-wrap")).isVisible();
  }

  @Test
  void aFailureIsShownAndCanBeRetried() {
    answer(503, "{\"status\":503,\"message\":\"The AI model provider is busy.\"}");
    openLibrary();
    page.locator("#search-input").fill("notice");
    page.locator("#passage-search-button").click();
    assertThat(page.locator("#passage-status")).containsText("The search failed.");
    assertThat(page.locator("#passage-search-button")).isEnabled();
    browserErrors.removeIf(error -> error.contains("503") || error.contains("api/search"));
  }

  @Test
  void onAPhoneTheControlsAreTouchSizedAndNothingScrollsSideways() {
    page.setViewportSize(375, 800);
    answer(200, FOUND);
    openLibrary();
    page.locator("#search-input").fill("notice");
    page.locator("#passage-search-button").click();
    assertThat(page.locator("#passage-list li")).hasCount(2);
    assertEquals(0, page.evaluate("""
        () => [...document.querySelectorAll('#passage-search-button, #passage-results button')]
          .filter(el => el.getBoundingClientRect().height < 44).length
        """));
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));
  }
}
