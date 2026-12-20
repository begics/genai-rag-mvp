package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.LoadState;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Ask page: questions the server suggests after a grounded answer, shown as chips under the answer. */
@Tag("frontend")
class FrontendSuggestedQuestionsTest extends FrontendSmokeSupport {
  private static final String RESULT = "{\"answer\":\"Maintenance starts on Sunday [1].\",\"sources\":[{\"documentId\":"
      + "\"doc-1\",\"source\":\"handbook.pdf\",\"chunk\":2,\"excerpt\":\"starts on Sunday\"}],\"steps\":[],\"maxSteps\":5,"
      + "\"executionMetadata\":{\"answerModelId\":\"m\",\"groundingModelId\":\"g\",\"answerCacheHit\":false,"
      + "\"grounding\":\"SUPPORTED\"}}";

  private void stream(String body) {
    for (String path : List.of("**/api/query/stream", "**/api/agent/query/stream")) {
      page.route(path, route -> route.fulfill(new Route.FulfillOptions()
          .setContentType("text/event-stream;charset=UTF-8").setBody(body)));
    }
  }

  private void ask() {
    page.navigate(nextBaseUrl + "/assistant");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.waitForLoadState(LoadState.NETWORKIDLE);
    page.locator("#question").fill("When is maintenance?");
    page.locator("#ask-button").click();
    assertThat(page.locator("#chat-log .message.assistant .answer-text")).containsText("Maintenance starts on Sunday");
  }

  @Test
  void suggestedQuestionsFollowTheAnswerAndPutTheQuestionInTheBox() {
    stream("event: result\ndata: " + RESULT + "\n\nevent: followups\ndata: {\"questions\":"
        + "[\"How long does maintenance take?\",\"<img src=x onerror=window.pwned=1>\"]}\n\n");
    ask();

    var group = page.locator("#chat-log .message.assistant .follow-ups.suggested");
    assertThat(group).hasAttribute("aria-label", "Suggested questions");
    assertThat(group.locator("button.follow-up")).hasText(new String[] {
        "How long does maintenance take?", "<img src=x onerror=window.pwned=1>"});
    assertThat(group.locator("img")).hasCount(0);

    group.locator("button.follow-up").first().click();
    assertThat(page.locator("#question")).hasValue("How long does maintenance take?");
    assertThat(page.locator("#question")).isFocused();
    assertThat(page.locator("#chat-log .message.assistant")).hasCount(1);
  }

  @Test
  void withoutSuggestionsOrWhenTheStreamFailsAfterTheResultTheAnswerStands() {
    stream("event: result\ndata: " + RESULT + "\n\nevent: error\ndata: {\"status\":500,\"message\":\"late\"}\n\n");
    ask();

    assertThat(page.locator("#chat-log .follow-ups.suggested")).hasCount(0);
    assertThat(page.locator("#chat-status")).not().containsText("late");
    assertThat(page.locator("#chat-log .message.error")).hasCount(0);
  }
}
