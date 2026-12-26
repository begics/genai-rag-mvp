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
    routeJson("**/api/storage", () -> storageJson(files));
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
  void compareVersionsEditsOnlyTheVisibleQuestionAndKeepsSelectedFiles() {
    page.setViewportSize(360, 800);
    open();
    var compare = page.locator("#compare-versions");
    var box = page.locator("#question");
    var hint = page.locator(".composer-scope #comparison-hint");
    assertThat(hint).isHidden();
    assertThat(compare).isVisible();
    compare.click();
    String prompt = "Compare the current and previous versions. Cite each version.";
    assertThat(box).hasValue(prompt);
    assertThat(box).isFocused();
    box.fill("When is leave allowed? @book");
    box.press("Enter");
    assertThat(hint).hasText("Select both editions to compare");
    assertThat(hint).isVisible();
    assertThat(page.locator("#ask-form #source-count")).hasText("1 source");
    compare.click();
    compare.click();
    String question = prompt + " When is leave allowed?";
    assertThat(box).hasValue(question);
    assertTrue(bodies.isEmpty());
    assertEquals(true, page.evaluate("document.documentElement.scrollWidth <= innerWidth"));
    page.locator("#ask-button").click();
    page.waitForCondition(() -> !bodies.isEmpty());
    assertEquals(question, bodies.getFirst().get("question").getAsString());
    var sources = bodies.getFirst().getAsJsonArray("sources");
    assertEquals(1, sources.size());
    assertEquals(UPLOADS + "handbook.pdf", sources.get(0).getAsString());
    send("When is leave allowed?");
    assertEquals("When is leave allowed?", bodies.getLast().get("question").getAsString());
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
    box.pressSequentially("@book");
    box.press("Tab");
    assertThat(page.locator("#mention-chips .mention-chip")).hasText(new String[] {"hand-tools.md ×", "handbook.pdf ×"});
    assertThat(page.locator("#source-count")).hasText("2 sources");
    assertThat(page.locator("#comparison-hint")).isVisible();
    box.pressSequentially("cover?");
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
    assertThat(page.locator("#ask-form #source-count")).hasText("3 sources");
    page.locator("#source-picker-summary").click();
    page.locator("#source-picker-search").fill("handbook");
    var handbook = page.getByRole(com.microsoft.playwright.options.AriaRole.CHECKBOX,
        new com.microsoft.playwright.Page.GetByRoleOptions().setName("Search only in handbook.pdf"));
    assertThat(handbook).isVisible();
    handbook.check();
    assertThat(page.locator("#mention-chips .mention-chip")).hasText("handbook.pdf ×");

    assertThat(page.locator("#source-picker-summary")).containsText("1 selected file");
    assertThat(page.locator("#source-count")).hasText("1 source");

    page.locator(".advanced-settings > summary").click();
    page.locator("#document-type-filter").selectOption("pdf");
    page.locator(".advanced-settings > summary").click();
    // Everything that limits the search is one row of chips, also after the settings are closed again.
    assertThat(page.locator("#mention-chips .mention-chip"))
        .hasText(new String[] {"handbook.pdf ×", "PDF files only ×"});

    send("Summarize this file");
    JsonObject request = bodies.getLast();
    assertEquals(UPLOADS + "handbook.pdf", request.getAsJsonArray("sources").get(0).getAsString());
    assertEquals("pdf", request.get("documentType").getAsString());

    page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Page.GetByRoleOptions().setName("Stop searching only PDF files")).click();
    assertThat(page.locator("#mention-chips .mention-chip")).hasText("handbook.pdf ×");
    send("And now?");
    assertTrue(bodies.getLast().get("documentType").isJsonNull());
  }

  @Test
  void switchingWorkspacesUpdatesSendAndClearsEarlierFiltersOnAPhone() {
    page.setViewportSize(320, 812);
    String other = "22222222-2222-3333-4444-555555555555";
    String name = "Finance-" + "Q".repeat(60);
    routeJson("**/api/workspaces", """
        [{"id":"%s","name":"Personal workspace","role":"OWNER"},
         {"id":"%s","name":"%s","role":"OWNER"}]
        """.formatted(WORKSPACE_ID, other, name));
    open();
    page.locator("#question").fill("@book");
    page.locator("#question").press("Enter");
    assertThat(page.locator("#source-count")).hasText("1 source");
    page.locator(".advanced-settings > summary").click();
    page.locator("#document-type-filter").selectOption("pdf");
    page.unroute("**/api/storage");
    routeJson("**/api/storage", storageJson(""));
    page.locator("#workspace-select").selectOption(other);
    assertThat(page.locator("#send-workspace")).hasText(name);
    assertThat(page.locator("#source-count")).hasText("0 sources");
    assertThat(page.locator("#comparison-hint")).isHidden();
    assertThat(page.locator("#mention-chips button")).hasCount(0);
    assertThat(page.locator("#document-type-filter")).hasValue("");
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"
        + " && document.querySelector('#send-context').scrollWidth <= document.querySelector('#send-context').clientWidth"));
  }

  @Test
  void sourceCountReflectsTheIntersectionOfFileTypeAndSelection() {
    open();
    var count = page.locator("#ask-form #source-count");
    var hint = page.locator("#comparison-hint");
    page.locator(".advanced-settings > summary").click();
    page.locator("#document-type-filter").selectOption("pdf");
    page.locator(".advanced-settings > summary").click();
    assertThat(count).hasText("1 source");
    assertThat(hint).isVisible();
    page.locator("#source-picker-summary").click();
    page.locator("#source-picker-options input[value$='budget.xlsx']").check();
    assertThat(count).hasText("0 sources");
    page.locator("#mention-chips button").filter(new com.microsoft.playwright.Locator.FilterOptions()
        .setHasText("PDF files only")).click();
    assertThat(count).hasText("1 source");
    assertThat(hint).isVisible();
    page.locator("#mention-chips button").click();
    assertThat(count).hasText("3 sources");
    assertThat(hint).isHidden();
    assertTrue(bodies.isEmpty());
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
  void eachDepthSaysWhatItDoesAndOnlyAutoAndDeepMayPlanSearches() {
    open();
    String[][] depths = {
        {"auto", "for each question", "agent/query/stream"},
        {"fast", "3 passages", "query/stream"},
        {"balanced", "usual settings", "query/stream"},
        {"deep", "Plans up to 3 searches", "agent/query/stream"}};
    assertThat(page.locator("[data-preset=auto]")).hasAttribute("aria-pressed", "true");
    var options = page.locator(".advanced-settings > summary");
    assertThat(options).containsText("Auto");
    assertThat(page.locator("[data-preset=auto]")).isHidden();
    options.press("Enter");
    assertThat(page.locator("#assistant-mode")).isVisible();
    for (String[] depth : depths) {
      page.locator("[data-preset=" + depth[0] + "]").click();
      assertThat(page.locator("[data-preset][aria-pressed=true]")).hasCount(1);
      assertThat(page.locator("[data-preset=" + depth[0] + "]")).hasAttribute("aria-pressed", "true");
      assertThat(page.locator("#preset-description")).containsText(depth[1]);
      assertThat(options).containsText(page.locator("[data-preset=" + depth[0] + "]").innerText());
      send("Question for " + depth[0]);
      assertEquals(depth[0], bodies.getLast().get("preset").getAsString());
      assertEquals(depth[2], endpoints.getLast(), depth[0]);
    }

    page.reload();
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.waitForLoadState(LoadState.NETWORKIDLE);
    assertThat(page.locator("[data-preset=deep]")).hasAttribute("aria-pressed", "true");
    assertThat(options).containsText("Deep");
    assertThat(page.locator("#preset-description")).containsText("Plans up to 3 searches");
  }

  @Test
  void theNewAnswerFormatsAreOffered() {
    open();
    var mode = page.locator("#assistant-mode");
    assertThat(mode.locator("option")).containsText(new String[] {"Memo", "Bullet points", "Comparison table"});
    var options = page.locator(".advanced-settings > summary");
    options.click();
    mode.selectOption("table");
    options.click();
    assertThat(options).containsText("Comparison table");
    assertThat(mode).isHidden();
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
    page.locator(".advanced-settings > summary").click();
    for (int width : List.of(320, 390)) {
      page.setViewportSize(width, 812);
      Object small = page.evaluate("""
          () => [...document.querySelectorAll('.composer-wrap summary, .composer-wrap button, .composer-wrap select, #source-picker-search, #source-picker-options label, #mention-menu [role=option]')]
            .filter(el => el.offsetParent !== null && el.getBoundingClientRect().height < 44)
            .map(el => el.textContent + ':' + Math.round(el.getBoundingClientRect().height))
          """);
      assertEquals(List.of(), small, "Visible Ask controls are touch-sized at " + width + "px");
      assertTrue((Boolean) page.evaluate("expectedWidth => document.documentElement.scrollWidth <= expectedWidth", width),
          "Ask page exceeds " + width + "px viewport");
    }
  }
}
