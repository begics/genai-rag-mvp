package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.LoadState;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Next client: the Library is for every signed-in user; the budget lives on Admin. */
@Tag("frontend")
class FrontendLibraryAccessTest extends FrontendSmokeSupport {
  private static final String LIMITS = "{\"fileBytes\":52428800,\"batchFiles\":50,\"batchBytes\":262144000,"
      + "\"storageBytes\":1000000000,\"indexBytes\":1000000000,\"extractedCharacters\":2500000,"
      + "\"paperImport\":{\"arxiv\":true,\"doi\":true}}";

  private void signedInAs(String authorities) {
    page.route("**/api/me", route -> route.fulfill(new Route.FulfillOptions().setContentType("application/json")
        .setBody("{\"subject\":\"smoke-user\",\"authorities\":[" + authorities + "]}")));
    page.route("**/api/limits", route -> route.fulfill(new Route.FulfillOptions()
        .setContentType("application/json").setBody(LIMITS)));
  }

  private void openLibrary() {
    page.navigate(nextBaseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    page.waitForLoadState(LoadState.NETWORKIDLE);
  }

  @Test
  void aSignedInUserWithoutFullAccessGetsTheLibraryWithoutAdministratorControls() {
    signedInAs("\"ROLE_USER\"");
    openLibrary();
    assertThat(page.locator("main h1")).hasText("Library");
    assertThat(page.locator("#file-rows tr").first()).isVisible();
    assertThat(page.locator("#upload-button")).isAttached();
    assertThat(page.locator("#paper-import-form")).isHidden();
    assertThat(page.locator("#budget-heading")).hasCount(0);
    // The Library is theirs (upload, review, delete), so its link is shown; Admin stays hidden.
    assertEquals(java.util.List.of("Ask", "Library"), page.locator(".app-nav a:visible").allInnerTexts());
    assertTrue(apiCalls.stream().noneMatch(call -> call.path().startsWith("/api/budget")
        || call.path().startsWith("/api/admin/")), "No administrator-only API may be called: " + apiCalls);
  }

  @Test
  void anAdministratorGetsPaperImportInTheLibraryButNoBudgetThere() {
    signedInAs("\"ROLE_USER\",\"ROLE_ADMIN\",\"ROLE_FULL_ACCESS\"");
    openLibrary();
    page.locator("#add-files").click();
    page.locator("#add-tab-import").click();
    assertThat(page.locator("#paper-import-form")).isVisible();
    page.locator("#add-files-close").click();
    assertThat(page.locator("#budget-heading")).hasCount(0);
    assertThat(page.locator(".app-nav a:visible")).hasText(new String[] {"Ask", "Library", "Admin"});
  }

  @Test
  void theBudgetAndItsRequestFormAreOnAdmin() {
    signedInAs("\"ROLE_USER\",\"ROLE_FULL_ACCESS\"");
    page.navigate(nextBaseUrl + "/ops");
    assertThat(page.locator("#budget-amount")).hasText("CHF 1.00");
    assertThat(page.locator("#budget-status")).containsText("Budget reached or exceeded");
    assertThat(page.locator("#budget-request-status")).containsText("pending");
    assertThat(page.locator("#budget-admin")).isHidden();
    page.locator("#budget-request-amount").fill("5.00");
    page.waitForResponse(response -> response.url().endsWith("/api/budget/requests")
        && response.request().method().equals("POST"), () -> page.locator("#budget-request-form button").click());
    assertTrue(apiCalls.stream().anyMatch(call -> call.method().equals("POST") && call.path().equals("/api/budget/requests")
        && CSRF_TOKEN.equals(call.headers().get("x-xsrf-token")) && call.body().contains("\"requestedChf\":\"5.00\"")));
  }

  @Test
  void anAdministratorDecidesBudgetRequestsOnAdmin() {
    signedInAs("\"ROLE_USER\",\"ROLE_ADMIN\",\"ROLE_FULL_ACCESS\"");
    page.route("**/api/admin/budgets/requests", route -> route.fulfill(new Route.FulfillOptions()
        .setContentType("application/json")
        .setBody("[{\"id\":\"aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa\",\"userSubject\":\"alice\",\"requestedChf\":5.00}]")));
    page.route("**/api/admin/budgets/requests/*/approve", route -> {
      assertEquals(CSRF_TOKEN, route.request().headers().get("x-xsrf-token"));
      route.fulfill(new Route.FulfillOptions().setStatus(204));
    });
    page.navigate(nextBaseUrl + "/ops");
    assertThat(page.locator("#budget-admin")).isVisible();
    assertThat(page.locator("#budget-admin-requests")).containsText("alice · CHF 5.00");
    page.waitForResponse(response -> response.url().endsWith("/approve"),
        () -> page.locator("#budget-admin-requests").getByText("Approve").click());
  }
}
