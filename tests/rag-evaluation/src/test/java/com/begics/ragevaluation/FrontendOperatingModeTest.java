package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.microsoft.playwright.Route;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The operator's kill switch: the banner on every page and the control on the Admin page. */
@Tag("frontend")
class FrontendOperatingModeTest extends FrontendSmokeSupport {
  private void mode(String body) {
    page.route("**/api/operating-mode", route -> route.fulfill(new Route.FulfillOptions()
        .setContentType("application/json").setBody(body)));
  }

  @Test
  void aReadOnlyModeShowsTheReasonAsTextOnTheAskPage() {
    mode("{\"mode\":\"READ_ONLY\",\"reason\":\"<b>Index rebuild</b> until 14:00\"}");
    page.navigate(baseUrl + "/assistant");

    var banner = page.locator("#operating-banner");
    assertThat(banner).containsText("Read-only");
    assertThat(banner).containsText("<b>Index rebuild</b> until 14:00");
    assertThat(banner.locator("b")).hasCount(0);
  }

  @Test
  void theNormalModeShowsNoBanner() {
    page.navigate(baseUrl + "/files");
    assertThat(page.locator("#logout-button")).isVisible();
    assertThat(page.locator("#operating-banner")).hasCount(0);
  }

  @Test
  void anAdminSwitchesToSuspendedWithAReason() {
    mode("{\"mode\":\"NORMAL\"}");
    AtomicReference<String> sent = new AtomicReference<>();
    page.route("**/api/ops/operating-mode", route -> {
      sent.set(route.request().postData());
      route.fulfill(new Route.FulfillOptions().setContentType("application/json").setBody(
          "{\"mode\":\"SUSPENDED\",\"reason\":\"Provider outage\",\"changedBy\":\"smoke-user\",\"changedAt\":\"2026-12-21T10:00:00Z\"}"));
    });
    page.navigate(baseUrl + "/ops#operating-mode");
    assertThat(page.locator("#operating-mode-status")).containsText("Current mode: Normal");

    page.locator("#operating-mode-select").selectOption("SUSPENDED");
    page.locator("#operating-mode-apply").click();
    assertThat(page.locator("#operating-mode-status")).containsText("Enter a reason");
    assertThat(page.locator("#app-dialog")).hasCount(0);

    page.locator("#operating-mode-reason").fill("  Provider outage ");
    page.locator("#operating-mode-apply").click();
    assertThat(page.locator("#app-dialog")).containsText("Questions, uploads, imports and searches are refused");
    page.locator("#app-dialog-cancel").click();
    assertThat(page.locator("#operating-mode-status")).hasText("Not changed.");
    assertEquals(null, sent.get());

    page.locator("#operating-mode-apply").click();
    page.locator("#app-dialog-confirm").click();

    assertThat(page.locator("#operating-mode-status")).containsText("Current mode: Suspended. Set by smoke-user");
    assertEquals("{\"mode\":\"SUSPENDED\",\"reason\":\"Provider outage\"}", sent.get());
  }
}
