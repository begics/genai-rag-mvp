package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Public demo, the how-it-works map and the static operations guide. */
@Tag("frontend")
class FrontendDemoSmokeTest extends FrontendSmokeSupport {
  @Test
  void opsGuideExplainsActualPracticesAndBoundariesOnBothPagesWithoutJavascript() {
    try (BrowserContext staticContext = browser.newContext(
        new Browser.NewContextOptions().setJavaScriptEnabled(false))) {
      Page staticPage = staticContext.newPage();
      for (String path : List.of("/", "/demo.html")) {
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
  void demoShowsTheThreeRagStagesAndAnswersFromPreparedSamplesOnly() {
    page.navigate(baseUrl + "/demo.html");

    assertThat(page.locator(".rag-stages li")).hasCount(3);
    assertThat(page.locator(".rag-stages li small")).hasText(new String[] {
        "rag-service · preparation", "rag-service · retrieval", "rag-service · generation"});
    assertThat(page.locator("#answer")).isHidden();

    page.locator("button[data-question]").first().click();

    assertThat(page.locator("#answer")).isVisible();
    assertThat(page.locator("#answer-text")).containsText("reviewed by a subject-matter expert");
    assertThat(page.locator("#source-list li")).hasText(new String[] {"Responsible AI guide · passage 2"});
    assertThat(page.locator("#demo-status")).containsText("no AI provider was contacted");

    page.locator("#question-input").fill("What is the weather in Zurich?");
    page.locator("#question-form button[type=submit]").click();

    assertThat(page.locator("#answer-text")).containsText("do not contain a prepared answer");
    assertThat(page.locator("#source-list li")).hasText(new String[] {"No supporting sample passage found"});
    assertEquals(List.of(), apiCalls, "The public demo must not call the backend");
  }

  @Test
  void demoMapShowsThePreparedPathAndOnePreparedFailureWithoutMeasurements() {
    page.navigate(baseUrl + "/demo.html");
    var map = page.locator("#demo-map");
    assertThat(map.locator(".how-map-step")).hasCount(15);
    assertThat(map.locator(".is-on-path")).hasCount(0);
    assertThat(page.locator("#demo-debrief")).isHidden();

    page.locator("button[data-question]").first().click();
    assertThat(map.locator(".is-on-path")).hasCount(6);
    assertThat(map.locator("[data-step=plan]")).hasClass(java.util.regex.Pattern.compile("is-skipped"));
    assertThat(map.locator(".how-map-marker")).hasCount(0);
    assertThat(page.locator("#demo-debrief")).isHidden();
    assertThat(map.locator(".how-map-panel-title")).hasText("Answering · Grounding check");

    page.locator("#question-input").fill("What is the weather in Zurich?");
    page.locator("#question-form button[type=submit]").click();
    assertThat(map.locator(".is-on-path")).hasCount(4);
    assertThat(map.locator("[data-step=rerank]")).hasClass(java.util.regex.Pattern.compile("is-on-path"));
    assertThat(map.locator("[data-step=answer]")).hasClass(java.util.regex.Pattern.compile("is-skipped"));
    assertThat(map.locator("[data-step=search] .how-map-marker")).hasText("1");
    assertThat(page.locator("#demo-debrief li")).hasCount(1);
    assertThat(page.locator("#demo-debrief")).containsText("What broke");
    assertThat(page.locator("#demo-debrief")).containsText("How to fix");
    assertThat(page.locator("#demo-debrief")).containsText("Verify");
    assertThat(page.locator("#demo-debrief")).containsText("Write it down");
    assertThat(map.locator(".how-map-time")).hasCount(0);
    assertThat(page.locator("#demo-map-section")).containsText("no time is measured");
    assertEquals(List.of(), apiCalls, "The public demo must not call the backend");
  }

  @Test
  void demoOpsFiguresAreClearlyFictionalAndFitMobileWithoutBackendCalls() {
    page.setViewportSize(375, 812);
    page.navigate(baseUrl + "/demo.html");
    var metrics = page.locator("#sample-ops");
    assertThat(metrics).containsText("Invented figures for illustration only");
    assertThat(metrics.locator(".ops-metric")).hasCount(4);
    assertThat(metrics.locator(".ops-metric-status")).hasCount(4);
    assertThat(metrics).containsText("Feedback is not a correctness test");
    assertThat(metrics).containsText("not service uptime");
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"),
        "The demo must not overflow a phone screen");
    assertEquals(List.of(), apiCalls, "The public demo must not call the backend");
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
    assertThat(page.locator("#how-status")).hasText("Configured provider: Offline demo mode.");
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
      assertTrue((Boolean) page.evaluate(
          "() => document.documentElement.scrollHeight <= innerHeight && document.documentElement.scrollWidth <= innerWidth"),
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
  void howItWorksShowsTheGeneralMapToAnonymousVisitors() {
    signedIn = false;
    page.navigate(baseUrl + "/how-it-works",
        new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.NETWORKIDLE));
    assertThat(page.locator("#how-status")).containsText("Showing the general map.");
    assertThat(page.locator("#how-status a")).hasAttribute("href", "/oauth2/authorization/keycloak");
    assertThat(page.locator("[data-step=answer] .how-map-component")).hasText("Answer model");
    assertThat(page.locator(".how-map-step")).hasCount(15);
    for (String path : List.of("/", "/files")) {
      page.navigate(baseUrl + path,
          new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.NETWORKIDLE));
      assertEquals(1, page.locator("nav a[href='/how-it-works']").count(), path);
    }
  }
}
