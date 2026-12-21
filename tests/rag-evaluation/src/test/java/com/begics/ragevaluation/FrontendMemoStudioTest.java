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

/** Ask page: the memo's Studio buttons write a briefing, a study guide or the open questions from the sources. */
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
}
