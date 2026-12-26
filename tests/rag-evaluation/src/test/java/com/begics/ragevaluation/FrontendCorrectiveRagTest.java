package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Route;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Ask page: the evidence check before answering, the second search, and paper suggestions. */
@Tag("frontend")
class FrontendCorrectiveRagTest extends FrontendSmokeSupport {
  private static final String SOURCES = "[{\"documentId\":\"doc-1\",\"source\":\"handbook.pdf\",\"chunk\":2,"
      + "\"excerpt\":\"Launch is in April.\"}]";
  private static final String PAPER = "{\"arxivId\":\"1706.03762\",\"title\":\"Attention <b>Is</b> All You Need\","
      + "\"authors\":[\"Ashish Vaswani\",\"Noam Shazeer\",\"Niki Parmar\",\"Jakob Uszkoreit\"],\"year\":2017}";

  private static String check(String verdict, boolean again, String queries, String missing, String suggestions) {
    return "{\"verdict\":\"" + verdict + "\",\"firstVerdict\":\"INCORRECT\",\"searchedAgain\":" + again
        + ",\"rewrittenQueries\":" + queries + ",\"missing\":" + (missing == null ? "null" : "\"" + missing + "\"")
        + ",\"topScore\":null,\"suggestions\":" + suggestions + "}";
  }

  private void answerWith(String answer, String sources, String grounding, String retrieval) {
    String json = "{\"answer\":\"" + answer + "\",\"sources\":" + sources + ",\"steps\":[],\"maxSteps\":5,"
        + "\"executionMetadata\":{\"answerModelId\":\"m\",\"grounding\":" + (grounding == null ? "null" : "\"" + grounding + "\"")
        + ",\"retrieval\":" + retrieval + "}}";
    for (String path : List.of("**/api/query/stream", "**/api/agent/query/stream")) {
      page.route(path, route -> route.fulfill(new Route.FulfillOptions().setContentType("text/event-stream;charset=UTF-8")
          .setBody("event: result\ndata: " + json + "\n\n")));
    }
  }

  private void ask(String question) {
    page.navigate(baseUrl + "/assistant");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.locator("#question").fill(question);
    page.locator("#ask-button").click();
    page.locator("#chat-log .message.assistant .answer-text").waitFor();
  }

  @Test
  void anAnswerFoundBySearchingAgainSaysSoAndNamesTheNewSearch() {
    answerWith("April [1].", SOURCES, "SUPPORTED", check("CORRECT", true, "[\"launch schedule\",\"go-live date\"]", null, "[]"));
    ask("When do we go live?");
    var note = page.locator("#chat-log .message.assistant .answer-retrieval");
    assertThat(note).hasText("The first search did not match the question, so it searched again with: launch schedule; go-live date.");
    assertThat(page.locator("#chat-log .message.assistant .answer-reliability").first()).containsText("Checked against 1 passage");
    assertThat(page.locator("#chat-log .message.assistant")).containsText("Evidence check: correct after a second search");
  }

  @Test
  void anAnswerFromWellFittingEvidenceAddsNoNote() {
    answerWith("April [1].", SOURCES, "SUPPORTED", check("CORRECT", false, "[]", null, "[]"));
    ask("When is the launch?");
    assertThat(page.locator("#chat-log .message.assistant .answer-retrieval")).hasCount(0);
  }

  @Test
  void anUncoveredQuestionSaysWhatWasMissingAsTextOnly() {
    answerWith("I could not find an answer in the indexed sources.", "[]", null,
        check("INCORRECT", true, "[\"1988 convention city\"]", "the <i>city</i> of the 1988 convention", "[]"));
    ask("Which city hosted the 1988 convention?");
    var note = page.locator("#chat-log .message.assistant .answer-reliability");
    assertThat(note).hasText("Your documents do not seem to cover this: the <i>city</i> of the 1988 convention. "
        + "It searched again with: 1988 convention city.");
    assertThat(note).hasAttribute("data-tone", "warning");
    assertThat(note.locator("i")).hasCount(0);
    // With no paper suggestions, the single recovery action reopens the picker and restores the question.
    assertThat(page.locator("#chat-log .refusal-actions :is(button, a)")).hasCount(1);
    page.locator("#chat-log .refusal-actions button").click();
    assertThat(page.locator("#source-picker-search")).isFocused();
    assertThat(page.locator("#question")).hasValue("Which city hosted the 1988 convention?");
    assertThat(page.locator("#chat-log .paper-suggestions")).hasCount(0);
  }

  @Test
  void partlyFittingEvidenceIsNamedAsSuch() {
    answerWith("Probably April [1].", SOURCES, "SUPPORTED", check("AMBIGUOUS", false, "[]", null, "[]"));
    ask("When exactly is the launch?");
    var badge = page.locator("#chat-log .message.assistant .answer-reliability");
    assertThat(badge).hasText("Checked against 1 passage from 1 document. This is not proof; open the sources to verify."
        + " The passages found only partly answer the question.");
    assertThat(badge).hasAttribute("data-tone", "warning");
  }

  @Test
  void suggestedPapersAreListedAsTextAndOneCanBeImportedToTheLibrary() {
    answerWith("I could not find an answer in the indexed sources.", "[]", null,
        check("INCORRECT", true, "[\"transformer attention\"]", null, "[" + PAPER + "]"));
    List<String> imports = new CopyOnWriteArrayList<>();
    page.route("**/api/uploads/arxiv", route -> {
      imports.add(route.request().postData() + "|" + route.request().headers().get("x-workspace-id")
          + "|" + route.request().headers().get("x-xsrf-token"));
      route.fulfill(new Route.FulfillOptions().setStatus(201).setContentType("application/json")
          .setBody("{\"key\":\"workspaces/w/uploads/1706.03762.pdf\",\"filename\":\"1706.03762.pdf\"}"));
    });
    ask("Who introduced the transformer?");
    var section = page.locator("#chat-log .paper-suggestions");
    assertThat(section.locator("h3")).hasText("Not in your documents. Papers that may cover it");
    assertThat(section.locator(".paper-title")).hasText("Attention <b>Is</b> All You Need");
    assertThat(section.locator("b")).hasCount(0);
    assertThat(section.locator(".paper-details")).hasText("Ashish Vaswani, Noam Shazeer, Niki Parmar et al. · 2017 · arXiv 1706.03762");
    assertThat(section.locator("a[href='/files']")).hasText("Open the Library");

    section.locator("button.paper-import").click();
    assertThat(section.locator(".paper-status")).hasText("Imported and being screened. Approve it in the Library to make it searchable.");
    assertThat(section.locator("button.paper-import")).isDisabled();
    assertEquals(1, imports.size());
    assertTrue(imports.getFirst().startsWith("{\"arxivId\":\"1706.03762\"}|" + WORKSPACE_ID + "|"), imports.getFirst());
    assertTrue(!imports.getFirst().endsWith("|null"), "the import carries the CSRF token: " + imports.getFirst());
  }

  @Test
  void aFailedImportCanBeTriedAgain() {
    answerWith("I could not find an answer in the indexed sources.", "[]", null,
        check("INCORRECT", true, "[\"transformer attention\"]", null, "[" + PAPER + "]"));
    page.route("**/api/uploads/arxiv", route -> route.fulfill(new Route.FulfillOptions().setStatus(422)
        .setContentType("application/problem+json").setBody("{\"detail\":\"The licence does not allow storing it.\"}")));
    ask("Who introduced the transformer?");
    var section = page.locator("#chat-log .paper-suggestions");
    section.locator("button.paper-import").click();
    assertThat(section.locator(".paper-status")).hasText("Not imported. The licence does not allow storing it.");
    assertThat(section.locator("button.paper-import")).isEnabled();
    browserErrors.removeIf(error -> error.contains("422") || error.contains("uploads/arxiv"));
  }
}
