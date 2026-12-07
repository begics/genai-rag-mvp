package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Static operations guide. */
@Tag("frontend")
class FrontendGuideSmokeTest extends FrontendSmokeSupport {
  @Test
  void opsGuideExplainsActualPracticesAndBoundariesOnBothPagesWithoutJavascript() {
    try (BrowserContext staticContext = browser.newContext(
        new Browser.NewContextOptions().setJavaScriptEnabled(false))) {
      Page staticPage = staticContext.newPage();
      for (String path : List.of("/assistant")) {
        staticPage.navigate(baseUrl + path);
        var guide = staticPage.locator("#ops-guide");
        assertThat(guide).isVisible();
        assertThat(guide.locator("h2")).hasText("DevOps, MLOps & LLMOps in this app");
        assertThat(guide.locator(".ops-guide-card")).hasCount(3);
        assertThat(guide).containsText("not a live status dashboard");
        assertThat(guide).containsText("GitHub Actions");
        assertThat(guide).containsText("Flyway");
        assertThat(guide).containsText("golden sets");
        assertThat(guide).containsText("estimated CHF");
        assertThat(guide).containsText("no training pipeline");
        assertThat(guide).containsText("Unknown cost");
        for (String source : List.of("PostgreSQL 17", "NIST", "SQLite", "OpenAlex")) {
          assertThat(guide).containsText(source);
        }
        assertThat(guide).containsText("require review");
        guide.locator("summary").click();
        assertThat(guide.locator("ol li")).hasCount(4);
        assertThat(guide.locator("ol")).isVisible();
        staticPage.setViewportSize(375, 812);
        assertEquals(1, ((Number) staticPage.evaluate("""
            () => {
              const cards = [...document.querySelectorAll('.ops-guide-card')];
              return new Set(cards.map(card => Math.round(card.getBoundingClientRect().x))).size;
            }
            """)).intValue(), "Ops cards must stack on mobile");
        assertTrue((Boolean) staticPage.evaluate("""
            () => [...document.querySelectorAll('#ops-guide, #ops-guide *')].every(element =>
              element.getBoundingClientRect().right <= innerWidth)
            """), "Ops guide must not overflow a mobile viewport");
        staticPage.setViewportSize(1280, 720);
      }
      assertEquals(List.of(), apiCalls, "Static Ops explanations must not call the backend");
    }
  }

  @Test
  void accessDeniedPageCanSignOutWithCsrfProtection() {
    var csrfHeader = new java.util.concurrent.atomic.AtomicReference<String>();
    page.route("**/logout", route -> {
      csrfHeader.set(route.request().headers().get("x-xsrf-token"));
      route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
          .setStatus(204).setHeaders(java.util.Map.of("X-Logout-Location", baseUrl + "/login-failed.html")));
    });
    page.navigate(baseUrl + "/access-denied.html");
    assertThat(page.locator("h1")).hasText("Access denied");
    page.locator("#logout-button").click();
    assertThat(page.locator("h1")).hasText("Sign-in could not be completed");
    assertEquals(CSRF_TOKEN, csrfHeader.get());
  }

}
