package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
  void theVisibleSourcePickerAndFilterSummaryMatchTheSubmittedScope() {
    open();
    assertThat(page.locator("#source-picker-summary")).containsText("All 3 searchable files");
    page.locator("#source-picker-summary").click();
    page.locator("#source-picker-search").fill("handbook");
    var handbook = page.getByRole(com.microsoft.playwright.options.AriaRole.CHECKBOX,
        new com.microsoft.playwright.Page.GetByRoleOptions().setName("Search only in handbook.pdf"));
    assertThat(handbook).isVisible();
    handbook.check();
    assertThat(page.locator("#mention-chips .mention-chip")).hasText("handbook.pdf ×");

    page.locator(".advanced-settings > summary").click();
    page.locator("#source-filter").fill("handbook.pdf");
    page.locator("#document-type-filter").selectOption("pdf");
    page.locator(".advanced-settings > summary").click();
    assertThat(page.locator("#scope-summary")).containsText("1 selected");
    assertThat(page.locator("#scope-summary")).containsText("handbook.pdf");
    assertThat(page.locator("#scope-summary")).containsText("PDF");

    send("Summarize this file");
    JsonObject request = bodies.getLast();
    assertEquals(UPLOADS + "handbook.pdf", request.getAsJsonArray("sources").get(0).getAsString());
    assertEquals("handbook.pdf", request.get("source").getAsString());
    assertEquals("pdf", request.get("documentType").getAsString());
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
    page.locator(".advanced-settings > summary").click();
    var agentToggle = page.locator("#agentic-enabled");
    assertThat(page.locator("[data-preset=auto]")).hasAttribute("aria-pressed", "true");
    assertThat(page.locator("[data-preset=balanced]")).hasAttribute("aria-pressed", "false");
    assertThat(agentToggle).isEnabled();
    assertThat(page.locator("#effective-research")).containsText("chosen for each question");
    send("Auto question");
    assertEquals("auto", bodies.getLast().get("preset").getAsString());
    assertEquals("agent/query/stream", endpoints.getLast(), "Auto follows the Agent switch, which is on");

    page.locator("[data-preset=balanced]").click();
    assertThat(page.locator("[data-preset=auto]")).hasAttribute("aria-pressed", "false");
    assertThat(agentToggle).isEnabled();
    assertThat(agentToggle).isChecked();
    assertThat(page.locator("#effective-research")).isVisible();
    assertThat(page.locator("#effective-research")).containsText("on");
    send("Balanced question");
    assertEquals("balanced", bodies.getLast().get("preset").getAsString());
    assertEquals("agent/query/stream", endpoints.getLast(), "Balanced follows the Agent switch, which is on");

    agentToggle.uncheck();
    assertThat(page.locator("#agent-balanced-description")).containsText("Off");
    assertThat(page.locator("#effective-research")).containsText("off");
    page.locator("[data-preset=fast]").click();
    assertThat(page.locator("[data-preset=fast]")).hasAttribute("aria-pressed", "true");
    assertThat(page.locator("[data-preset=balanced]")).hasAttribute("aria-pressed", "false");
    assertThat(agentToggle).isDisabled();
    assertFalse((Boolean) page.evaluate("() => document.getElementById('agentic-enabled').checked"));
    assertThat(page.locator("#effective-research")).isVisible();
    assertThat(page.locator("#effective-research")).containsText("off");
    send("Fast question");
    assertEquals("fast", bodies.getLast().get("preset").getAsString());
    assertEquals("query/stream", endpoints.getLast(), "Fast never uses Agent mode");

    page.locator("[data-preset=deep]").click();
    assertThat(agentToggle).isDisabled();
    assertFalse((Boolean) page.evaluate("() => document.getElementById('agentic-enabled').checked"));
    assertThat(page.locator("#effective-research")).isVisible();
    assertThat(page.locator("#effective-research")).containsText("on");
    send("Deep question");
    assertEquals("deep", bodies.getLast().get("preset").getAsString());
    assertEquals("agent/query/stream", endpoints.getLast(), "Deep always uses Agent mode");

    page.locator("[data-preset=balanced]").click();
    assertThat(agentToggle).isEnabled();
    assertFalse((Boolean) page.evaluate("() => document.getElementById('agentic-enabled').checked"));
    assertThat(page.locator("#agent-balanced-description")).containsText("Off");
    assertThat(page.locator("#effective-research")).containsText("off");
    send("Balanced without agent");
    assertEquals("query/stream", endpoints.getLast());

    page.locator("[data-preset=deep]").click();
    page.reload();
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.waitForLoadState(LoadState.NETWORKIDLE);
    assertThat(page.locator("[data-preset=deep]")).hasAttribute("aria-pressed", "true");
    assertThat(page.locator("#effective-research")).containsText("on");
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
    page.setViewportSize(320, 812);
    open();
    page.locator("#source-picker-summary").click();
    assertThat(page.locator("#source-picker-search")).isVisible();
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));
    page.locator("#source-picker-summary").click();
    page.locator("#question").fill("@hand");
    page.locator("#question").press("Enter");
    assertThat(page.locator("#mention-chips .mention-chip")).hasCount(1);
    for (int width : List.of(320, 390)) {
      page.setViewportSize(width, 812);
      Object small = page.evaluate("""
          () => [...document.querySelectorAll('.composer-scope summary, .composer-scope button, #source-picker-search, #source-picker-options label, #mention-menu [role=option]')]
            .filter(el => el.offsetParent !== null && el.getBoundingClientRect().height < 44)
            .map(el => el.textContent + ':' + Math.round(el.getBoundingClientRect().height))
          """);
      assertEquals(List.of(), small, "Visible Ask controls are touch-sized at " + width + "px");
      assertTrue((Boolean) page.evaluate("expectedWidth => document.documentElement.scrollWidth <= expectedWidth", width),
          "Ask page exceeds " + width + "px viewport");
    }
  }
}
