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

  private void store(String... questions) {
    page.evaluate("qs => qs.forEach(q => RecentQuestions.remember(sessionStorage.getItem('rag-workspace-id'), q))",
        List.of(questions));
    page.evaluate("() => window.dispatchEvent(new Event('rag-recent-questions'))");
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
  void signedInUsersWithoutFullAccessSeeOnlyAsk() {
    page.route("**/api/me", route -> route.fulfill(new Route.FulfillOptions().setContentType("application/json")
        .setBody("{\"subject\":\"smoke-user\",\"authorities\":[\"ROLE_USER\"]}")));
    openAsk();
    assertEquals(List.of("Ask"), page.locator(".app-nav a:visible").allInnerTexts());
  }

  @Test
  void recentQuestionsAreListedNewestFirstAsTextAndCanBeCleared() {
    openAsk();
    store("When is maintenance?", "<img src=x onerror=window.pwned=1>", "Who approves budgets?");
    var questions = page.locator(".rail-recent .rail-question");
    assertThat(questions).hasText(new String[] {"Who approves budgets?", "<img src=x onerror=window.pwned=1>", "When is maintenance?"});
    assertThat(page.locator(".rail-recent img")).hasCount(0);
    assertEquals(null, page.evaluate("() => window.pwned ?? null"));

    page.locator(".rail-recent .rail-clear").click();
    assertThat(questions).hasCount(0);
    assertThat(page.locator(".rail-recent")).containsText("No questions yet");
    assertEquals("[]", String.valueOf(page.evaluate(
        "() => JSON.stringify(RecentQuestions.list(sessionStorage.getItem('rag-workspace-id')))")));
  }

  @Test
  void askingRemembersTheQuestionAndChoosingItOnlyFillsTheBox() {
    openAsk();
    page.locator("#question").fill("When is maintenance scheduled?");
    page.locator("#ask-button").click();
    page.locator("#chat-log .message.assistant .answer-text").first().waitFor();
    page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
    assertThat(page.locator(".rail-recent .rail-question").first()).hasText("When is maintenance scheduled?");

    page.locator("#question").fill("");
    int calls = apiCalls.size();
    page.locator(".rail-recent .rail-question").first().click();
    assertEquals("When is maintenance scheduled?", page.locator("#question").inputValue());
    assertEquals("question", page.evaluate("() => document.activeElement.id"));
    page.waitForTimeout(300);
    assertTrue(apiCalls.stream().skip(calls).noneMatch(call -> call.path().contains("/query")),
        "Choosing a recent question must not send it: " + apiCalls.stream().skip(calls).map(c -> c.method() + " " + c.path()).toList());

    page.locator(".rail-new").click();
    assertEquals("", page.locator("#question").inputValue());
    assertEquals("question", page.evaluate("() => document.activeElement.id"));
  }

  @Test
  void choosingARecentQuestionOnAnotherPageOpensAskWithItFilledIn() {
    openAsk();
    store("Who approves budgets?");
    page.navigate(nextBaseUrl + "/files");
    page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
    page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
    page.locator(".rail-recent .rail-question").first().click();
    page.waitForURL("**/assistant");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
    assertEquals("Who approves budgets?", page.locator("#question").inputValue());
    assertTrue(apiCalls.stream().noneMatch(call -> call.path().contains("/query")));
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
}
