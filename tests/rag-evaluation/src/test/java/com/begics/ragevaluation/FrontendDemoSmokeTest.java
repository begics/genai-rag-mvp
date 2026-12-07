package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import java.nio.file.Files;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The how-it-works map, guided invoice example and static operations guide. */
@Tag("frontend")
class FrontendDemoSmokeTest extends FrontendSmokeSupport {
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
  void howItWorksMapFitsOneScreenNamesConfiguredComponentsAndExplainsEveryStep() {
    page.setViewportSize(1280, 800);
    page.navigate(baseUrl + "/how-it-works",
        new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.NETWORKIDLE));
    var map = page.locator("#how-map");
    assertThat(map.locator(".how-map-row")).hasCount(2);
    assertThat(map.locator(".how-map-row").nth(0).locator(".how-map-step")).hasCount(8);
    assertThat(map.locator(".how-map-row").nth(1).locator(".how-map-step")).hasCount(7);
    assertThat(page.locator("#how-status")).hasText(
        "Configured provider: Offline demo mode. Answer model: canned demo response. Configuration does not indicate availability.");
    assertThat(map.locator("[data-step=answer] .how-map-component")).hasText("canned demo response");
    assertThat(map.locator("[data-step=rerank] .how-map-component")).hasText("pass-through");
    assertThat(map.locator("[data-step=check] .how-map-component")).hasText("Deterministic local check");
    assertThat(page.locator("main")).containsText("not recorded events");
    assertThat(page.locator("main")).containsText("does not check whether each service is running");

    for (var button : map.locator(".how-map-button").all()) {
      button.click();
      assertThat(button).hasAttribute("aria-expanded", "true");
      assertThat(map.locator(".how-map-button[aria-expanded=true]")).hasCount(1);
      var panel = map.locator(".how-map-panel");
      assertThat(panel).containsText("What happens:");
      assertThat(panel).containsText("What can go wrong:");
      assertThat(panel).containsText("How you notice:");
      assertTrue((Boolean) map.evaluate(
          """
          element => {
            element.scrollIntoView({block: 'start'});
            const rect = element.getBoundingClientRect();
            return rect.top >= 0 && rect.bottom <= innerHeight
                && document.documentElement.scrollWidth <= innerWidth;
          }
          """),
          "The map must fit one 1280x800 screen with " + button.innerText() + " selected");
    }
    map.locator("[data-step=check] .how-map-button").click();
    assertThat(map.locator(".how-map-panel")).containsText("off-topic answer can pass");
    map.locator("[data-step=rerank] .how-map-button").click();
    assertThat(map.locator(".how-map-panel")).containsText("configured result limit");

    page.locator("[data-step=scan] .how-map-button").focus();
    page.keyboard().press("Enter");
    assertThat(map.locator(".how-map-panel-title")).hasText("Indexing · Virus scan");

    page.setViewportSize(390, 844);
    assertThat(map.locator(".how-map-panel")).isHidden();
    assertThat(map.locator("[data-step=scan] .how-map-inline")).isVisible();
    assertThat(map.locator("[data-step=embed] .how-map-inline")).isHidden();
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"),
        "The step list must not overflow a phone screen");
    assertEquals(List.of("GET /api/pipeline-info"),
        apiCalls.stream().map(call -> call.method() + " " + call.path()).toList());
  }

  @Test
  void howItWorksProvidesBusinessContextAndFictionalInvoiceInstructions() throws Exception {
    page.navigate(baseUrl + "/how-it-works");
    assertThat(page.locator(".brand-name")).hasText("RAG assistant - begic.ai");
    assertThat(page.locator("main")).containsText("Slaven Begic");
    assertThat(page.locator("a[href='mailto:slaven@begic.ai']")).isVisible();
    assertThat(page.locator("main")).containsText("upload the downloaded invoice");
    assertThat(page.locator("main")).containsText("may incur costs");
    assertThat(page.locator("#invoice-demo")).containsText("accounts payable");
    assertThat(page.locator("#invoice-demo")).containsText("does not pay or approve invoices for payment");
    assertThat(page.locator("#invoice-demo")).containsText("Your knowledge");
    assertThat(page.locator("#invoice-demo")).containsText("CHF 125.00 and 2026-02-14");
    assertTrue((Boolean) page.evaluate("""
        () => !!(document.querySelector('#invoice-demo').compareDocumentPosition(
            document.querySelector('#how-map')) & Node.DOCUMENT_POSITION_FOLLOWING)
        """));
    assertThat(page.locator("a[download]")).hasAttribute("href", "/samples/example-invoice.txt");
    assertTrue(Files.readString(publicDirectory.resolve("samples/example-invoice.txt"))
        .contains("FICTIONAL SAMPLE INVOICE"));
  }

  @Test
  void howItWorksReportsMissingModelAndCanRetry() {
    page.route("**/api/pipeline-info", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions()
            .setStatus(200).setContentType("application/json").setBody("{\"provider\":\"test\"}")));
    page.navigate(baseUrl + "/how-it-works");
    assertThat(page.locator("#how-status")).containsText("did not provide the configured answer model");
    assertThat(page.locator("#how-retry")).isVisible();
    assertThat(page.locator("[data-step=answer] .how-map-component")).hasText("Answer model");
    page.unroute("**/api/pipeline-info");
    page.locator("#how-retry").click();
    assertThat(page.locator("#how-status")).containsText("Answer model: canned demo response");
    assertThat(page.locator("#how-retry")).isHidden();
  }

  @Test
  void howItWorksShowsTheGeneralMapToAnonymousVisitors() {
    signedIn = false;
    page.navigate(baseUrl + "/how-it-works",
        new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.NETWORKIDLE));
    assertThat(page.locator("#how-status")).containsText("Showing the general map.");
    assertThat(page.locator("#how-status a")).hasAttribute("href", "/sign-in?returnTo=how-it-works");
    assertThat(page.locator("[data-step=answer] .how-map-component")).hasText("Answer model");
    assertThat(page.locator(".how-map-step")).hasCount(15);
    for (String path : List.of("/", "/files")) {
      page.navigate(baseUrl + path,
          new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.NETWORKIDLE));
      assertEquals(1, page.locator("nav a[href='/how-it-works']").count(), path);
    }
  }
}
