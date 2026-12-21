package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.LoadState;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Ask page: the memo's Studio buttons write a briefing, a study guide or the open questions from the sources, and the
 * memo can be checked claim by claim against them.
 */
@Tag("frontend")
class FrontendMemoStudioTest extends FrontendSmokeSupport {
  private final List<String> asked = new CopyOnWriteArrayList<>();

  private void answer(int status, String body) {
    page.route("**/api/query", route -> {
      asked.add(route.request().postData());
      route.fulfill(new Route.FulfillOptions().setStatus(status).setContentType("application/json").setBody(body));
    });
  }

  private void openMemo() {
    page.navigate(nextBaseUrl + "/assistant");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.waitForLoadState(LoadState.NETWORKIDLE);
    page.locator("#open-memo").click();
    assertThat(page.locator("#memo-panel")).isVisible();
  }

  @Test
  void aBriefingIsAddedWithItsSourcesFromABroadQuestion() {
    answer(200, "{\"answer\":\"Maintenance starts on Sunday [1].\",\"sources\":[{\"documentId\":\"doc-1\","
        + "\"source\":\"handbook.pdf\",\"chunk\":2,\"excerpt\":\"Sunday\",\"pageNumber\":3}]}");
    openMemo();
    var studio = page.locator("#memo-panel .memo-studio button");
    assertThat(studio).hasText(new String[] {"Briefing", "Study guide", "Open questions"});

    page.locator("#memo-panel .memo-studio-briefing").click();

    assertThat(page.locator("#memo-panel .memo-status")).hasText("Briefing added to the memo.");
    assertEquals("""
        ## Briefing

        Maintenance starts on Sunday [1].

        Sources:
        [1] handbook.pdf, passage 3, PDF page 3
        """, page.locator("#memo-text").inputValue());
    assertThat(page.locator("#open-memo")).hasText("Memo (1)");
    assertEquals(1, asked.size());
    assertTrue(asked.get(0).contains("\"question\":\"Summarize these documents as a briefing"), asked.get(0));
    assertThat(page.locator("#memo-panel .memo-studio-briefing")).isFocused();
    assertThat(page.locator("#memo-panel .memo-studio-briefing")).isEnabled();
  }

  @Test
  void aPausedServiceAddsNothingAndSaysWhy() {
    answer(503, "{\"status\":503,\"code\":\"OPERATING_MODE_SUSPENDED\",\"message\":\"Answering is paused: provider outage.\"}");
    openMemo();

    page.locator("#memo-panel .memo-studio-gaps").click();

    assertThat(page.locator("#memo-panel .memo-status")).containsText("paused");
    assertEquals("", page.locator("#memo-text").inputValue());
    assertThat(page.locator("#open-memo")).hasText("Memo");
    browserErrors.removeIf(error -> error.contains("/api/query") || error.contains("status of 503"));
  }

  @Test
  void theMemoIsCheckedClaimByClaimAndEveryValueIsText() {
    List<String> sent = new CopyOnWriteArrayList<>();
    page.route("**/api/drafts/verify", route -> {
      sent.add(route.request().postData());
      route.fulfill(new Route.FulfillOptions().setContentType("application/json").setBody("""
          {"claims":[
            {"text":"Maintenance starts on Sunday.","verdict":"SUPPORTED","copiedShare":0.8,
             "sources":[{"documentId":"d","source":"handbook.pdf","chunk":2,"excerpt":"e","pageNumber":3}]},
            {"text":"<img src=x onerror=window.pwned=1> moved to Mars.","verdict":"NO_EVIDENCE","copiedShare":0,"sources":[]}],
           "supported":1,"notSupported":0,"noEvidence":1,"truncated":true}"""));
    });
    openMemo();
    page.locator("#memo-text").fill("Maintenance starts on Sunday. The team moved to Mars.");

    page.locator("#memo-panel .memo-verify").click();

    assertThat(page.locator("#memo-check-title")).hasText("Check: 1 supported, 0 not supported, 1 with nothing found");
    var claims = page.locator(".memo-check-list li");
    assertThat(claims).hasCount(2);
    assertThat(claims.nth(0)).containsText("Supported");
    assertThat(claims.nth(0)).containsText("80% word for word from a passage");
    assertThat(claims.nth(0)).containsText("handbook.pdf, passage 3, PDF page 3");
    assertThat(claims.nth(1)).containsText("Nothing found");
    assertThat(claims.nth(1)).containsText("<img src=x onerror=window.pwned=1> moved to Mars.");
    assertThat(page.locator(".memo-check img")).hasCount(0);
    assertThat(page.locator(".memo-check-more")).hasText("Only the first twelve claims were checked.");
    assertEquals(List.of("{\"text\":\"Maintenance starts on Sunday. The team moved to Mars.\"}"), sent);
  }
}
