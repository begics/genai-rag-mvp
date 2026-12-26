package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.Route;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Assistant answers: numbered citations, visible source cards, the check sentence, follow-ups and feedback. */
@Tag("frontend")
class FrontendAnswerEvidenceTest extends FrontendSmokeSupport {
  private static final String SOURCES = "[{\"documentId\":\"doc-1\",\"source\":\"handbook.pdf\",\"chunk\":2,"
      + "\"excerpt\":\"Maintenance starts on Sunday.\",\"pageNumber\":3},"
      + "{\"documentId\":\"doc-2\",\"source\":\"backup.md\",\"chunk\":0,\"excerpt\":\"Backups run nightly.\"}]";

  private static String result(String answer, String grounding) {
    String metadata = grounding == null ? "{\"answerModelId\":\"m\",\"groundingModelId\":\"g\",\"answerCacheHit\":false}"
        : "{\"answerModelId\":\"m\",\"groundingModelId\":\"g\",\"answerCacheHit\":false,\"grounding\":\"" + grounding + "\"}";
    return "{\"answer\":" + quote(answer) + ",\"sources\":" + SOURCES + ",\"steps\":[],\"maxSteps\":5,"
        + "\"executionMetadata\":" + metadata + "}";
  }

  private static String quote(String text) {
    return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  }

  private void answerWith(String json) {
    for (String path : List.of("**/api/query/stream", "**/api/agent/query/stream")) {
      page.route(path, route -> route.fulfill(new Route.FulfillOptions().setContentType("text/event-stream;charset=UTF-8")
          .setBody("event: result\ndata: " + json + "\n\n")));
    }
    for (String path : List.of("**/api/query", "**/api/agent/query")) {
      routeJson(path, () -> json);
    }
  }

  private void ask(String origin, String question) {
    page.navigate(origin + "/assistant");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    // Ask reopens this tab's chat; each case starts a new one.
    page.locator("#clear-chat").click();
    page.locator("#question").fill(question);
    page.locator("#ask-button").click();
    page.locator("#chat-log .message.assistant .answer-text").waitFor();
  }

  @Test
  void distinguishesCitedPassagesFromOtherSearchResults() {
    answerWith(result("Maintenance starts on Sunday [1].", "SUPPORTED"));
    ask(baseUrl, "When is maintenance?");
    assertThat(page.locator(".source-reference .citation-status"))
        .hasText(new String[] {"Cited in answer", "Not cited"});
  }

  @Test
  void quotesPassagesAndNamesLinkedEditionsBeforeSearchDetails() {
    routeJson("**/api/documents", "[{\"id\":\"doc-1\",\"source\":\"handbook.pdf\",\"replacedBy\":\"doc-3\"},"
        + "{\"id\":\"doc-3\",\"source\":\"uploads/w/handbook-v2.pdf\"}]");
    answerWith(result("Maintenance starts on Sunday [1].", "SUPPORTED")
        .replace("backup.md", "backup-2022.md"));
    ask(baseUrl, "When is maintenance?");
    var message = page.locator("#chat-log .message.assistant");
    var cards = message.locator(".source-reference");
    assertThat(cards.first().locator("blockquote.source-excerpt")).hasText("Maintenance starts on Sunday.");
    assertThat(cards.first().locator(".source-edition")).hasText("Replaced by handbook-v2.pdf");
    assertThat(cards.nth(1).locator(".source-edition")).hasCount(0);
    assertThat(message.locator(".answer-sources ~ .answer-reliability")).isVisible();
    assertThat(message.locator(".technical-details")).not().hasAttribute("open", "");
  }

  @Test
  void refusalOffersOneFilePickerActionWithoutFollowUpsOrAutomaticRetry() {
    for (String sources : List.of(SOURCES, "[]")) {
      answerWith(result("I could not verify this.", "NOT_SUPPORTED").replace(SOURCES, sources));
      ask(baseUrl, "What changed?");
      var message = page.locator("#chat-log .message.assistant");
      assertThat(message.locator(".follow-ups")).hasCount(0);
      assertThat(message.locator(".refusal-actions :is(button, a)")).hasCount(1);
      message.locator(".refusal-actions button").click();
      assertThat(page.locator("#source-picker-search")).isFocused();
      assertThat(page.locator("#question")).hasValue("What changed?");
      assertThat(page.locator("#chat-log .message.user")).hasCount(1);
      page.unrouteAll();
    }
  }

  @Test
  void suggestedPapersKeepIndividualImportsWithoutGenericRecovery() {
    answerWith("{\"answer\":\"No coverage.\",\"sources\":[],\"executionMetadata\":{"
        + "\"retrieval\":{\"verdict\":\"INCORRECT\",\"suggestions\":["
        + "{\"arxivId\":\"1706.03762\",\"title\":\"First\"},{\"arxivId\":\"1810.04805\",\"title\":\"Second\"}]}}}");
    ask(baseUrl, "Which paper?");
    var message = page.locator("#chat-log .message.assistant");
    assertThat(message.locator(".refusal-actions, .follow-ups")).hasCount(0);
    assertThat(message.locator(".paper-suggestions li .paper-import")).hasCount(2);
  }

  @Test
  void citationsAreNumberedLinksToVisibleSourceCardsAndOtherMarkersStayText() {
    for (String origin : List.of(baseUrl)) {
      answerWith(result("Maintenance is on Sunday [1]. Backups run nightly [1, 2]. Unknown [7] and [0] stay text.", "SUPPORTED"));
      ask(origin, "When is maintenance?");
      var answer = page.locator("#chat-log .message.assistant .answer-text");
      assertThat(answer.locator("a.citation")).hasText(new String[] {"1", "1", "2"});
      assertThat(answer.locator("a.citation").first()).hasAttribute("aria-label", "Source 1: handbook.pdf");
      assertThat(answer).containsText("Unknown [7] and [0] stay text.");
      var cards = page.locator("#chat-log .message.assistant .source-reference");
      assertThat(cards).hasCount(2);
      assertThat(cards.nth(1)).isVisible();
      assertThat(cards.nth(0).locator(".source-title")).containsText("1 handbook.pdf — passage 3 · PDF page 3");

      // A citation now opens its passage in the source panel and still marks its card.
      routeJson("**/api/documents/doc-2/content*", "{\"documentId\":\"doc-2\",\"filename\":\"backup.md\",\"text\":\"Backups run nightly.\",\"matchOffset\":0}");
      answer.locator("a.citation").nth(2).click();
      assertThat(page.locator("#source-panel-title")).isFocused();
      assertThat(page.locator("#source-panel-title")).hasText("2 backup.md — passage 1");
      assertThat(cards.nth(1)).hasClass(java.util.regex.Pattern.compile(".*is-highlighted.*"));
      // Wait for the passage itself: leaving the page while it loads would abort the request.
      assertThat(page.locator("#source-panel .source-context")).hasText("Backups run nightly.");
      page.keyboard().press("Escape");
      page.unrouteAll();
    }
  }

  @Test
  void answerTextIsNeverInterpretedAsMarkup() {
    for (String origin : List.of(baseUrl)) {
      answerWith(result("<img src=x onerror=window.pwned=1> Sunday [1]", "SUPPORTED"));
      ask(origin, "When?");
      var answer = page.locator("#chat-log .message.assistant .answer-text");
      assertThat(answer).containsText("<img src=x onerror=window.pwned=1> Sunday");
      assertThat(answer.locator("img")).hasCount(0);
      assertEquals(null, page.evaluate("() => window.pwned ?? null"));
      page.unrouteAll();
    }
  }

  @Test
  void eachAnswerSaysInPlainWordsHowItWasChecked() {
    for (String origin : List.of(baseUrl)) {
      String[][] cases = {
          {"SUPPORTED", "checked", "Checked against 2 passages from 2 documents. This is not proof; open the sources to verify."},
          {"REUSED", "reused", "Reused from an earlier answer to the same question"},
          {"NOT_SUPPORTED", "warning", "The passages found did not support a reliable answer"}};
      for (String[] expected : cases) {
        answerWith(result("Sunday [1].", expected[0]));
        ask(origin, "When?");
        var line = page.locator("#chat-log .message.assistant .answer-reliability");
        assertThat(line).hasAttribute("data-tone", expected[1]);
        assertThat(line).containsText(expected[2]);
        page.unrouteAll();
      }
      answerWith(result("Sunday [1].", null)); // a server from before the verdict existed
      ask(origin, "When?");
      assertThat(page.locator("#chat-log .message.assistant .answer-reliability")).hasCount(0);
      page.unrouteAll();
    }
  }

  @Test
  void followUpsScopeTheNextQuestionOrAskForMoreDetailWithoutSendingAnything() {
    for (String origin : List.of(baseUrl)) {
      answerWith(result("Backups run nightly [2].", "SUPPORTED"));
      ask(origin, "When do backups run?");
      var followUps = page.locator("#chat-log .message.assistant .follow-ups button");
      assertThat(followUps).hasText(new String[] {"Ask only in backup.md", "Ask only in handbook.pdf", "Explain in more detail"});
      int queries = apiCalls.size();

      page.evaluate("() => { currentStorage.files.push({key: 'uploads/w/backup.md', filename: 'backup.md', indexed: true}); }");
      followUps.nth(0).click();
      assertThat(page.locator("#mention-chips .mention-chip")).hasText("backup.md ×");
      assertThat(page.locator("#question")).isFocused();
      followUps.nth(2).click();
      assertEquals("Explain in more detail: When do backups run?", page.locator("#question").inputValue());
      assertEquals(queries, apiCalls.size(), "A follow-up must not send a question by itself");
      page.unrouteAll();
    }
  }

  @Test
  void feedbackIsVisibleAndASourceCanBeReportedAsWrong() throws Exception {
    for (String origin : List.of(baseUrl)) {
      answerWith(result("Backups run nightly [2].", "SUPPORTED"));
      page.route("**/api/feedback", route -> route.fulfill(new Route.FulfillOptions()
          .setStatus(200).setContentType("application/json").setBody("{}")));
      ask(origin, "When do backups run?");
      assertThat(page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
          new com.microsoft.playwright.Page.GetByRoleOptions().setName("Helpful").setExact(true))).isVisible();
      assertThat(page.locator("#chat-log .message.assistant .technical-details")).not().hasAttribute("open", "");
      assertThat(page.locator("#chat-log .message.assistant .model-provenance")).isHidden();

      var wrong = page.locator("#chat-log .message.assistant .source-reference").nth(1).locator(".source-wrong");
      var request = page.waitForRequest("**/api/feedback", wrong::click);
      var body = new ObjectMapper().readTree(request.postData());
      assertEquals(false, body.path("helpful").asBoolean(true));
      assertEquals("Wrong source: [2] backup.md, passage 1", body.path("comment").asText());
      assertEquals("[\"doc-2\"]", body.path("sourceIds").toString());
      assertThat(wrong).hasText("Reported as wrong");
      page.unrouteAll();
    }
  }

  @Test
  void theNewControlsAreTouchSizedOnAPhone() {
    page.setViewportSize(375, 812);
    for (String origin : List.of(baseUrl)) {
      answerWith(result("Maintenance is on Sunday [1].", "SUPPORTED"));
      ask(origin, "When?");
      String small = String.valueOf(page.evaluate(SMALL_TARGETS));
      assertEquals("[]", small, origin + " small targets: " + small);
      page.unrouteAll();
    }
  }
}
