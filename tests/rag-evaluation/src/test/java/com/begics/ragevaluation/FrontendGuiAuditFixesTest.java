package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Route;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Regression tests for the safe fixes from the GUI audit (G01 to G17). */
@Tag("frontend")
class FrontendGuiAuditFixesTest extends FrontendSmokeSupport {
  private void failStorage() {
    page.route("**/api/storage", route -> route.fulfill(new Route.FulfillOptions().setStatus(500)
        .setContentType("application/problem+json").setBody("{\"detail\":\"boom\"}")));
  }

  private void ignoreExpectedServerErrors() {
    browserErrors.removeIf(error -> error.startsWith("HTTP 500:") || error.contains("status of 500")
        || error.contains("Could not load"));
  }

  @Test
  void g01NextAssistantShowsTheStorageLoadErrorVisiblyInsteadOfOnlyInsideCollapsedDetails() {
    failStorage();
    page.navigate(nextBaseUrl + "/assistant");
    assertThat(page.locator("#wizard-load-error")).isVisible();
    assertThat(page.locator("#wizard-load-error-text")).containsText("Could not load your files");
    assertThat(page.locator("#wizard-load-refresh")).isVisible();
    assertFalse((Boolean) page.locator(".workspace-files").evaluate("details => details.open"));

    page.unroute("**/api/storage");
    page.locator("#wizard-load-refresh").click();
    assertThat(page.locator("#wizard-load-error")).isHidden();
    ignoreExpectedServerErrors();
  }

  @Test
  void g02NextAssistantMovesFocusWhenTheViewChanges() {
    page.navigate(nextBaseUrl + "/assistant");
    page.waitForFunction("() => isAuthenticated && !!currentStorage");
    assertThat(page.locator("#workspace")).hasAttribute("data-view", "ask");

    page.locator("#prepare-document").focus();
    page.locator("#prepare-document").press("Enter");
    assertThat(page.locator("#workspace")).hasAttribute("data-view", "prepare");
    assertThat(page.locator("#wizard-upload-title")).isFocused();

    page.locator("#wizard-return").press("Enter");
    assertThat(page.locator("#workspace")).hasAttribute("data-view", "ask");
    assertThat(page.locator("#chat-title")).isFocused();

    // The top-bar button is the only "Prepare a document" control in the Ask view.
    assertThat(page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Page.GetByRoleOptions().setName("Prepare a document"))).hasCount(1);
    page.locator("#prepare-document").focus();
    page.locator("#prepare-document").press("Enter");
    assertThat(page.locator("#wizard-upload-title")).isFocused();
    assertTrue((Boolean) page.evaluate("() => document.activeElement !== document.body"));
  }

  /** Focus is moved only when a step change hides the control that had it; focus the user left elsewhere stays. */
  @Test
  void g02TheWizardNeverTakesFocusThatWasNotInsideTheStepThatLeaves() {
    page.navigate(nextBaseUrl + "/assistant");
    page.waitForFunction("() => isAuthenticated && !!currentStorage");
    page.locator("#prepare-document").click();
    assertThat(page.locator("#workspace")).hasAttribute("data-view", "prepare");

    // The user was in the wizard, then clicked on empty page space: focus is on the body.
    page.locator("#file-input").focus();
    page.evaluate("() => document.body.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true }))");
    page.evaluate("() => document.activeElement.blur()");
    page.evaluate("() => setWizardStep('screening', 'Screening')");
    assertTrue((Boolean) page.evaluate("() => document.activeElement === document.body"),
        "a background step change must not pull focus to the heading");

    // Focus inside the step that leaves is carried to the new step.
    page.evaluate("() => setWizardStep('upload', 'Choose')");
    page.locator("#file-input").focus();
    page.evaluate("() => setWizardStep('review', 'Review')");
    assertThat(page.locator("#wizard-review-title")).isFocused();
  }

  @Test
  void g01TheLoadErrorDisappearsOnSignOut() {
    failStorage();
    page.navigate(nextBaseUrl + "/assistant");
    assertThat(page.locator("#wizard-load-error")).isVisible();
    page.evaluate("() => setAuthenticated(false)");
    assertThat(page.locator("#wizard-load-error")).isHidden();
    ignoreExpectedServerErrors();
  }

  @Test
  void g03VisuallyHiddenLabelsOnTheAssistantAreNotRenderedAsVisibleText() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      page.navigate(origin + "/assistant");
      page.waitForFunction("() => isAuthenticated && !!currentStorage");
      int visibleLabels = (Integer) page.evaluate("() => [...document.querySelectorAll('.sr-only')]"
          + ".filter(element => { const box = element.getBoundingClientRect();"
          + " return box.width > 1 || box.height > 1; }).length");
      assertEquals(0, visibleLabels, origin + " renders an .sr-only element larger than one pixel");
      assertTrue((Integer) page.evaluate("() => document.querySelectorAll('.sr-only').length") >= 3);
    }
  }

  @Test
  void g04ClassicAssistantShowsItsMainSectionsInDomOrder() {
    for (int width : new int[] {375, 1280}) {
      page.setViewportSize(width, 900);
      page.navigate(baseUrl + "/assistant");
      page.waitForFunction("() => isAuthenticated && !!currentStorage");
      @SuppressWarnings("unchecked")
      List<String> outOfOrder = (List<String>) page.evaluate("() => {"
          + " const blocks = [...document.querySelectorAll('main > *')]"
          + "   .filter(element => element.getBoundingClientRect().height > 0);"
          + " const problems = [];"
          + " for (let index = 1; index < blocks.length; index++) {"
          + "   if (blocks[index].getBoundingClientRect().top < blocks[index - 1].getBoundingClientRect().top) {"
          + "     problems.push((blocks[index].className || blocks[index].tagName) + ' is above '"
          + "       + (blocks[index - 1].className || blocks[index - 1].tagName)); } }"
          + " return problems; }");
      assertEquals(List.of(), outOfOrder, "visual order must match DOM order at " + width + "px");
    }
  }

  @Test
  void g05HiddenFolderInputsAreNotTabStopsButTheVisibleChooseFilesPathRemains() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      for (String path : List.of("/assistant", "/files")) {
        page.navigate(origin + path);
        page.waitForFunction("() => !!document.getElementById('folder-input')");
        assertEquals("-1", page.locator("#folder-input").getAttribute("tabindex"),
            origin + path + " leaves the hidden folder input in the tab order");
      }
    }
    // On Files the hidden file input is the keyboard path behind the "Choose files" label: it stays reachable.
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      page.navigate(origin + "/files");
      page.waitForFunction("() => !!document.getElementById('file-input')");
      assertEquals(null, page.locator("#file-input").getAttribute("tabindex"));
    }
  }

  private String accountStyle(String path) {
    page.navigate(nextBaseUrl + path);
    assertThat(page.locator("#logout-button")).isVisible();
    page.waitForFunction("() => document.getElementById('account-name').textContent !== ''");
    return (String) page.evaluate("() => { const button = getComputedStyle(document.getElementById('logout-button'));"
        + " const name = getComputedStyle(document.getElementById('account-name'));"
        + " return [button.borderTopWidth, button.borderTopLeftRadius, button.backgroundColor, button.color,"
        + " button.fontSize, button.fontWeight, name.color, name.fontSize, name.maxWidth].join('|'); }");
  }

  @Test
  void g06NextFilesAndOpsStyleTheSignOutButtonAndAccountNameLikeTheAssistant() {
    String assistant = accountStyle("/assistant");
    assertTrue(assistant.startsWith("1px|8px|rgb(255, 255, 255)"), assistant);
    assertEquals(assistant, accountStyle("/files"));
    assertEquals(assistant, accountStyle("/ops"));
  }

  @Test
  void g08AFailedLibraryLoadReplacesTheLoadingPlaceholdersInBothClients() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      page.route("**/api/storage", route -> route.fulfill(new Route.FulfillOptions().setStatus(500)
          .setContentType("application/problem+json").setBody("{\"detail\":\"boom\"}")));
      page.navigate(origin + "/files");
      assertThat(page.locator("#page-status")).containsText("Could not load your library");
      assertThat(page.locator("#budget-status")).hasText("Estimated usage not loaded.");
      assertThat(page.locator("#budget-amount")).hasText("Not loaded");
      assertThat(page.locator("#visible-count")).hasText("Not loaded");
      assertThat(page.locator("#file-rows")).not().containsText("Loading");
      assertThat(page.locator("#file-rows")).containsText("Files not loaded.");
      assertEquals(0, (Integer) page.evaluate("() => [...document.querySelectorAll("
          + "'#page-status, #budget-amount, #budget-status, #visible-count, #file-rows')]"
          + ".filter(element => /Loading/.test(element.textContent)).length"), origin);
      page.unroute("**/api/storage");
    }
    ignoreExpectedServerErrors();
  }

  @Test
  void g14EveryPageStartsWithASkipLinkThatIsVisibleOnlyOnFocus() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      for (String path : List.of("/assistant", "/files", "/ops", "/how-it-works")) {
        page.navigate(origin + path);
        // Let the page finish its first requests: leaving while one is in flight is reported as a failed request.
        page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
        String where = origin + path;
        assertEquals(1, (Integer) page.evaluate("() => document.querySelectorAll('a.skip-link').length"), where);
        assertTrue((Boolean) page.evaluate("() => document.querySelector('a.skip-link')"
            + ".getBoundingClientRect().bottom <= 0"), where + ": the skip link must be off screen until focused");
        page.keyboard().press("Tab");
        assertThat(page.locator("a.skip-link")).isFocused();
        assertTrue((Boolean) page.evaluate("() => { const box = document.querySelector('a.skip-link')"
            + ".getBoundingClientRect(); return box.top >= 0 && box.width > 40 && box.height > 16; }"),
            where + ": the focused skip link must be visible");
        page.keyboard().press("Enter");
        assertTrue((Boolean) page.evaluate("() => { const target = document.querySelector(location.hash);"
            + " return Boolean(target) && target.tagName === 'MAIN'; }"), where + ": the target must be main");
      }
    }
  }

  /**
   * The same navigation labels on every page of a client. The classic client keeps its four labels until it is retired;
   * the Next client's side navigation names the areas Ask, Library and Admin (How it works sits in its foot). The Next
   * client's How it works page is still the classic page it borrows, so it shows the classic labels until it is moved.
   */
  @Test
  void g17EveryPageUsesTheSameNavigationLabelsInBothClients() {
    for (String path : List.of("/assistant", "/files", "/ops", "/how-it-works")) {
      page.navigate(baseUrl + path);
      assertThat(page.locator("#account-name")).hasText("smoke-user");
      assertEquals(List.of("Ask", "How it works", "Files", "Ops"),
          page.locator(".app-nav a:visible").allInnerTexts(), baseUrl + path);
    }
    for (String path : List.of("/assistant", "/files", "/ops", "/how-it-works")) {
      page.navigate(nextBaseUrl + path);
      assertThat(page.locator("#account-name")).hasText("smoke-user");
      assertEquals(List.of("Ask", "Library", "Admin"),
          page.locator(".app-nav a:visible").allInnerTexts(), nextBaseUrl + path);
    }
  }

  /** G07: Files and Ops show who is signed in and offer Sign out in both clients (classic had neither). */
  @Test
  void g07FilesAndOpsShowTheAccountAndSignOutInBothClients() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      for (String path : List.of("/files", "/ops")) {
        page.navigate(origin + path);
        assertThat(page.locator("#account-name")).hasText("smoke-user");
        assertThat(page.locator("#logout-button")).isVisible();
        assertThat(page.locator("#login-link")).isHidden();
      }
    }
  }

  /** G05: the classic assistant has one visible file control; the native input is a hidden helper. */
  @Test
  void g05ClassicAssistantShowsOneChooseFilesButtonThatOpensThePicker() {
    page.navigate(baseUrl + "/assistant");
    page.waitForFunction("() => isAuthenticated && !!currentStorage");
    assertTrue((Boolean) page.evaluate("() => { const box = document.getElementById('file-input')"
        + ".getBoundingClientRect(); return box.width <= 1 && box.height <= 1; }"), "the native input is hidden");
    assertThat(page.locator("#upload-button")).hasText("Choose files");
    assertThat(page.locator("#upload-button")).isEnabled();
    com.microsoft.playwright.FileChooser chooser = page.waitForFileChooser(() -> page.locator("#upload-button").click());
    assertTrue(chooser.isMultiple());
    chooser.setFiles(new com.microsoft.playwright.options.FilePayload(
        "notes.txt", "text/plain", "Some notes.".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    assertThat(page.locator("#upload-button")).hasText("Upload 1 selected file");
  }

  /** G20: on a wide screen the classic Q&A panel keeps its own height instead of stretching to the side panel. */
  @Test
  void g20ClassicQuestionPanelDoesNotStretchToTheSidePanel() {
    page.setViewportSize(1280, 900);
    page.navigate(baseUrl + "/assistant");
    page.waitForFunction("() => isAuthenticated && !!currentStorage");
    assertTrue((Boolean) page.evaluate("() => document.querySelector('.chat-panel').getBoundingClientRect().height"
        + " < document.querySelector('.side-panel').getBoundingClientRect().height - 100"),
        "the question panel must be shorter than the long side panel");
  }

  @Test
  void g15ClearHistoryButtonNameContainsItsVisibleText() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      page.navigate(origin + "/assistant");
      page.waitForFunction("() => isAuthenticated && !!currentStorage");
      assertThat(page.locator("#clear-chat")).hasText("Clear history");
      assertEquals(null, page.locator("#clear-chat").getAttribute("aria-label"), origin);
      assertThat(page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
          new com.microsoft.playwright.Page.GetByRoleOptions().setName("Clear history"))).hasCount(1);
    }
  }

  @Test
  void g16NoGenericSpanOrDivCarriesAnAriaLabelWithoutARole() {
    String script = "() => [...document.querySelectorAll('span[aria-label], div[aria-label], p[aria-label]')]"
        + ".filter(element => !element.getAttribute('role')).map(element => element.id || element.className)";
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      for (String path : List.of("/assistant", "/files", "/ops", "/how-it-works")) {
        page.navigate(origin + path);
        page.waitForFunction("() => !!document.querySelector('main')");
        if (path.equals("/assistant")) {
          page.waitForFunction("() => isAuthenticated && !!currentStorage");
          // The emptied chat rebuilds the suggestions group from script.
          page.locator("#clear-chat").click();
        }
        assertEquals(List.of(), page.evaluate(script), origin + path);
      }
    }
  }

  @Test
  void g17NextNavigationLabelsInTheHtmlSourceMatchWhatTheShellScriptRenders() {
    java.util.regex.Pattern link = java.util.regex.Pattern.compile(
        "<a class=\"account-link\" href=\"(/[a-z-]+)\"[^>]*>([^<]+)</a>");
    for (String path : List.of("/assistant", "/files", "/ops")) {
      String source = page.request().get(nextBaseUrl + path).text();
      java.util.Map<String, String> declared = new java.util.LinkedHashMap<>();
      java.util.regex.Matcher matcher = link.matcher(source.substring(source.indexOf("app-nav")));
      while (matcher.find() && declared.size() < 4) declared.put(matcher.group(1), matcher.group(2));
      page.navigate(nextBaseUrl + path);
      page.waitForLoadState();
      for (var entry : declared.entrySet()) {
        assertThat(page.locator("header.topbar a.account-link[href='" + entry.getKey() + "']")).hasText(entry.getValue());
      }
      assertEquals(4, declared.size(), path);
    }
  }
}
