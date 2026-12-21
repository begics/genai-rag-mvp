package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.options.LoadState;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Admin page: one long page with eight sections and section links in the side navigation. */
@Tag("frontend")
class FrontendAdminSectionsTest extends FrontendSmokeSupport {
  private static final List<String> LABELS = List.of("Health", "Operating mode", "Quality", "Evaluations", "Incidents",
      "Audit trail", "Budget", "Settings");
  private static final List<String> IDS = List.of("health", "operating-mode", "quality", "evaluations", "incidents",
      "audit", "budget", "settings");

  private void open() {
    page.navigate(nextBaseUrl + "/ops");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.waitForLoadState(LoadState.NETWORKIDLE);
    assertThat(page.locator("#ops-status")).not().hasText("Loading workspace metrics…");
  }

  @Test
  void theAdminPageHasEightSectionsInOrderEachWithItsOwnHeading() {
    open();
    assertEquals("Admin · RAG assistant - rag-begic.ai", page.title());
    assertThat(page.locator("main h1")).hasText("Admin");
    assertEquals(IDS, page.locator("main [data-section-label]").evaluateAll("els => els.map(e => e.id)"));
    assertEquals(LABELS, page.locator("main [data-section-label]").evaluateAll("els => els.map(e => e.dataset.sectionLabel)"));
    for (String id : IDS) {
      int headings = ((Number) page.evaluate("id => document.querySelectorAll('#' + id + ' h2').length", id)).intValue();
      assertTrue(headings >= 1, id + " has no heading of its own");
    }
    assertEquals(0, ((Number) page.evaluate("() => document.querySelectorAll('.ops-metric h2').length")).intValue(),
        "metric titles sit below the section heading");
    assertTrue((Boolean) page.evaluate("() => { const main = document.querySelector('main'); "
        + "return main.lastElementChild.classList.contains('author-credit'); }"), "the author credit stays last");
  }

  @Test
  void theSideNavigationListsTheSectionsOnlyOnAdminAndEachLinkOpensItsSection() {
    page.setViewportSize(1280, 700);
    open();
    var links = page.locator("nav[aria-label='Admin sections'] a");
    assertThat(links).hasText(LABELS.toArray(new String[0]));
    for (int i = 0; i < IDS.size(); i++) {
      assertThat(links.nth(i)).hasAttribute("href", "#" + IDS.get(i));
    }
    links.nth(IDS.indexOf("settings")).click();
    assertThat(page.locator("#settings")).isInViewport();
    links.nth(IDS.indexOf("incidents")).click();
    assertThat(page.locator("#incidents")).isInViewport();

    page.navigate(nextBaseUrl + "/assistant");
    assertThat(page.locator("#account-name")).hasText("smoke-user");
    page.waitForLoadState(LoadState.NETWORKIDLE);
    assertThat(page.locator("nav.rail-sections")).hasCount(0);
  }

  @Test
  void onAPhoneTheSectionLinksLiveInTheMenuAndChoosingOneClosesIt() {
    page.setViewportSize(375, 800);
    open();
    assertThat(page.locator("nav[aria-label='Admin sections']")).isHidden();
    page.locator("#rail-menu").click();
    var link = page.locator("nav[aria-label='Admin sections'] a", new com.microsoft.playwright.Page.LocatorOptions().setHasText("Budget"));
    assertTrue(link.boundingBox().height >= 44, "section links are touch sized: " + link.boundingBox().height);
    link.click();
    assertThat(page.locator("#rail-menu")).hasAttribute("aria-expanded", "false");
    assertThat(page.locator("#budget")).isInViewport();
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"), "no sideways scrolling at 375 px");
  }

  @Test
  void formControlsInTheSectionsAreTouchSizedOnAPhone() {
    page.setViewportSize(375, 800);
    open();
    Object tooSmall = page.evaluate("""
        () => [...document.querySelectorAll('main select, main input:not([type=checkbox]):not([type=hidden]), main button, main .button')]
          .filter(el => el.offsetParent !== null && el.getBoundingClientRect().height < 44)
          .map(el => (el.id || el.className || el.tagName) + ':' + Math.round(el.getBoundingClientRect().height))
        """);
    assertEquals(List.of(), tooSmall);
  }

  @Test
  void noSidewaysScrollingOnAWideScreen() {
    page.setViewportSize(1280, 800);
    open();
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));
  }
}
