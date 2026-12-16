package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Assistant explanatory sections and access-denied page. */
@Tag("frontend")
class FrontendGuideSmokeTest extends FrontendSmokeSupport {
  @Test
  void assistantOmitsRemovedGuidesOnBothFrontendsWithoutJavascript() {
    try (BrowserContext staticContext = browser.newContext(
        new Browser.NewContextOptions().setJavaScriptEnabled(false))) {
      Page staticPage = staticContext.newPage();
      for (String origin : List.of(baseUrl, nextBaseUrl)) {
        staticPage.navigate(origin + "/assistant");
        assertThat(staticPage.locator("#ops-guide, #system-details")).hasCount(0);
        assertThat(staticPage.locator("body")).not().containsText("DevOps, MLOps & LLMOps in this app");
        assertThat(staticPage.locator("body")).not().containsText("System map · how files become answers");
        assertThat(staticPage.locator("#current-models")).hasCount(1);
      }
      assertEquals(List.of(), apiCalls, "Static pages must not call the backend without JavaScript");
    }
  }

  @Test
  void bothFrontendsPublishTheRagUserGuide() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      page.navigate(origin + "/how-it-works");
      assertThat(page.locator("h1")).hasText("How your documents become answers");
      assertThat(page.locator("#workflow")).containsText("Review and approve");
      assertThat(page.locator("#pipeline")).containsText("searched by exact wording and by meaning");
      assertThat(page.locator("#limits")).containsText("A source citation is a lead to inspect");
      assertThat(page.locator(".guide-source-external")).hasAttribute(
          "href", "https://www.amazee.io/blog/post/data-pipelines-for-rag");
    }
  }

  @Test
  void guideHeaderShowsTheSignedInAccountOnBothFrontends() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      page.navigate(origin + "/how-it-works");
      assertThat(page.locator("#account-name")).hasText("smoke-user");
      assertThat(page.locator("#login-link")).isHidden();
      assertThat(page.locator("#logout-button")).isVisible();
      assertThat(page.locator(".app-nav a[href='/files']")).isVisible();
      assertThat(page.locator(".app-nav a[href='/ops']")).isVisible();
    }
  }

  @Test
  void guideHeaderOffersSignInWhenSignedOut() {
    signedIn = false;
    page.navigate(baseUrl + "/how-it-works");
    assertThat(page.locator("#login-link")).isVisible();
    assertThat(page.locator("#login-link")).hasAttribute("href", "/sign-in?returnTo=how-it-works");
    assertThat(page.locator("#logout-button")).isHidden();
    assertThat(page.locator("#account-name")).isEmpty();
    assertThat(page.locator(".app-nav a[href='/files']")).isHidden();
  }

  @Test
  void guideCanSignOutWithCsrfProtection() {
    var csrfHeader = new java.util.concurrent.atomic.AtomicReference<String>();
    page.route("**/logout", route -> {
      csrfHeader.set(route.request().headers().get("x-xsrf-token"));
      route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
          .setStatus(204).setHeaders(java.util.Map.of("X-Logout-Location", baseUrl + "/login-failed.html")));
    });
    page.navigate(baseUrl + "/how-it-works");
    page.locator("#logout-button").click();
    assertThat(page.locator("h1")).hasText("Sign-in could not be completed");
    assertEquals(CSRF_TOKEN, csrfHeader.get());
  }

  @Test
  void accessDeniedPageCanSignOutWithCsrfProtection() {
    var csrfHeader = new java.util.concurrent.atomic.AtomicReference<String>();
    page.route("**/logout", route -> {
      csrfHeader.set(route.request().headers().get("x-xsrf-token"));
      route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
          .setStatus(204).setHeaders(java.util.Map.of("X-Logout-Location", baseUrl + "/login-failed.html")));
    });
    page.navigate(baseUrl + "/access-denied.html");
    assertThat(page.locator("h1")).hasText("Access denied");
    page.locator("#logout-button").click();
    assertThat(page.locator("h1")).hasText("Sign-in could not be completed");
    assertEquals(CSRF_TOKEN, csrfHeader.get());
  }

}
