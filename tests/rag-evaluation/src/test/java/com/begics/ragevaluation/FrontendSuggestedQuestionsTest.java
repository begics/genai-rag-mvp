package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.LoadState;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Ask page: questions the server suggests for a grounded answer when asked, shown as chips under the answer. */
@Tag("frontend")
class FrontendSuggestedQuestionsTest extends FrontendSmokeSupport {
  private static final String RESULT = "{\"answer\":\"Maintenance starts on Sunday [1].\",\"sources\":[{\"documentId\":"
      + "\"doc-1\",\"source\":\"handbook.pdf\",\"chunk\":2,\"excerpt\":\"starts on Sunday\"}],\"steps\":[],\"maxSteps\":5,"
      + "\"executionMetadata\":{\"answerModelId\":\"m\",\"groundingModelId\":\"g\",\"answerCacheHit\":false,"
      + "\"diagnosticId\":\"diag-1\",\"grounding\":\"SUPPORTED\"}}";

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
    stream("event: result\ndata: " + RESULT + "\n\n");
    suggestions(200, "{\"questions\":[\"How long does maintenance take?\",\"<img src=x onerror=window.pwned=1>\"]}");
    ask();
    assertThat(page.locator("#chat-log .follow-ups.suggested")).hasCount(0);
    var request = page.waitForRequest("**/api/query-diagnostics/diag-1/follow-ups", () -> suggest().click());
    org.junit.jupiter.api.Assertions.assertEquals("POST", request.method());

    var group = page.locator("#chat-log .message.assistant .follow-ups.suggested");
    assertThat(group).hasAttribute("aria-label", "Suggested questions");
    assertThat(group.locator("button.follow-up")).hasText(new String[] {
        "How long does maintenance take?", "<img src=x onerror=window.pwned=1>", "Ask only in handbook.pdf"});
    assertThat(page.locator("#chat-log .message.assistant .follow-ups")).hasCount(1);
    assertThat(group.locator("img")).hasCount(0);
    assertThat(group.locator("button.follow-up").first()).isFocused();

    group.locator("button.follow-up").first().click();
    assertThat(page.locator("#question")).hasValue("How long does maintenance take?");
    assertThat(page.locator("#question")).isFocused();
    assertThat(page.locator("#chat-log .message.assistant")).hasCount(1);
  }

  private void suggestions(int status, String body) {
    page.route("**/api/query-diagnostics/*/follow-ups", route -> route.fulfill(new Route.FulfillOptions()
        .setStatus(status).setContentType("application/json").setBody(body)));
  }

  private com.microsoft.playwright.Locator suggest() {
    return page.locator("#chat-log .follow-up-suggest");
  }

  @Test
  void saysWhenThereIsNothingToSuggest() {
    stream("event: result\ndata: " + RESULT + "\n\n");
    suggestions(200, "{\"questions\":[]}");
    ask();
    suggest().click();
    assertThat(suggest()).hasText("No questions to suggest");
    assertThat(suggest()).isDisabled();
  }

  @Test
  void anAnswerThatWasNotCheckedOffersNoSuggestions() {
    stream("event: result\ndata: " + RESULT.replace("SUPPORTED", "NOT_SUPPORTED") + "\n\n");
    ask();
    assertThat(suggest()).hasCount(0);
  }

  @Test
  void withoutSuggestionsOrWhenTheStreamFailsAfterTheResultTheAnswerStands() {
    pageMayCancelAnswerStream = true;
    stream("event: result\ndata: " + RESULT + "\n\nevent: error\ndata: {\"status\":500,\"message\":\"late\"}\n\n");
    ask();

    assertThat(page.locator("#chat-log .follow-ups.suggested")).hasCount(0);
    assertThat(page.locator("#chat-status")).not().containsText("late");
    assertThat(page.locator("#chat-log .message.error")).hasCount(0);
  }

  /** The server would otherwise go on writing an answer nobody reads. */
  @Test
  void anErrorOnAStreamThatIsStillOpenMakesThePageCancelIt() throws Exception {
    pageMayCancelAnswerStream = true;
    var release = new java.util.concurrent.CountDownLatch(1);
    var threads = java.util.concurrent.Executors.newCachedThreadPool();
    var open = com.sun.net.httpserver.HttpServer.create(
        new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
    open.setExecutor(threads);
    open.createContext("/", exchange -> {
      exchange.getRequestBody().readAllBytes();
      exchange.getResponseHeaders().set("Content-Type", "text/event-stream;charset=UTF-8");
      exchange.sendResponseHeaders(200, 0);
      exchange.getResponseBody().write(("event: result\ndata: " + RESULT
          + "\n\nevent: error\ndata: {\"status\":500,\"message\":\"late\"}\n\n")
          .getBytes(java.nio.charset.StandardCharsets.UTF_8));
      exchange.getResponseBody().flush();
      try {
        release.await(30, java.util.concurrent.TimeUnit.SECONDS);
      } catch (InterruptedException stopped) {
        Thread.currentThread().interrupt();
      }
      exchange.close();
    });
    open.start();
    try {
      for (String path : List.of("/api/query/stream", "/api/agent/query/stream")) {
        page.route("**" + path, route -> route.resume(new Route.ResumeOptions()
            .setUrl("http://127.0.0.1:" + open.getAddress().getPort() + path)));
      }
      ask();
      page.waitForCondition(() -> cancelledStreams.size() == 1);
      assertThat(page.locator("#chat-log .message.error")).hasCount(0);
    } finally {
      release.countDown();
      open.stop(0);
      threads.shutdownNow();
    }
  }
}
