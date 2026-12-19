package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.LoadState;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Ask: saved chats in the browser, follow-up history, Stop, Copy, Regenerate and Edit. */
@Tag("frontend")
class FrontendChatsTest extends FrontendSmokeSupport {
  private static final String SOURCES = "[{\"documentId\":\"doc-1\",\"source\":\"handbook.pdf\",\"chunk\":2,"
      + "\"excerpt\":\"Maintenance starts on Sunday.\"}]";

  private final List<JsonObject> asked = new CopyOnWriteArrayList<>();

  private static String result(String answer, String standalone) {
    return "{\"answer\":\"" + answer + "\",\"sources\":" + SOURCES + ",\"executionMetadata\":{\"answerModelId\":\"m\","
        + "\"grounding\":\"SUPPORTED\"" + (standalone == null ? "" : ",\"standaloneQuestion\":\"" + standalone + "\"") + "}}";
  }

  /** Answers the n-th question with "Answer n", recording every request body. */
  private void answerInTurn() {
    page.route("**/api/{query,agent/query}/stream", route -> {
      JsonObject body = JsonParser.parseString(route.request().postData()).getAsJsonObject();
      asked.add(body);
      String standalone = body.has("history") && !body.get("history").isJsonNull() ? "Standalone " + asked.size() : null;
      route.fulfill(new Route.FulfillOptions().setContentType("text/event-stream;charset=UTF-8")
          .setBody("event: result\ndata: " + result("Answer " + asked.size() + " [1].", standalone) + "\n\n"));
    });
  }

  private void openAsk() {
    page.navigate(baseUrl + "/assistant");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.waitForLoadState(LoadState.NETWORKIDLE);
  }

  private void ask(String question) {
    int before = page.locator("#chat-log .message.assistant[data-turn=answer]").count();
    page.locator("#question").fill(question);
    page.locator("#ask-button").click();
    assertThat(page.locator("#chat-log .message.assistant[data-turn=answer]")).hasCount(before + 1);
  }

  private Object store(String script) {
    return page.evaluate(script);
  }

  @Test
  void aChatIsSavedAndFollowUpsSendTheLastTurnsAndSayWhatWasSearched() {
    answerInTurn();
    openAsk();
    ask("What is Helios?");
    ask("And its launch?");
    assertTrue(!asked.get(0).has("history") || asked.get(0).get("history").isJsonNull());
    var history = asked.get(1).getAsJsonArray("history");
    assertEquals(1, history.size());
    assertEquals("What is Helios?", history.get(0).getAsJsonObject().get("question").getAsString());
    assertEquals("Answer 1 [1].", history.get(0).getAsJsonObject().get("answer").getAsString());
    assertThat(page.locator("#chat-log .answer-standalone")).hasText("Searched for: Standalone 2");
    var chats = page.locator(".rail-chats .rail-chat-open");
    assertThat(chats).hasText(new String[] {"What is Helios?"});
    assertThat(chats.first()).hasAttribute("aria-current", "true");
    assertEquals(2, ((Number) store("() => ChatStore.list(sessionStorage.getItem('rag-workspace-id'))[0].turns.length")).intValue());

    for (int i = 3; i <= 5; i++) ask("Question " + i);
    assertEquals(3, asked.get(4).getAsJsonArray("history").size(), "only the last three turns are sent");
    assertEquals("And its launch?", asked.get(4).getAsJsonArray("history").get(0).getAsJsonObject().get("question").getAsString());
  }

  @Test
  void aSavedChatReopensFromAnotherPageAndOnlyItsLastTurnCanBeRedone() {
    answerInTurn();
    openAsk();
    ask("What is Helios?");
    ask("And its launch?");
    page.navigate(baseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    page.waitForLoadState(LoadState.NETWORKIDLE);
    page.locator(".rail-chats .rail-chat-open").first().click();
    page.waitForURL("**/assistant");
    assertThat(page.locator("#chat-log .message.user .message-body")).hasText(new String[] {"What is Helios?", "And its launch?"});
    assertThat(page.locator("#chat-log .message.assistant[data-turn=answer] .answer-text")).hasCount(2);
    assertThat(page.locator("#chat-log button.message-action", new com.microsoft.playwright.Page.LocatorOptions().setHasText("Regenerate"))).hasCount(1);
    assertThat(page.locator("#chat-log .message.assistant").last().locator("button", new com.microsoft.playwright.Locator.LocatorOptions().setHasText("Regenerate"))).hasCount(1);
    assertThat(page.locator("#chat-log .message.user").last().locator("button", new com.microsoft.playwright.Locator.LocatorOptions().setHasText("Edit"))).hasCount(1);
    assertEquals(2, asked.size(), "reopening a chat asks nothing");
  }

  @Test
  void regenerateAsksAgainWithoutTheCacheAndReplacesTheLastAnswer() {
    answerInTurn();
    openAsk();
    ask("What is Helios?");
    ask("And its launch?");
    page.locator("#chat-log button.message-action", new com.microsoft.playwright.Page.LocatorOptions().setHasText("Regenerate")).click();
    assertThat(page.locator("#chat-log .message.assistant[data-turn=answer] .answer-text").last()).containsText("Answer 3");
    assertThat(page.locator("#chat-log .message.assistant[data-turn=answer]")).hasCount(2);
    assertThat(page.locator("#chat-log .message.user")).hasCount(2);
    var regenerate = asked.get(2);
    assertTrue(regenerate.get("noCache").getAsBoolean());
    assertEquals("And its launch?", regenerate.get("question").getAsString());
    assertEquals(1, regenerate.getAsJsonArray("history").size(), "the regenerated turn is not part of its own history");
    assertEquals("Answer 3 [1].", store("() => { const c = ChatStore.list(sessionStorage.getItem('rag-workspace-id'))[0];"
        + " return c.turns[c.turns.length - 1].answer; }"));
  }

  @Test
  void editPutsTheLastQuestionBackAndForgetsItsTurn() {
    answerInTurn();
    openAsk();
    ask("What is Helios?");
    ask("And its lunch?");
    page.locator("#chat-log .message.user").last().locator("button", new com.microsoft.playwright.Locator.LocatorOptions().setHasText("Edit")).click();
    assertEquals("And its lunch?", page.locator("#question").inputValue());
    assertEquals("question", page.evaluate("() => document.activeElement.id"));
    assertThat(page.locator("#chat-log .message.user")).hasCount(1);
    assertEquals(1, ((Number) store("() => ChatStore.list(sessionStorage.getItem('rag-workspace-id'))[0].turns.length")).intValue());
    page.locator("#question").fill("And its launch?");
    page.locator("#ask-button").click();
    assertThat(page.locator("#chat-log .message.assistant[data-turn=answer]")).hasCount(2);
    assertEquals(1, asked.get(2).getAsJsonArray("history").size());
  }

  @Test
  void stopCancelsTheAnswerAndPutsTheQuestionBack() {
    List<Route> pending = new CopyOnWriteArrayList<>();
    page.route("**/api/{query,agent/query}/stream", pending::add);
    openAsk();
    page.locator("#question").fill("A slow question");
    page.locator("#ask-button").click();
    assertThat(page.locator("#stop-button")).isVisible();
    page.locator("#stop-button").click();
    assertThat(page.locator("#chat-status")).hasText("Stopped. Your question is back in the box.");
    assertEquals("A slow question", page.locator("#question").inputValue());
    assertThat(page.locator("#stop-button")).isHidden();
    assertThat(page.locator("#ask-button")).isEnabled();
    assertEquals(0, ((Number) store("() => ChatStore.list(sessionStorage.getItem('rag-workspace-id')).length")).intValue());
    // The browser has given up on the request; let the route end too, then drop the expected failure report.
    pending.forEach(route -> {
      try {
        route.abort();
      } catch (RuntimeException alreadyGone) {
        // The browser already closed it.
      }
    });
    page.waitForTimeout(300);
    browserErrors.removeIf(error -> error.contains("query/stream") || error.contains("abort"));
  }

  @Test
  void copyPutsTheAnswerAndItsNumberedSourcesOnTheClipboard() {
    context.grantPermissions(List.of("clipboard-read", "clipboard-write"),
        new com.microsoft.playwright.BrowserContext.GrantPermissionsOptions().setOrigin(baseUrl));
    answerInTurn();
    openAsk();
    ask("What is Helios?");
    var copy = page.locator("#chat-log .message.assistant .message-actions button.message-action").first();
    assertThat(copy).hasText("Copy");
    copy.click();
    assertThat(copy).hasText("Copied");
    assertEquals("Answer 1 [1].\n\nSources:\n[1] handbook.pdf, passage 3", page.evaluate("() => navigator.clipboard.readText()"));
  }

  @Test
  void theRailRenamesDeletesSearchesAndStartsNewChats() {
    answerInTurn();
    openAsk();
    ask("First topic question");
    page.locator(".rail-new").click();
    assertThat(page.locator("#chat-log .message")).hasCount(0);
    ask("Second topic question");
    var chats = page.locator(".rail-chats .rail-chat-open");
    assertThat(chats).hasText(new String[] {"Second topic question", "First topic question"});

    page.locator(".rail-search").fill("first");
    assertThat(chats).hasText(new String[] {"First topic question"});
    page.locator(".rail-search").fill("");

    page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Page.GetByRoleOptions().setName("Rename First topic question")).click();
    page.locator(".rail-chat-title").fill("Renamed <b>chat</b>");
    page.locator(".rail-chat-title").press("Enter");
    assertThat(chats.last()).hasText("Renamed <b>chat</b>");
    assertThat(page.locator(".rail-chats b")).hasCount(0);

    var delete = page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Page.GetByRoleOptions().setName("Delete Second topic question"));
    delete.click();
    assertThat(delete).hasText("Confirm delete");
    assertThat(chats).hasCount(2);
    delete.click();
    assertThat(chats).hasText(new String[] {"Renamed <b>chat</b>"});
    assertThat(page.locator("#chat-log .message")).hasCount(0);

    chats.first().click();
    assertThat(page.locator("#chat-log .message.user .message-body")).hasText(new String[] {"First topic question"});
  }

  @Test
  void theStoreKeepsItsLimitsPerWorkspaceAndSurvivesBlockedStorage() {
    openAsk();
    store("""
        () => {
          for (let c = 0; c < 35; c++) ChatStore.appendTurn('A', null, { question: 'chat ' + c + ' ' + 'x'.repeat(100), answer: 'a' });
          const id = ChatStore.appendTurn('A', null, { question: 'long chat', answer: 'a' });
          for (let t = 0; t < 60; t++) ChatStore.appendTurn('A', id, { question: 'turn ' + t, answer: 'a' });
          ChatStore.appendTurn('B', null, { question: 'other workspace', answer: 'b' });
          window.__longId = id;
        }""");
    assertEquals(ChatStoreLimits.CHATS, ((Number) store("() => ChatStore.list('A').length")).intValue());
    assertEquals(ChatStoreLimits.TURNS, ((Number) store("() => ChatStore.get('A', window.__longId).turns.length")).intValue());
    assertEquals("turn 59", store("() => ChatStore.get('A', window.__longId).turns.at(-1).question"));
    assertEquals(80, ((Number) store("() => ChatStore.list('A').find(c => c.title.startsWith('chat 34')).title.length")).intValue());
    assertEquals(1, ((Number) store("() => ChatStore.list('B').length")).intValue());
    assertEquals("[]", String.valueOf(store("() => JSON.stringify(ChatStore.list('A', 'other workspace'))")));
    Object id = store("() => { Storage.prototype.setItem = () => { throw new Error('full'); };"
        + " return ChatStore.appendTurn('C', null, { question: 'q', answer: 'a' }); }");
    assertTrue(String.valueOf(id).startsWith("chat-"), "a chat that cannot be saved still gets an id: " + id);
  }

  /** The limits the spec sets for saved chats. */
  private static final class ChatStoreLimits {
    static final int CHATS = 30;
    static final int TURNS = 50;
  }
}
