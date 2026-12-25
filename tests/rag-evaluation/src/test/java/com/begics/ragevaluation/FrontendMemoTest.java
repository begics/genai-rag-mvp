package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.LoadState;
import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Ask page: a draft memo per workspace in the browser, filled from answers, edited, copied and downloaded. */
@Tag("frontend")
class FrontendMemoTest extends FrontendSmokeSupport {
  private static final String SOURCES = "[{\"documentId\":\"doc-1\",\"source\":\"handbook.pdf\",\"chunk\":2,"
      + "\"excerpt\":\"starts on Sunday\",\"pageNumber\":3}]";

  private void answers(String... texts) {
    var next = new java.util.concurrent.atomic.AtomicInteger();
    for (String path : List.of("**/api/query/stream", "**/api/agent/query/stream")) {
      page.route(path, route -> route.fulfill(new Route.FulfillOptions().setContentType("text/event-stream;charset=UTF-8")
          .setBody("event: result\ndata: {\"answer\":\"" + texts[Math.min(next.getAndIncrement(), texts.length - 1)]
              + "\",\"sources\":" + SOURCES + ",\"steps\":[],\"maxSteps\":5,\"executionMetadata\":{\"answerModelId\":\"m\","
              + "\"groundingModelId\":\"g\",\"answerCacheHit\":false,\"grounding\":\"SUPPORTED\"}}\n\n")));
    }
  }

  private void openAsk() {
    page.navigate(nextBaseUrl + "/assistant");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.waitForLoadState(LoadState.NETWORKIDLE);
  }

  private void ask(String question) {
    int before = page.locator("#chat-log .message.assistant").count();
    page.locator("#question").fill(question);
    page.locator("#ask-button").click();
    assertThat(page.locator("#chat-log .message.assistant")).hasCount(before + 1);
  }

  private com.microsoft.playwright.Locator addToMemo() {
    return page.locator("#chat-log .message.assistant").last()
        .locator("button.message-action", new com.microsoft.playwright.Locator.LocatorOptions().setHasText("Add to memo"));
  }

  @Test
  void answersAreAddedWithTheirSourcesAndTheMemoSurvivesAReload() {
    page.setViewportSize(1280, 900);
    answers("Maintenance starts on Sunday [1].", "Backups run nightly [1].");
    openAsk();
    assertThat(page.locator("#open-memo")).hasText("Memo");
    ask("When is maintenance?");
    addToMemo().click();
    assertThat(page.locator("#chat-log .message.assistant").last().locator("button.message-action",
        new com.microsoft.playwright.Locator.LocatorOptions().setHasText("Added to memo"))).hasCount(1);
    ask("When are backups?");
    addToMemo().click();
    assertThat(page.locator("#open-memo")).hasText("Memo (2)");

    page.reload();
    page.waitForLoadState(LoadState.NETWORKIDLE);
    assertThat(page.locator("#open-memo")).hasText("Memo (2)");
    page.locator("#open-memo").click();
    var memo = page.locator("#memo-panel");
    assertThat(memo).isVisible();
    assertThat(page.locator("#memo-title")).isFocused();
    assertEquals("""
        ## When is maintenance?

        Maintenance starts on Sunday [1].

        Sources:
        [1] handbook.pdf, passage 3, PDF page 3

        ## When are backups?

        Backups run nightly [1].

        Sources:
        [1] handbook.pdf, passage 3, PDF page 3
        """, memo.locator("#memo-text").inputValue());

    page.keyboard().press("Escape");
    assertThat(memo).isHidden();
    assertThat(page.locator("#open-memo")).isFocused();
  }

  @Test
  void theMemoCanBeEditedCopiedDownloadedAndCleared() throws Exception {
    context.grantPermissions(List.of("clipboard-read", "clipboard-write"),
        new BrowserContext.GrantPermissionsOptions().setOrigin(baseUrl));
    page.setViewportSize(1280, 900);
    openAsk();
    page.locator("#open-memo").click();
    var text = page.locator("#memo-text");
    text.fill("# Findings\n\nThe clinic opens at eight.");
    assertThat(page.locator("#open-memo")).hasText("Memo");

    page.locator("#memo-panel .memo-copy").click();
    assertThat(page.locator("#memo-panel .memo-status")).hasText("Memo copied.");
    assertEquals("# Findings\n\nThe clinic opens at eight.", page.evaluate("() => navigator.clipboard.readText()"));

    var download = page.waitForDownload(() -> page.locator("#memo-panel .memo-download").click());
    assertEquals("memo.md", download.suggestedFilename());
    assertEquals("# Findings\n\nThe clinic opens at eight.", Files.readString(download.path()));

    page.locator("#memo-panel .memo-clear").click();
    assertThat(page.locator("#app-dialog")).containsText("This cannot be undone.");
    assertThat(page.locator("#app-dialog-cancel")).isFocused();
    page.keyboard().press("Escape");
    assertThat(page.locator("#app-dialog")).hasCount(0);
    assertThat(page.locator("#memo-panel .memo-clear")).isFocused();
    assertThat(text).hasValue("# Findings\n\nThe clinic opens at eight.");
    page.locator("#memo-panel .memo-clear").click();
    page.locator("#app-dialog-confirm").click();
    assertThat(text).hasValue("");
    assertThat(page.locator("#memo-panel .memo-status")).hasText("Memo cleared.");
    assertEquals(null, page.evaluate("() => Object.keys(localStorage).find(key => key.startsWith('rag-memo:')) ?? null"));
  }

  @Test
  void theMemoAndTheSourcePanelReplaceEachOther() {
    page.setViewportSize(1280, 900);
    answers("Maintenance starts on Sunday [1].");
    page.route("**/api/documents/doc-1/content*", route -> route.fulfill(new Route.FulfillOptions()
        .setContentType("application/json").setBody("{\"documentId\":\"doc-1\",\"filename\":\"handbook.pdf\","
            + "\"text\":\"starts on Sunday\",\"matchOffset\":0}")));
    openAsk();
    ask("When?");
    page.locator("#chat-log .source-reference .source-open").first().click();
    assertThat(page.locator("#source-panel")).isVisible();

    page.locator("#open-memo").click();
    assertThat(page.locator("#memo-panel")).isVisible();
    assertThat(page.locator("#source-panel")).isHidden();

    page.locator("#chat-log .source-reference .source-open").first().click();
    assertThat(page.locator("#source-panel")).isVisible();
    assertThat(page.locator("#memo-panel")).isHidden();
  }

  @Test
  void eachWorkspaceHasItsOwnMemo() {
    openAsk();
    page.evaluate("id => { localStorage.setItem('rag-memo:other-workspace', '## Elsewhere\\n\\n## Also elsewhere\\n');"
        + " localStorage.setItem('rag-memo:' + id, '## Mine\\n'); }", WORKSPACE_ID.toString());
    page.reload();
    page.waitForLoadState(LoadState.NETWORKIDLE);
    assertThat(page.locator("#open-memo")).hasText("Memo (1)");
    page.locator("#open-memo").click();
    assertThat(page.locator("#memo-text")).hasValue("## Mine\n");
  }

  @Test
  void onAPhoneTheMemoIsASheetWithTouchSizedControls() {
    page.setViewportSize(375, 812);
    openAsk();
    page.locator("#open-memo").click();
    var box = page.locator("#memo-panel").boundingBox();
    assertTrue(box.width >= 374, "On a phone the memo spans the width: " + box.width);
    assertEquals("[]", String.valueOf(page.evaluate(SMALL_TARGETS)));
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));
  }
}
