package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

import com.microsoft.playwright.Route;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Admin page: the hash-chained audit trail, its verification and the latest records. */
@Tag("frontend")
class FrontendAuditTrailTest extends FrontendSmokeSupport {
  private void audit(String body) {
    page.route("**/api/ops/audit?limit=50", route -> route.fulfill(new Route.FulfillOptions()
        .setContentType("application/json").setBody(body)));
  }

  @Test
  void showsAnIntactChainAndTheLatestRecordsAsText() {
    audit("""
        {"verification":{"valid":true,"checked":2,"firstBrokenId":null},"events":[
         {"id":2,"occurredAt":"2026-12-21T10:00:00Z","actor":"<img src=x onerror=window.pwned=1>","workspaceId":null,
          "action":"DELETE","target":"/api/uploads","status":204},
         {"id":1,"occurredAt":"2026-12-21T09:00:00Z","actor":"alice","workspaceId":"11111111-2222-3333-4444-555555555555",
          "action":"POST","target":"/api/uploads","status":201}]}""");
    page.navigate(baseUrl + "/ops");

    assertThat(page.locator("#audit-status")).hasText("Chain intact: 2 records checked.");
    var rows = page.locator("#audit-table tbody tr");
    assertThat(rows).hasCount(2);
    assertThat(rows.first()).containsText("DELETE /api/uploads");
    assertThat(rows.first().locator("img")).hasCount(0);
    assertThat(rows.nth(1)).containsText("11111111-2222-3333-4444-555555555555");
    assertThat(page.locator("#audit-download")).isEnabled();
  }

  @Test
  void aBrokenChainIsReportedWithTheFirstBrokenRecord() {
    audit("{\"verification\":{\"valid\":false,\"checked\":7,\"firstBrokenId\":5},\"events\":[]}");
    page.navigate(baseUrl + "/ops");

    assertThat(page.locator("#audit-status")).containsText("Chain broken at record 5");
    assertThat(page.locator("#audit-status")).hasClass(java.util.regex.Pattern.compile(".*error.*"));
    assertThat(page.locator("#audit-table")).isHidden();
  }
}
