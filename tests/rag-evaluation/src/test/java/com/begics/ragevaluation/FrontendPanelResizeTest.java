package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.options.LoadState;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Ask page: the side panel's width can be changed by dragging its edge or with the keyboard, and is kept. */
@Tag("frontend")
class FrontendPanelResizeTest extends FrontendSmokeSupport {
  private double panelWidth() {
    return ((Number) page.evaluate("() => document.getElementById('memo-panel').getBoundingClientRect().width"))
        .doubleValue();
  }

  private void openMemo() {
    page.navigate(nextBaseUrl + "/assistant");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.waitForLoadState(LoadState.NETWORKIDLE);
    page.locator("#open-memo").click();
    assertThat(page.locator("#memo-panel")).isVisible();
  }

  @Test
  void theKeyboardWidensTheDragSetsAndHomeResetsTheWidth() {
    page.setViewportSize(1400, 900);
    openMemo();
    var handle = page.locator("#memo-panel .panel-resizer");
    assertThat(handle).isVisible();
    assertThat(handle).hasAttribute("role", "separator");
    double initial = panelWidth();
    assertEquals(420, initial, 1);

    handle.focus();
    page.keyboard().press("ArrowLeft");
    page.keyboard().press("ArrowLeft");
    assertEquals(500, panelWidth(), 1);
    assertThat(handle).hasAttribute("aria-valuenow", "500");

    var box = handle.boundingBox();
    page.mouse().move(box.x + box.width / 2, box.y + box.height / 2);
    page.mouse().down();
    page.mouse().move(700, box.y + box.height / 2, new com.microsoft.playwright.Mouse.MoveOptions().setSteps(5));
    page.mouse().up();
    assertEquals(700, panelWidth(), 2);
    // The page makes room for the panel.
    double mainRight = ((Number) page.evaluate(
        "() => parseFloat(getComputedStyle(document.querySelector('body > main')).paddingRight)")).doubleValue();
    assertTrue(mainRight >= 700, "main padding " + mainRight);

    page.reload();
    page.waitForLoadState(LoadState.NETWORKIDLE);
    page.locator("#open-memo").click();
    assertEquals(700, panelWidth(), 2);

    page.locator("#memo-panel .panel-resizer").focus();
    page.keyboard().press("Home");
    assertEquals(initial, panelWidth(), 1);
  }

  @Test
  void onANarrowScreenThePanelHasNoHandle() {
    page.setViewportSize(800, 900);
    openMemo();
    assertThat(page.locator("#memo-panel .panel-resizer")).isHidden();
  }
}
