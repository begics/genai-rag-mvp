package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Standalone GUI concept routes use live page workflows and remain responsive. */
@Tag("frontend")
class FrontendMockupsSmokeTest extends FrontendSmokeSupport {
  @Test
  void eachConceptLoadsItsLandingOnMobileAndDesktop() {
    List<String[]> concepts = List.of(
        new String[] {"answer-notebook", "ask", "Answer Notebook"},
        new String[] {"search-library", "ask", "Search Library"},
        new String[] {"evidence-review-desk", "files", "Evidence Review Desk"});

    for (String[] concept : concepts) {
      page.setViewportSize(375, 812);
      page.navigate(nextBaseUrl + "/mockups/" + concept[0] + ".html");
      page.waitForFunction("() => window.__prototypeLoaded === true");

      assertThat(page.locator("body")).hasAttribute("data-concept", concept[0]);
      assertThat(page.locator(".prototype-brand small")).hasText(concept[2] + " concept");
      assertThat(page.locator(".live-data-note")).containsText("affect real data");
      assertThat(page.locator("#login-link")).hasAttribute("href", "/sign-in?returnTo=mockup-" + concept[0]);
      assertThat(page.locator(".prototype-nav a[aria-current=page]")).hasCount(1);
      assertThat(page.locator(".prototype-nav a[data-full-access]")).hasCount(2);
      assertThat(page.locator(".prototype-nav a[data-full-access]").first()).isVisible();
      assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));

      page.setViewportSize(1280, 900);
      assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));

      for (String view : List.of("ask", "files", "ops")) {
        page.setViewportSize(375, 812);
        page.navigate(nextBaseUrl + "/mockups/" + concept[0] + ".html?view=" + view);
        page.waitForFunction("() => window.__prototypeLoaded === true");
        assertThat(page.locator(".prototype-nav a[aria-current=page]")).hasAttribute("data-view", view);
        assertThat(page.locator("#prototype-content main")).isVisible();
        assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));
      }
    }
  }

  @Test
  void searchLibraryBrowsesLiveDocumentsAndQueriesTheWorkspace() {
    page.route("**/api/documents/doc-1/content*", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("{\"documentId\":\"doc-1\",\"filename\":\"handbook.pdf\","
                + "\"text\":\"First indexed passage for preview.\",\"matchOffset\":0}")));
    page.setViewportSize(375, 812);
    page.navigate(nextBaseUrl + "/mockups/search-library.html");
    page.waitForFunction("() => window.__prototypeLoaded === true");

    assertThat(page.locator("#prototype-document-filter")).isVisible();
    assertThat(page.locator("#prototype-document-results")).containsText("handbook.pdf");
    page.locator("#prototype-document-results button").click();
    assertThat(page.locator("#prototype-document-preview")).containsText("First indexed passage for preview.");
    assertThat(page.locator("#prototype-document-results button")).hasAttribute("aria-pressed", "true");
    assertThat(page.locator(".prototype-query-scope")).containsText("whole workspace");

    page.locator("#question").fill("When is maintenance scheduled?");
    page.waitForResponse(response -> response.url().endsWith("/api/agent/query/stream")
            && response.request().method().equals("POST"),
        () -> page.locator("#ask-button").click());
    assertTrue(apiCalls.stream().anyMatch(call -> call.path().equals("/api/agent/query/stream")
        && call.body().contains("\"source\":null")));
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));
  }

  @Test
  void conceptTabsRespectFullAccessAndOperationsLoadsThroughTheConceptRoute() {
    page.route("**/api/me", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("{\"subject\":\"reader\",\"authorities\":[\"ROLE_USER\"]}")));
    page.navigate(nextBaseUrl + "/mockups/answer-notebook.html?view=ops");

    assertThat(page.locator("#prototype-status")).containsText("only available");
    assertThat(page.locator(".prototype-nav a[data-view=files]")).isHidden();
    assertThat(page.locator(".prototype-nav a[data-view=ops]")).isHidden();
  }
}