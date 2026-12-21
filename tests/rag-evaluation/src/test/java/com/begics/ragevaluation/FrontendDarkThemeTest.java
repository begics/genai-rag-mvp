package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.microsoft.playwright.options.LoadState;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The colour theme: System, Light or Dark from the rail, kept in the browser; dark text still meets WCAG AA. */
@Tag("frontend")
class FrontendDarkThemeTest extends FrontendSmokeSupport {
  @Test
  void theRailButtonCyclesSystemLightAndDarkAndTheChoiceIsKept() {
    page.navigate(baseUrl + "/files");
    var html = page.locator("html");
    var toggle = page.locator(".rail-foot .theme-toggle");
    assertThat(toggle).hasText("Theme: System");
    assertThat(html).hasAttribute("data-theme", "light");

    toggle.click();
    assertThat(toggle).hasText("Theme: Light");
    toggle.click();
    assertThat(toggle).hasText("Theme: Dark");
    assertThat(html).hasAttribute("data-theme", "dark");

    page.navigate(baseUrl + "/ops");
    assertThat(page.locator("html")).hasAttribute("data-theme", "dark");
    assertThat(page.locator(".rail-foot .theme-toggle")).hasText("Theme: Dark");
    assertEquals("#1f1c15", page.locator("meta[name=theme-color]").getAttribute("content"));

    page.locator(".rail-foot .theme-toggle").click();
    assertThat(page.locator("html")).hasAttribute("data-theme", "light");
    assertThat(page.locator(".rail-foot .theme-toggle")).hasText("Theme: System");
  }

  @Test
  void systemFollowsADarkDevice() {
    page.emulateMedia(new com.microsoft.playwright.Page.EmulateMediaOptions()
        .setColorScheme(com.microsoft.playwright.options.ColorScheme.DARK));
    page.navigate(baseUrl + "/assistant");
    assertThat(page.locator("html")).hasAttribute("data-theme", "dark");
  }

  @Test
  void textOnEveryPageMeetsAaContrastInTheDarkTheme() {
    page.addInitScript("localStorage.setItem('rag-theme', 'dark')");
    StringBuilder report = new StringBuilder();
    for (String path : List.of("/assistant", "/files", "/ops", "/how-it-works")) {
      page.setViewportSize(1280, 812);
      page.navigate(baseUrl + path);
      page.waitForLoadState(LoadState.NETWORKIDLE);
      assertThat(page.locator("html")).hasAttribute("data-theme", "dark");
      String found = String.valueOf(page.evaluate(FrontendAccessibilityDepthTest.CONTRAST));
      if (!found.equals("[]")) report.append('\n').append(path).append(": ").append(found.replace(", ", "\n    "));
    }
    assertEquals("", report.toString());
  }
}
