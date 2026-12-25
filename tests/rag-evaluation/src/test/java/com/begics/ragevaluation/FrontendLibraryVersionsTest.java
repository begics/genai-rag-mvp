package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.LoadState;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Library: marking a file as a newer version of another, so Ask stops searching the old one. */
@Tag("frontend")
class FrontendLibraryVersionsTest extends FrontendSmokeSupport {
  private static final String OLD_ID = "11111111-1111-1111-1111-111111111111";
  private static final String NEW_ID = "22222222-2222-2222-2222-222222222222";

  private final List<String> puts = new CopyOnWriteArrayList<>();
  private final AtomicReference<String> oldReplacedBy = new AtomicReference<>(null);

  private static String file(String name) {
    return "{\"key\":\"" + UPLOADS + name + "\",\"filename\":\"" + name + "\",\"sizeBytes\":2048,\"indexed\":true,"
        + "\"indexable\":true,\"chunks\":2,\"indexedBytes\":512,\"status\":\"COMPLETED\",\"stage\":\"COMPLETED\","
        + "\"errorMessage\":null}";
  }

  private String documents() {
    String replaced = oldReplacedBy.get() == null ? "null" : "\"" + oldReplacedBy.get() + "\"";
    return "[{\"id\":\"" + NEW_ID + "\",\"source\":\"" + UPLOADS + "policy-v4.txt\",\"chunks\":2,\"replacedBy\":null},"
        + "{\"id\":\"" + OLD_ID + "\",\"source\":\"" + UPLOADS + "policy-v3.txt\",\"chunks\":2,\"replacedBy\":"
        + replaced + "}]";
  }

  private void library() {
    page.route("**/api/storage", route -> route.fulfill(new Route.FulfillOptions().setContentType("application/json")
        .setBody("{\"s3UsedBytes\":4096,\"s3LimitBytes\":1000000000,\"indexUsedBytes\":1024,"
            + "\"indexLimitBytes\":1000000000,\"files\":[" + file("policy-v4.txt") + "," + file("policy-v3.txt") + "]}")));
    page.route("**/api/indexing-jobs", route -> route.fulfill(new Route.FulfillOptions()
        .setContentType("application/json").setBody("[]")));
    page.route("**/api/documents", route -> route.fulfill(new Route.FulfillOptions()
        .setContentType("application/json").setBody(documents())));
    page.route("**/api/documents/*/replaced-by", route -> {
      String body = route.request().postData();
      puts.add(route.request().method() + " " + route.request().url().replaceAll(".*/api/", "/api/") + " " + body);
      oldReplacedBy.set(body.contains(NEW_ID) ? NEW_ID : null);
      route.fulfill(new Route.FulfillOptions().setContentType("application/json").setBody("{}"));
    });
    page.navigate(nextBaseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    page.waitForLoadState(LoadState.NETWORKIDLE);
    // The Library opens on what needs attention; searchable files are under All.
    page.locator("[data-library-view='all']").click();
  }

  private void open(String name) {
    page.evaluate("key => selectFile(key)", UPLOADS + name);
  }

  @Test
  void aDeletedFileIsStillAnnouncedAfterTheLibraryRefreshes() {
    library();
    page.route("**/api/uploads?*", route -> route.fulfill(new Route.FulfillOptions().setStatus(204)));
    page.onDialog(dialog -> dialog.accept());
    open("policy-v3.txt");
    page.locator("#detail-content").getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Delete file")).click();
    // The refresh used to replace the outcome with the file count before anyone could read it.
    assertThat(page.locator("#page-status")).hasText("policy-v3.txt was deleted.");
    page.waitForFunction("() => !refreshInProgress");
    assertThat(page.locator("#page-status")).hasText("policy-v3.txt was deleted.");
  }

  @Test
  void aNewerVersionReplacesTheOldOneWhichIsThenMarkedAndCanBeMadeCurrentAgain() {
    library();
    open("policy-v4.txt");
    var versions = page.locator("#detail-content .detail-section", new com.microsoft.playwright.Page.LocatorOptions()
        .setHas(page.getByRole(com.microsoft.playwright.options.AriaRole.HEADING,
            new com.microsoft.playwright.Page.GetByRoleOptions().setName("Versions"))));
    assertThat(versions).containsText("mark the older one so Ask stops searching it");
    var mark = versions.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Mark as replaced by this file"));
    assertThat(mark).isDisabled();
    versions.getByLabel("Older version").selectOption(OLD_ID);
    mark.click();

    assertThat(page.locator("#page-status")).hasText("policy-v3.txt is now replaced by policy-v4.txt; Ask no longer searches it.");
    assertEquals("PUT /api/documents/" + OLD_ID + "/replaced-by {\"documentId\":\"" + NEW_ID + "\"}", puts.getFirst());
    var oldRow = page.locator("#file-rows tr", new com.microsoft.playwright.Page.LocatorOptions()
        .setHasText("policy-v3.txt"));
    assertThat(oldRow.locator(".status-badge")).hasText("Replaced");
    assertThat(versions).containsText("Replaces policy-v3.txt. Ask searches this version only.");

    open("policy-v3.txt");
    assertThat(page.locator("#detail-content")).containsText(
        "Replaced by policy-v4.txt. Ask no longer searches this version.");
    page.locator("#detail-content").getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Make current again")).click();
    assertThat(oldRow.locator(".status-badge")).hasText("Searchable");
    assertEquals("PUT /api/documents/" + OLD_ID + "/replaced-by {\"documentId\":null}", puts.get(1));
  }
}
