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

/** Ask: naming documents with @, the Fast / Balanced / Deep presets, and the answer formats. */
@Tag("frontend")
class FrontendScopingTest extends FrontendSmokeSupport {
  private final List<String> endpoints = new CopyOnWriteArrayList<>();
  private final List<JsonObject> bodies = new CopyOnWriteArrayList<>();

  private static String file(String name, boolean indexed) {
    return "{\"key\":\"" + UPLOADS + name + "\",\"filename\":\"" + name + "\",\"sizeBytes\":100,\"indexed\":" + indexed
        + ",\"indexable\":true,\"chunks\":1,\"indexedBytes\":100,\"status\":\"" + (indexed ? "COMPLETED" : "UPLOADED")
        + "\",\"stage\":null,\"errorMessage\":null}";
  }

  private void open() {
    String files = String.join(",", file("handbook.pdf", true), file("hand-tools.md", true),
        file("handover.txt", false), file("budget.xlsx", true));
    page.route("**/api/storage", route -> route.fulfill(new Route.FulfillOptions().setContentType("application/json")
        .setBody("{\"s3UsedBytes\":1,\"s3LimitBytes\":1000000000,\"indexUsedBytes\":1,\"indexLimitBytes\":1000000000,"
            + "\"files\":[" + files + "]}")));
    page.route("**/api/{query,agent/query}/stream", route -> {
      endpoints.add(route.request().url().replaceAll(".*/api/", ""));
      bodies.add(JsonParser.parseString(route.request().postData()).getAsJsonObject());
      route.fulfill(new Route.FulfillOptions().setContentType("text/event-stream;charset=UTF-8")
          .setBody("event: result\ndata: {\"answer\":\"Done.\",\"sources\":[],\"steps\":[],\"maxSteps\":5}\n\n"));
    });
    page.navigate(baseUrl + "/assistant");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.waitForLoadState(LoadState.NETWORKIDLE);
    page.waitForFunction("() => !!currentStorage");
  }

  private void send(String question) {
    int before = bodies.size();
    page.locator("#question").fill(question);
    page.locator("#ask-button").click();
    page.waitForCondition(() -> bodies.size() > before);
    assertThat(page.locator("#ask-button")).isEnabled();
  }

  @Test
  void typingAtListsSearchableDocumentsAndChoosingOneScopesTheQuestion() {
    open();
    var box = page.locator("#question");
    box.fill("What does @han");
    var options = page.locator("#mention-menu [role=option]");
    assertThat(options).hasText(new String[] {"handbook.pdf", "hand-tools.md"});
    assertThat(box).hasAttribute("aria-expanded", "true");
    assertEquals("mention-option-0", box.getAttribute("aria-activedescendant"));
    box.press("ArrowDown");
    assertEquals("mention-option-1", box.getAttribute("aria-activedescendant"));
    box.press("Enter");
    assertTrue(bodies.isEmpty(), "choosing a document must not send the question");
    assertEquals("What does ", box.inputValue());
    assertThat(page.locator("#mention-chips .mention-chip")).hasText(new String[] {"hand-tools.md ×"});
    assertThat(page.locator("#mention-menu")).isHidden();

    box.press("End");
    box.type("@book");
    box.press("Tab");
    assertThat(page.locator("#mention-chips .mention-chip")).hasText(new String[] {"hand-tools.md ×", "handbook.pdf ×"});
    box.type("cover?");
    page.locator("#ask-button").click();
    page.waitForCondition(() -> !bodies.isEmpty());
    var sources = bodies.getFirst().getAsJsonArray("sources");
    assertEquals(2, sources.size());
    assertEquals(UPLOADS + "hand-tools.md", sources.get(0).getAsString());
    assertEquals(UPLOADS + "handbook.pdf", sources.get(1).getAsString());

    page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Page.GetByRoleOptions().setName("Stop searching only in handbook.pdf")).click();
    assertThat(page.locator("#mention-chips .mention-chip")).hasText(new String[] {"hand-tools.md ×"});
    send("Next question");
    assertEquals(1, bodies.getLast().getAsJsonArray("sources").size());
  }

  @Test
  void theMenuSaysWhenNothingMatchesClosesWithEscapeAndNamesAreText() {
    open();
    var box = page.locator("#question");
    box.fill("@nothing-like-this");
    assertThat(page.locator("#mention-menu")).containsText("No searchable document matches.");
    box.press("Escape");
    assertThat(page.locator("#mention-menu")).isHidden();
    assertThat(box).hasAttribute("aria-expanded", "false");
    box.fill("@handover");
    assertThat(page.locator("#mention-menu [role=option]")).hasCount(0);
    send("No mentions here");
    assertTrue(!bodies.getFirst().has("sources") || bodies.getFirst().get("sources").isJsonNull());
  }

  @Test
  void presetsChooseTheDepthAndDeepAndFastOverrideTheAgentSwitch() {
    open();
    assertThat(page.locator("[data-preset=balanced]")).hasAttribute("aria-pressed", "true");
    send("Balanced question");
    assertEquals("balanced", bodies.getLast().get("preset").getAsString());
    assertEquals("agent/query/stream", endpoints.getLast(), "Balanced follows the Agent switch, which is on");

    page.locator("[data-preset=fast]").click();
    assertThat(page.locator("[data-preset=fast]")).hasAttribute("aria-pressed", "true");
    assertThat(page.locator("[data-preset=balanced]")).hasAttribute("aria-pressed", "false");
    send("Fast question");
    assertEquals("fast", bodies.getLast().get("preset").getAsString());
    assertEquals("query/stream", endpoints.getLast(), "Fast never uses Agent mode");

    page.evaluate("() => { document.getElementById('agentic-enabled').checked = false; }");
    page.locator("[data-preset=deep]").click();
    send("Deep question");
    assertEquals("deep", bodies.getLast().get("preset").getAsString());
    assertEquals("agent/query/stream", endpoints.getLast(), "Deep always uses Agent mode");

    page.reload();
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.waitForLoadState(LoadState.NETWORKIDLE);
    assertThat(page.locator("[data-preset=deep]")).hasAttribute("aria-pressed", "true");
  }

  @Test
  void theNewAnswerFormatsAreOffered() {
    open();
    var mode = page.locator("#assistant-mode");
    assertThat(mode.locator("option")).containsText(new String[] {"Memo", "Bullet points", "Comparison table"});
    page.evaluate("() => { document.querySelector('.advanced-settings').open = true; }");
    mode.selectOption("table");
    send("Compare the two plans");
    assertEquals("table", bodies.getLast().get("assistantMode").getAsString());
  }

  @Test
  void onAPhoneTheScopeControlsAreTouchSized() {
    page.setViewportSize(375, 812);
    open();
    page.locator("#question").fill("@hand");
    page.locator("#question").press("Enter");
    assertThat(page.locator("#mention-chips .mention-chip")).hasCount(1);
    Object small = page.evaluate("""
        () => [...document.querySelectorAll('.composer-scope button, #mention-menu [role=option]')]
          .filter(el => el.offsetParent !== null && el.getBoundingClientRect().height < 44)
          .map(el => el.textContent + ':' + Math.round(el.getBoundingClientRect().height))
        """);
    assertEquals(List.of(), small);
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));
  }
}
