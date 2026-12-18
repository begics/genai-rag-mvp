package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Route;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Depth checks beyond structure: upload limit boundaries, live-region stability, expired sessions and
 * keyboard order. The contrast report is opt-in because its findings are design decisions.
 */
@Tag("frontend")
class FrontendAccessibilityDepthTest extends FrontendSmokeSupport {
  private static final String CONTRAST = """
      () => {
        const parse = value => {
          const m = value.match(/rgba?\\(([^)]+)\\)/);
          if (!m) return null;
          const p = m[1].split(/[ ,\\/]+/).filter(Boolean).map(Number);
          return { r: p[0], g: p[1], b: p[2], a: p.length > 3 ? p[3] : 1 };
        };
        const over = (top, bottom) => ({
          r: top.r * top.a + bottom.r * (1 - top.a), g: top.g * top.a + bottom.g * (1 - top.a),
          b: top.b * top.a + bottom.b * (1 - top.a), a: 1 });
        const lum = c => { const f = v => { v /= 255; return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4); };
          return 0.2126 * f(c.r) + 0.7152 * f(c.g) + 0.0722 * f(c.b); };
        const background = element => {
          const layers = [];
          for (let e = element; e; e = e.parentElement) {
            const style = getComputedStyle(e);
            if (style.backgroundImage !== 'none') return null;
            const c = parse(style.backgroundColor);
            if (c && c.a > 0) { layers.push(c); if (c.a === 1) break; }
          }
          let result = { r: 255, g: 255, b: 255, a: 1 };
          for (const layer of layers.reverse()) result = over(layer, result);
          return result;
        };
        const found = new Map();
        const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
        while (walker.nextNode()) {
          const node = walker.currentNode;
          if (!node.textContent.trim()) continue;
          const element = node.parentElement;
          const style = getComputedStyle(element);
          const rect = element.getBoundingClientRect();
          if (style.visibility === 'hidden' || style.display === 'none' || rect.width === 0 || rect.height === 0) continue;
          if (element.closest('[hidden], script, style, [disabled]')) continue;
          const bg = background(element);
          if (!bg) continue;
          let fg = parse(style.color);
          if (!fg) continue;
          fg = over({ ...fg, a: fg.a * Number(style.opacity) }, bg);
          const l1 = lum(fg), l2 = lum(bg);
          const ratio = (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
          const size = parseFloat(style.fontSize);
          const large = size >= 24 || (size >= 18.66 && Number(style.fontWeight) >= 700);
          if (ratio < (large ? 3 : 4.5)) {
            const key = `${element.tagName.toLowerCase()}.${element.className} ${style.color} on ${style.backgroundColor}`;
            found.set(key, `${ratio.toFixed(2)}:1 "${node.textContent.trim().slice(0, 30)}"`);
          }
        }
        return Array.from(found, ([k, v]) => `${k} -> ${v}`);
      }
      """;

  private static final String KEYBOARD = """
      () => {
        const problems = [];
        document.querySelectorAll('[tabindex]').forEach(e => {
          if (Number(e.getAttribute('tabindex')) > 0) problems.push(`positive tabindex on #${e.id}`);
        });
        return problems;
      }
      """;

  private static final String LIMITS = "{\"fileBytes\":10,\"batchFiles\":3,\"batchBytes\":20,"
      + "\"storageBytes\":1000000,\"indexBytes\":1000000,\"extractedCharacters\":5}";

  private String uploadButtonFor(String origin, String files) {
    page.route("**/api/limits", route -> route.fulfill(
        new Route.FulfillOptions().setContentType("application/json").setBody(LIMITS)));
    // Classic adds documents on its Ask page; the Next client's Library is its Files page.
    page.navigate(origin + (origin.equals(baseUrl) ? "/assistant" : "/files"));
    page.waitForFunction("() => isAuthenticated && !!currentStorage");
    if (page.locator("#prepare-document").count() > 0 && origin.equals(baseUrl)) page.locator("#prepare-document").click();
    if (origin.equals(baseUrl)) {
      page.evaluate("() => { selectedFiles = " + files + "; updateFileSelection(); }");
    } else {
      // The Library reads the selection from its file input.
      page.evaluate("() => { Object.defineProperty(document.getElementById('file-input'), 'files',"
          + " { configurable: true, value: " + files + " }); renderUploadQueue(); }");
    }
    return page.locator("#upload-button").textContent().trim()
        + "|" + page.locator("#upload-button").isDisabled();
  }

  private void expectUpload(String origin, String files, String label, boolean disabled, String when) {
    String actual = uploadButtonFor(origin, files);
    page.unrouteAll();
    assertTrue(actual.endsWith("|" + disabled), origin + " " + when + ": " + actual);
    if (label != null) assertEquals(label + "|" + disabled, actual, origin + " " + when);
  }

  @Test
  void uploadFileLimitIsEnforcedBelowAtAndAboveTheBoundaryInBothClients() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      expectUpload(origin, "[{name:'a.txt',size:9}]", null, false, "below the file limit");
      expectUpload(origin, "[{name:'a.txt',size:10}]", null, false, "at the file limit");
      expectUpload(origin, "[{name:'a.txt',size:11}]",
          origin.equals(baseUrl) ? "A file exceeds 10 bytes" : "1 file(s) exceed 10 B", true,
          "above the file limit");
    }
  }

  /** The Next client prepares exactly one document per run, so batch limits apply to the classic client. */
  @Test
  void uploadBatchLimitsAreEnforcedBelowAtAndAboveTheBoundaryInTheClassicClient() {
    expectUpload(baseUrl, "[{name:'a',size:5},{name:'b',size:5},{name:'c',size:5}]", null, false,
        "at the batch file count");
    expectUpload(baseUrl, "[{name:'a',size:1},{name:'b',size:1},{name:'c',size:1},{name:'d',size:1}]",
        "Select at most 3 files", true, "above the batch file count");
    expectUpload(baseUrl, "[{name:'a',size:10},{name:'b',size:10}]", null, false,
        "at the batch byte limit");
    expectUpload(baseUrl, "[{name:'a',size:10},{name:'b',size:10},{name:'c',size:1}]",
        "Batch exceeds 20 bytes", true, "above the batch byte limit");
  }

  @Test
  void liveRegionsAreNotRewrittenWhileTheLibraryIsUnchanged() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      page.navigate(origin + "/files");
      page.waitForLoadState();
      page.waitForTimeout(800);
      Object rewrites = page.evaluate("""
          () => new Promise(resolve => {
            const regions = Array.from(document.querySelectorAll('[aria-live], [role=status], [role=log]'))
              .filter(region => region.id !== 'last-updated');
            let count = 0;
            const observer = new MutationObserver(records => { count += records.length; });
            regions.forEach(region => observer.observe(region,
              { childList: true, characterData: true, subtree: true }));
            setTimeout(() => { observer.disconnect(); resolve(count); }, 8000);
          })
          """);
      assertEquals(0, ((Number) rewrites).intValue(),
          origin + " rewrote a live region during an unchanged refresh");
    }
  }

  @Test
  void anExpiredSessionOnTheFilesPageAsksTheUserToSignInInBothClients() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      page.route("**/api/storage", route -> route.fulfill(
          new Route.FulfillOptions().setStatus(401).setContentType("application/json").setBody("{}")));
      page.route("**/api/me", route -> route.fulfill(
          new Route.FulfillOptions().setStatus(401).setContentType("application/json").setBody("{}")));
      page.navigate(origin + "/files");
      page.waitForLoadState();
      assertThat(page.locator("#page-status")).containsText("Sign in");
      assertTrue(page.locator("#page-status").getAttribute("role").equals("status"),
          origin + " status announcement");
      page.unrouteAll();
    }
    browserErrors.clear();
  }

  @Test
  void keyboardOrderHasNoPositiveTabindexAndEveryStopIsVisible() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      for (String path : List.of("/assistant", "/files", "/ops", "/how-it-works")) {
        page.setViewportSize(1280, 812);
        page.navigate(origin + path);
        page.waitForLoadState();
        page.waitForTimeout(400);
        assertEquals(List.of(), page.evaluate(KEYBOARD), origin + path);
        for (int stop = 0; stop < 150; stop++) {
          page.keyboard().press("Tab");
          String focused = String.valueOf(page.evaluate("""
              () => { const e = document.activeElement;
                if (!e || e === document.body) return 'END';
                const r = e.getBoundingClientRect();
                return r.width > 0 && r.height > 0 ? 'ok' : 'invisible #' + e.id + '.' + e.className; }
              """));
          if (focused.equals("END")) break;
          assertEquals("ok", focused, origin + path + " tab stop " + stop);
        }
      }
    }
  }

  private static final String FOCUS_SIGNATURE = """
      selector => {
        const e = document.querySelector(selector);
        const parts = [];
        for (let node = e, depth = 0; node && depth < 3; node = node.parentElement, depth++) {
          const s = getComputedStyle(node);
          parts.push([s.outlineStyle, s.outlineWidth, s.outlineColor, s.boxShadow, s.borderTopColor,
            s.borderTopWidth, s.backgroundColor].join('|'));
        }
        return parts.join('//');
      }
      """;

  @Test
  void theQuestionAndSearchBoxesShowAVisibleChangeWhenFocusedInBothClients() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      for (String[] target : new String[][] {{"/assistant", "#question"}, {"/files", "#search-input"}}) {
        page.setViewportSize(1280, 812);
        page.navigate(origin + target[0]);
        page.waitForLoadState();
        page.waitForTimeout(400);
        page.evaluate("() => document.activeElement && document.activeElement.blur()");
        Object before = page.evaluate(FOCUS_SIGNATURE, target[1]);
        page.locator(target[1]).focus();
        Object after = page.evaluate(FOCUS_SIGNATURE, target[1]);
        System.out.println("A11Y-FOCUS | " + origin + target[0] + " " + target[1] + " changed="
            + !before.equals(after));
        assertTrue(!before.equals(after), origin + target[0] + " " + target[1]
            + " shows no change when focused (outline, shadow, border or background, own or two ancestors)");
      }
    }
  }

  @Test
  void theBulkReviewDialogTakesFocusAndReturnsItToTheButtonThatOpenedItInBothClients() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      page.navigate(origin + "/files");
      page.waitForFunction("() => isAuthenticated && !!currentStorage && !refreshInProgress");
      page.evaluate("() => { if (typeof defaultLibraryView !== 'undefined') defaultLibraryView = false;"
          + " activeLibraryView = 'all'; renderFiles(); }");
      page.locator("#select-all").check();
      page.locator("#bulk-approve-button").focus();
      page.keyboard().press("Enter");
      assertThat(page.locator("#bulk-review-dialog")).isVisible();
      assertTrue((Boolean) page.evaluate(
          "() => document.getElementById('bulk-review-dialog').contains(document.activeElement)"),
          origin + " focus must move into the open dialog");
      page.keyboard().press("Escape");
      assertThat(page.locator("#bulk-review-dialog")).isHidden();
      assertEquals("bulk-approve-button", page.evaluate("() => document.activeElement.id"),
          origin + " focus must return to the button that opened the dialog");
    }
  }

  /** On a phone-sized screen every control is at least 44 px high (and wide, except text fields that fill the row). */
  @Test
  void controlsOnEveryPageAreAtLeast44PixelsOnAPhoneInBothClients() {
    StringBuilder report = new StringBuilder();
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      for (String path : List.of("/assistant", "/files", "/ops", "/how-it-works")) {
        page.setViewportSize(375, 812);
        page.navigate(origin + path);
        page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
        String small = String.valueOf(page.evaluate(SMALL_TARGETS));
        if (!small.equals("[]")) report.append("\n").append(origin.equals(baseUrl) ? "classic" : "next").append(path)
            .append(": ").append(small.replace(", ", "\n    "));
      }
    }
    assertEquals("", report.toString());
  }

  /** Text on the four pages in both clients meets WCAG AA (4.5:1, or 3:1 for large text). */
  @Test
  void textOnEveryPageMeetsAaContrastInBothClients() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      for (String path : List.of("/assistant", "/files", "/ops", "/how-it-works")) {
        page.setViewportSize(1280, 812);
        page.navigate(origin + path);
        page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
        assertEquals("[]", String.valueOf(page.evaluate(CONTRAST)), origin + path);
      }
    }
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "RAG_A11Y_AUDIT", matches = "1")
  void printContrastFindings() {
    for (String origin : List.of(baseUrl, nextBaseUrl)) {
      for (String path : List.of("/assistant", "/files", "/ops", "/how-it-works")) {
        page.setViewportSize(1280, 812);
        page.navigate(origin + path);
        page.waitForLoadState();
        page.waitForTimeout(500);
        System.out.println("A11Y | " + origin + path + " contrast " + page.evaluate(CONTRAST));
      }
    }
  }
}
