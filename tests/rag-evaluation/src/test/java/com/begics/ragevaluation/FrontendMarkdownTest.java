package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonObject;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.LoadState;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Ask: answers rendered as safe Markdown, with citations inside it and a preview of each cited passage. */
@Tag("frontend")
class FrontendMarkdownTest extends FrontendSmokeSupport {
  private static final String SOURCES = "[{\"documentId\":\"doc-1\",\"source\":\"handbook.pdf\",\"chunk\":2,"
      + "\"excerpt\":\"Maintenance starts on Sunday at 02:00 and lasts two hours.\"},"
      + "{\"documentId\":\"doc-2\",\"source\":\"backup.md\",\"chunk\":0,\"excerpt\":\"Backups run nightly.\"}]";

  private void answer(String markdown) {
    JsonObject result = new JsonObject();
    result.addProperty("answer", markdown);
    result.add("sources", com.google.gson.JsonParser.parseString(SOURCES));
    result.add("executionMetadata", com.google.gson.JsonParser.parseString("{\"grounding\":\"SUPPORTED\"}"));
    page.route("**/api/{query,agent/query}/stream", route -> route.fulfill(new Route.FulfillOptions()
        .setContentType("text/event-stream;charset=UTF-8").setBody("event: result\ndata: " + result + "\n\n")));
    page.navigate(baseUrl + "/assistant");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.waitForLoadState(LoadState.NETWORKIDLE);
    page.locator("#question").fill("Explain");
    page.locator("#ask-button").click();
    page.locator("#chat-log .message.assistant .answer-text").waitFor();
  }

  @Test
  void headingsListsTablesQuotesCodeAndEmphasisAreRenderedWithCitationsInside() {
    answer("""
        ## Schedule
        Maintenance is **on Sunday** [1] and *short*.

        - Starts at `02:00` [1]
        - Backups nightly [2]

        1. First step
        2. Second step

        | Task | When |
        | --- | --- |
        | Backup | nightly [2] |

        > Quoted note

        ```sh
        restart --now [1]
        ```
        ---
        See [the guide](https://docs.example/guide).""");
    var text = page.locator("#chat-log .answer-text");
    assertThat(text.locator("p.md-heading.md-h2")).hasText("Schedule");
    assertThat(text.locator("h1, h2, h3, h4, h5, h6")).hasCount(0);
    assertThat(text.locator("p > strong")).hasText("on Sunday");
    assertThat(text.locator("em")).hasText("short");
    assertThat(text.locator("ul > li")).hasCount(2);
    assertThat(text.locator("ul > li").first().locator("code")).hasText("02:00");
    assertThat(text.locator("ol > li")).hasText(new String[] {"First step", "Second step"});
    assertThat(text.locator("table th")).hasText(new String[] {"Task", "When"});
    assertThat(text.locator("table td a.citation")).hasText("2");
    assertThat(text.locator("blockquote")).hasText("Quoted note");
    assertThat(text.locator(".md-code code")).hasText("restart --now [1]");
    assertThat(text.locator(".md-code a.citation")).hasCount(0);
    assertThat(text.locator("hr")).hasCount(1);
    var link = text.locator("a[href='https://docs.example/guide']");
    assertThat(link).hasText("the guide");
    assertThat(link).hasAttribute("rel", "noopener noreferrer");
    assertThat(text.locator("a.citation")).hasText(new String[] {"1", "1", "2", "2"});
  }

  @Test
  void markupAndUnsafeLinksInAnAnswerStayText() {
    answer("""
        <img src=x onerror="window.pwned=1"> <script>window.pwned=2</script>
        [click](javascript:alert(1)) [plain](http://insecure.example) [creds](https://user:pw@site.example)
        **<b>bold markup</b>**""");
    var text = page.locator("#chat-log .answer-text");
    assertThat(text.locator("img, script, b")).hasCount(0);
    assertThat(text.locator("a:not(.citation)")).hasCount(0);
    assertThat(text).containsText("<img src=x onerror=\"window.pwned=1\">");
    assertThat(text).containsText("[click](javascript:alert(1))");
    assertThat(text).containsText("[plain](http://insecure.example)");
    assertThat(text.locator("p > strong")).hasText("<b>bold markup</b>");
    assertEquals(null, page.evaluate("() => window.pwned ?? null"));
  }

  @Test
  void aCodeBlockCanBeCopied() {
    context.grantPermissions(List.of("clipboard-read", "clipboard-write"),
        new com.microsoft.playwright.BrowserContext.GrantPermissionsOptions().setOrigin(baseUrl));
    answer("```\nline one\nline two\n```");
    var copy = page.locator("#chat-log .md-copy");
    copy.click();
    assertThat(copy).hasText("Copied");
    assertEquals("line one\nline two", page.evaluate("() => navigator.clipboard.readText()"));
  }

  @Test
  void aCitationPreviewsItsPassageOnHoverAndFocusAndEscapeClosesIt() {
    answer("Maintenance is on Sunday [1].");
    var citation = page.locator("#chat-log a.citation");
    var preview = page.locator("#chat-log .citation-preview");
    assertThat(preview).isHidden();
    citation.hover();
    assertThat(preview).isVisible();
    assertThat(preview).containsText("1 handbook.pdf");
    assertThat(preview).containsText("Maintenance starts on Sunday at 02:00");
    assertEquals(preview.getAttribute("id"), citation.getAttribute("aria-describedby"));
    assertThat(preview).hasAttribute("role", "tooltip");
    page.mouse().move(0, 0);
    assertThat(preview).isHidden();
    citation.focus();
    assertThat(preview).isVisible();
    page.keyboard().press("Escape");
    assertThat(preview).isHidden();
  }
}
