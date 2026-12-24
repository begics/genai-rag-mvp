package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Route;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The Next client's side navigation: areas, recent questions, the phone menu. */
@Tag("frontend")
class FrontendNavigationShellTest extends FrontendSmokeSupport {
  private void openAsk() {
    page.navigate(nextBaseUrl + "/assistant");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    // Leaving a page while its first requests are in flight would be reported as failed requests.
    page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
  }

  @Test
  void onAWideScreenTheNavigationIsALeftColumnWithTheThreeAreas() {
    page.setViewportSize(1280, 900);
    for (String path : List.of("/assistant", "/files", "/ops", "/how-it-works")) {
      page.navigate(nextBaseUrl + path);
      assertThat(page.locator("#account-name")).hasText("smoke-user");
      page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
      var header = page.locator("header.topbar").boundingBox();
      var main = page.locator("main").boundingBox();
      assertTrue(header.x < 1 && header.height > header.width, path + " header is not a left column: " + header.width + "x" + header.height);
      assertTrue(main.x >= header.width - 1, path + " main does not sit right of the navigation");
      assertEquals(List.of("Ask", "Library", "Admin"), page.locator(".app-nav a:visible").allInnerTexts(), path);
      assertThat(page.locator(".rail-foot a[href='/how-it-works']")).hasText("How it works");
      if (path.equals("/how-it-works")) {
        assertThat(page.locator(".rail-foot a[href='/how-it-works']")).hasAttribute("aria-current", "page");
      }
      assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"), path);
    }
  }

  @Test
  void signedInUsersWithoutFullAccessSeeAskAndTheLibraryButNotAdmin() {
    page.route("**/api/me", route -> route.fulfill(new Route.FulfillOptions().setContentType("application/json")
        .setBody("{\"subject\":\"smoke-user\",\"authorities\":[\"ROLE_USER\"]}")));
    openAsk();
    assertEquals(List.of("Ask", "Library"), page.locator(".app-nav a:visible").allInnerTexts());
  }

  @Test
  void onAPhoneTheNavigationOpensFromAMenuButtonAndClosesWithEscape() {
    page.setViewportSize(375, 812);
    openAsk();
    var menu = page.locator("#rail-menu");
    assertThat(menu).isVisible();
    assertThat(menu).hasAttribute("aria-expanded", "false");
    assertThat(page.locator("#app-rail-body")).isHidden();
    menu.click();
    assertThat(menu).hasAttribute("aria-expanded", "true");
    assertThat(page.locator(".app-nav a:visible")).hasText(new String[] {"Ask", "Library", "Admin"});
    assertEquals("[]", String.valueOf(page.evaluate(SMALL_TARGETS)));
    page.keyboard().press("Escape");
    assertThat(menu).hasAttribute("aria-expanded", "false");
    assertThat(page.locator("#app-rail-body")).isHidden();
    assertEquals("rail-menu", page.evaluate("() => document.activeElement.id"));
    for (String path : List.of("/assistant", "/files", "/ops")) {
      page.navigate(nextBaseUrl + path);
      assertThat(page.locator("#account-name")).hasText("smoke-user");
      page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
      assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"), path);
    }
  }

  @Test
  void theLibraryKeepsItsWorkspaceUploadAndRowActionsReachableOnNarrowPhones() {
    for (int width : List.of(320, 390)) {
      page.setViewportSize(width, 844);
      page.navigate(nextBaseUrl + "/files");
      page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");

      var menu = page.locator("#rail-menu");
      assertThat(menu).isVisible();
      assertThat(page.locator("#app-rail-body")).isHidden();
      assertTrue((Boolean) page.evaluate("expectedWidth => document.documentElement.scrollWidth <= expectedWidth"
          + " && document.documentElement.clientWidth <= expectedWidth", width),
          "Library page exceeds " + width + "px viewport");
      assertThat(page.locator("#workspace-select option:checked")).hasText("Personal workspace");
      assertThat(page.locator(".page-heading .primary-link")).hasText("Add files");
      assertThat(page.locator(".page-heading .primary-link")).isVisible();
      assertTrue((Boolean) page.evaluate("""
          () => ['#workspace-select', '.page-heading .primary-link'].every(selector => {
            const bounds = document.querySelector(selector).getBoundingClientRect();
            return bounds.left >= 0 && bounds.right <= innerWidth;
          })
          """), "Workspace or upload shortcut is outside the viewport at " + width + "px");
      if (width <= 360) {
        assertTrue((Boolean) page.evaluate("""
            () => Array.from(document.querySelectorAll('.filter-field select'))
              .every(select => select.getBoundingClientRect().width >= innerWidth * 0.6)
            """), "Library filters are too narrow at " + width + "px");
      }

      menu.click();
      assertThat(page.locator(".app-nav a[href='/files']:visible")).hasText("Library");
      page.keyboard().press("Escape");
      assertThat(menu).hasAttribute("aria-expanded", "false");

      page.locator("[data-library-view='all']").click();
      var screenAction = page.locator("#file-rows tr").filter(
          new com.microsoft.playwright.Locator.FilterOptions().setHasText("notes.txt"))
          .getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
              new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Screen").setExact(true));
      assertThat(screenAction).isVisible();
      assertTrue((Boolean) page.evaluate("""
          () => {
            const main = document.querySelector('main').getBoundingClientRect();
            const row = document.querySelector('#file-rows tr').getBoundingClientRect();
            return main.left >= 0 && main.right <= innerWidth && row.left >= 0 && row.right <= innerWidth;
          }
          """), "Library content or file row exceeds " + width + "px viewport");
    }
  }
}
