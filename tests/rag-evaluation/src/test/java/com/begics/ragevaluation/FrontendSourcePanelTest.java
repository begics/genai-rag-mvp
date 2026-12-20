package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.LoadState;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Next client Ask page: cited passages open in a source panel beside the answer, or a sheet on phones. */
@Tag("frontend")
class FrontendSourcePanelTest extends FrontendSmokeSupport {
  private static final String SOURCES = "[{\"documentId\":\"doc-1\",\"source\":\"handbook.pdf\",\"chunk\":2,"
      + "\"excerpt\":\"starts on Sunday\",\"pageNumber\":3},"
      + "{\"documentId\":\"doc-2\",\"source\":\"backup.md\",\"chunk\":0,\"excerpt\":\"run nightly\"}]";

  private static String result(String answer, String sources) {
    return "{\"answer\":\"" + answer + "\",\"sources\":" + sources + ",\"steps\":[],\"maxSteps\":5,"
        + "\"executionMetadata\":{\"answerModelId\":\"m\",\"groundingModelId\":\"g\",\"answerCacheHit\":false,"
        + "\"grounding\":\"SUPPORTED\"}}";
  }

  private void answers(String... json) {
    var next = new java.util.concurrent.atomic.AtomicInteger();
    for (String path : List.of("**/api/query/stream", "**/api/agent/query/stream")) {
      page.route(path, route -> route.fulfill(new Route.FulfillOptions().setContentType("text/event-stream;charset=UTF-8")
          .setBody("event: result\ndata: " + json[Math.min(next.getAndIncrement(), json.length - 1)] + "\n\n")));
    }
  }

  private void context(String documentId, String filename, String text, int offset) {
    page.route("**/api/documents/" + documentId + "/content*", route -> route.fulfill(new Route.FulfillOptions()
        .setContentType("application/json").setBody("{\"documentId\":\"" + documentId + "\",\"filename\":\"" + filename
            + "\",\"text\":\"" + text + "\",\"matchOffset\":" + offset + "}")));
  }

  private void ask(String question) {
    page.locator("#question").fill(question);
    page.locator("#ask-button").click();
  }

  private void open(String origin) {
    page.navigate(origin + "/assistant");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.waitForLoadState(LoadState.NETWORKIDLE);
  }

  @Test
  void aCitationOpensItsPassageInContextWithPreviousNextAndEscape() {
    page.setViewportSize(1280, 900);
    answers(result("Maintenance starts on Sunday [1]; backups run nightly [2].", SOURCES));
    context("doc-1", "handbook.pdf", "The window starts on Sunday at 02:00.", 11);
    context("doc-2", "backup.md", "Backups run nightly at 23:00.", 8);
    open(nextBaseUrl);
    ask("When?");
    var citation = page.locator("#chat-log .answer-text a.citation").nth(1);
    citation.click();

    var panel = page.locator("#source-panel");
    assertThat(panel).isVisible();
    assertThat(panel.locator("#source-panel-title")).hasText("2 backup.md — passage 1");
    assertThat(panel.locator(".source-panel-position")).hasText("Source 2 of 2");
    assertThat(panel.locator("mark.source-match")).hasText("run nightly");
    assertThat(panel.locator(".source-context")).hasText("Backups run nightly at 23:00.");
    assertEquals("source-panel-title", page.evaluate("() => document.activeElement.id"));
    assertThat(panel.locator(".source-panel-next")).isDisabled();

    panel.locator(".source-panel-previous").click();
    assertThat(panel.locator("#source-panel-title")).hasText("1 handbook.pdf — passage 3 · PDF page 3");
    assertThat(panel.locator(".source-panel-position")).hasText("Source 1 of 2");
    assertThat(panel.locator("mark.source-match")).hasText("starts on Sunday");
    assertThat(panel.locator(".source-panel-previous")).isDisabled();

    var answerBox = page.locator("#chat-log .message.assistant").last().boundingBox();
    var panelBox = panel.boundingBox();
    assertTrue(panelBox.x >= answerBox.x + answerBox.width - 1, "The panel must sit beside the answer");

    page.keyboard().press("Escape");
    assertThat(panel).isHidden();
    assertTrue((Boolean) citation.evaluate("element => element === document.activeElement"));
  }

  @Test
  void theCardButtonOpensTheSamePanelAndOnAPhoneItIsASheet() {
    page.setViewportSize(375, 812);
    answers(result("Sunday [1].", SOURCES));
    context("doc-1", "handbook.pdf", "The window starts on Sunday at 02:00.", 11);
    open(nextBaseUrl);
    ask("When?");
    var card = page.locator("#chat-log .source-reference").first();
    assertThat(card.locator(".source-open")).hasText("Show in context");
    card.locator(".source-open").click();
    var panel = page.locator("#source-panel");
    assertThat(panel).isVisible();
    var box = panel.boundingBox();
    assertTrue(box.y > 812 * 0.4 - 1 && box.width >= 374, "On a phone the panel is a sheet at the bottom: " + box.y + " " + box.width);
    assertEquals("[]", String.valueOf(page.evaluate(SMALL_TARGETS)));
    assertThat(panel.locator(".source-context")).hasText("The window starts on Sunday at 02:00.");
    panel.locator(".source-panel-close").click();
    assertThat(panel).isHidden();
  }

  // Headless Chromium downloads PDFs instead of showing them, so the tab is a stand-in that records where it is sent.
  private static final String RECORD_TABS = """
      () => {
        window.tabEvents = [];
        window.open = () => ({
          set opener(value) { window.tabEvents.push("opener:" + value); },
          location: { set href(value) { window.tabEvents.push(value); } },
          close() { window.tabEvents.push("closed"); }
        });
      }""";

  @Test
  void aPdfSourceOpensItsOriginalAtTheCitedPageInANewTab() {
    page.setViewportSize(1280, 900);
    answers(result("Sunday [1]; nightly [2].", SOURCES));
    context("doc-1", "handbook.pdf", "The window starts on Sunday at 02:00.", 11);
    context("doc-2", "backup.md", "Backups run nightly at 23:00.", 8);
    var requested = new java.util.concurrent.atomic.AtomicInteger();
    page.route("**/api/documents/doc-1/original", route -> {
      requested.incrementAndGet();
      route.fulfill(new Route.FulfillOptions().setContentType("application/pdf")
          .setBodyBytes("%PDF-1.4\n%%EOF".getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
    });
    open(nextBaseUrl);
    page.evaluate(RECORD_TABS);
    ask("When?");
    var cards = page.locator("#chat-log .source-reference");
    assertThat(cards.nth(0).locator(".source-original")).hasText("Open PDF at page 3");
    assertThat(cards.nth(1).locator(".source-original")).hasCount(0);

    cards.nth(0).locator(".source-original").click();
    page.waitForFunction("() => window.tabEvents.length === 2");
    var events = (List<?>) page.evaluate("() => window.tabEvents");
    assertEquals("opener:null", events.get(0), "The new tab gets no handle on this page");
    String target = String.valueOf(events.get(1));
    assertTrue(target.startsWith("blob:") && target.endsWith("#page=3"), "The tab opens the PDF at page 3: " + target);
    assertEquals(1, requested.get());

    cards.nth(0).locator(".source-open").click();
    var panelButton = page.locator("#source-panel .source-panel-actions .source-original");
    assertThat(panelButton).isVisible();
    assertThat(panelButton).hasText("Open PDF at page 3");
    page.locator("#source-panel .source-panel-next").click();
    assertThat(panelButton).isHidden();
  }

  @Test
  void anOriginalThatCannotBeLoadedSaysSoAndClosesTheEmptyTab() {
    page.setViewportSize(1280, 900);
    answers(result("Sunday [1].", SOURCES));
    page.route("**/api/documents/doc-1/original", route -> route.fulfill(new Route.FulfillOptions()
        .setStatus(404).setContentType("application/json").setBody("{\"detail\":\"Original document not found\"}")));
    open(nextBaseUrl);
    page.evaluate(RECORD_TABS);
    ask("When?");
    var button = page.locator("#chat-log .source-reference").first().locator(".source-original");

    button.click();

    assertThat(button).hasText("Could not open the PDF · try again");
    assertThat(button).isEnabled();
    assertEquals(List.of("closed"), page.evaluate("() => window.tabEvents"));
    browserErrors.removeIf(error -> error.contains("404") && (error.contains("/original") || error.contains("Not Found")));
  }

  @Test
  void eachAnswerOpensItsOwnSources() {
    page.setViewportSize(1280, 900);
    answers(result("First [1].", "[{\"documentId\":\"doc-a\",\"source\":\"first.pdf\",\"chunk\":0,\"excerpt\":\"alpha\"}]"),
        result("Second [1].", "[{\"documentId\":\"doc-b\",\"source\":\"second.pdf\",\"chunk\":0,\"excerpt\":\"beta\"}]"));
    context("doc-a", "first.pdf", "alpha text", 0);
    context("doc-b", "second.pdf", "beta text", 0);
    open(nextBaseUrl);
    ask("One?");
    page.locator("#chat-log .answer-text").first().waitFor();
    ask("Two?");
    assertThat(page.locator("#chat-log .answer-text")).hasCount(2);
    page.locator("#chat-log .answer-text").first().locator("a.citation").click();
    assertThat(page.locator("#source-panel-title")).hasText("1 first.pdf — passage 1");
    assertThat(page.locator("#source-panel .source-context")).hasText("alpha text");
  }

  @Test
  void aFailedLoadOffersRetryAndALateAnswerDoesNotReplaceTheCurrentSource() {
    page.setViewportSize(1280, 900);
    answers(result("Sunday [1]; nightly [2].", SOURCES));
    var release = new AtomicReference<Route>();
    var failures = new java.util.concurrent.atomic.AtomicInteger();
    page.route("**/api/documents/doc-1/content*", route -> {
      if (failures.getAndIncrement() == 0) {
        route.fulfill(new Route.FulfillOptions().setStatus(500).setContentType("application/json").setBody("{}"));
      } else {
        release.set(route); // held until source 2 is already shown
      }
    });
    context("doc-2", "backup.md", "Backups run nightly at 23:00.", 8);
    open(nextBaseUrl);
    ask("When?");
    page.locator("#chat-log .answer-text a.citation").first().click();
    var panel = page.locator("#source-panel");
    assertThat(panel.locator(".source-panel-error")).hasText("The passage could not be loaded.");
    panel.locator(".source-panel-retry").click();
    page.waitForCondition(() -> release.get() != null);
    panel.locator(".source-panel-next").click();
    assertThat(panel.locator(".source-context")).hasText("Backups run nightly at 23:00.");
    release.get().fulfill(new Route.FulfillOptions().setContentType("application/json")
        .setBody("{\"documentId\":\"doc-1\",\"filename\":\"handbook.pdf\",\"text\":\"LATE\",\"matchOffset\":-1}"));
    page.waitForTimeout(300);
    assertThat(panel.locator(".source-context")).hasText("Backups run nightly at 23:00.");
    browserErrors.removeIf(error -> error.contains("/content") || error.contains("status of 500"));
  }

  @Test
  void wrongSourceInThePanelIsTheSameReportAsOnTheCardAndContextStaysText() throws Exception {
    page.setViewportSize(1280, 900);
    answers(result("Nightly [2].", SOURCES));
    context("doc-2", "backup.md", "<img src=x onerror=window.pwned=1> run nightly", 35);
    page.route("**/api/feedback", route -> route.fulfill(new Route.FulfillOptions()
        .setStatus(200).setContentType("application/json").setBody("{}")));
    open(nextBaseUrl);
    ask("When?");
    page.locator("#chat-log .answer-text a.citation").first().click();
    var panel = page.locator("#source-panel");
    assertThat(panel.locator(".source-context")).containsText("<img src=x onerror=window.pwned=1>");
    assertThat(panel.locator("img")).hasCount(0);
    assertEquals(null, page.evaluate("() => window.pwned ?? null"));
    var request = page.waitForRequest("**/api/feedback", () -> panel.locator(".source-wrong").click());
    assertEquals("Wrong source: [2] backup.md, passage 1", new ObjectMapper().readTree(request.postData()).path("comment").asText());
    assertThat(panel.locator(".source-wrong")).hasText("Reported as wrong");
    assertThat(page.locator("#chat-log .source-reference").nth(1).locator(".source-wrong")).hasText("Reported as wrong");
  }

  @Test
  void contextWithoutAFoundQuoteIsAlsoShownAsText() {
    page.setViewportSize(1280, 900);
    answers(result("Sunday [1].", SOURCES));
    context("doc-1", "handbook.pdf", "<img src=x onerror=window.pwned=1> no quote here", -1);
    open(nextBaseUrl);
    ask("When?");
    page.locator("#chat-log .answer-text a.citation").first().click();
    var panel = page.locator("#source-panel");
    assertThat(panel.locator(".source-context")).hasText("<img src=x onerror=window.pwned=1> no quote here");
    assertThat(panel.locator("img")).hasCount(0);
    assertThat(panel.locator("mark")).hasCount(0);
    assertEquals(null, page.evaluate("() => window.pwned ?? null"));
  }
}
