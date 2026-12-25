package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Cross-page checks: security headers, installability, service worker and accessibility. */
@Tag("frontend")
class FrontendShellSmokeTest extends FrontendSmokeSupport {
  @Test
  void navigationStartsWithAsk() {
    for (String path : List.of("/", "/assistant", "/files", "/ops")) {
      page.navigate(baseUrl + path,
          new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.NETWORKIDLE));
      assertThat(page.locator("nav[aria-label='Primary navigation'] a").first()).hasText("Ask");
    }
  }

  @Test
  void redesignedShellUsesCompactAccessibleTabsAtMobileAndDesktopWidths() {
    for (String path : List.of("/assistant", "/files", "/ops")) {
      page.navigate(nextBaseUrl + path,
          new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.NETWORKIDLE));
      page.setViewportSize(375, 812);

      assertThat(page.locator("nav[aria-label='Primary navigation'] a[href='/assistant']")).hasText("Ask");
      assertThat(page.locator("nav[aria-label='Primary navigation'] a[href='/files']")).hasText("Library");
      assertThat(page.locator("nav[aria-label='Primary navigation'] a[href='/ops']")).hasText("Admin");
      assertThat(page.locator("nav[aria-label='Primary navigation'] a[href='" + path + "']"))
          .hasAttribute("aria-current", "page");
      assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"),
          "The redesigned shell must not scroll horizontally at 375px on " + path);
      page.setViewportSize(1280, 800);
      assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"),
          "The redesigned shell must not scroll horizontally at 1280px on " + path);
    }
  }

  @Test
  void rotatedCsrfTokenIsRefreshedAndTheStateChangingRequestReplayed() {
    for (String base : List.of(baseUrl)) {
      apiCalls.clear();
      page.navigate(base + "/assistant",
          new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.NETWORKIDLE));
      page.evaluate("() => RagApi.getCsrfToken()");
      activeCsrfToken = "rotated-" + base.hashCode();
      try {
        Object status = page.evaluate("""
            async () => (await RagApi.request('/api/indexing-jobs/s3', {
              method: 'POST', headers: {'X-Workspace-ID': 'w'}, body: '{}'})).status""");
        assertEquals(202, ((Number) status).intValue(), base);
        long posts = apiCalls.stream()
            .filter(c -> c.method().equals("POST") && c.path().equals("/api/indexing-jobs/s3")).count();
        assertEquals(2, posts, "first POST is rejected with 403, the replay succeeds");
      } finally {
        activeCsrfToken = CSRF_TOKEN;
        browserErrors.clear();
      }
    }
  }

  @Test
  void servesPagesWithTheNginxSecurityHeaders() {
    var response = page.navigate(baseUrl + "/assistant");

    assertEquals(200, response.status());
    assertTrue(response.headerValue("content-security-policy").contains("default-src 'self'"));
    assertEquals("nosniff", response.headerValue("x-content-type-options"));
    assertEquals("DENY", response.headerValue("x-frame-options"));
  }

  @Test
  void applicationPagesAreInstallable() throws IOException {
    for (String path : List.of("/", "/assistant", "/files")) {
      // Let each page finish its API calls so the next navigation does not abort them.
      page.navigate(baseUrl + path,
          new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.NETWORKIDLE));
      assertThat(page.locator("link[rel=manifest]")).hasAttribute("href", "/manifest.webmanifest");
    }
    var manifestResponse = page.request().get(baseUrl + "/manifest.webmanifest");
    assertEquals(200, manifestResponse.status());
    var manifest = new ObjectMapper().readTree(manifestResponse.body());
    assertEquals("RAG assistant - rag-begic.ai", manifest.get("name").asText());
    assertEquals("/", manifest.get("start_url").asText());
    assertEquals("/", manifest.get("scope").asText());
    assertEquals("standalone", manifest.get("display").asText());
    List<String> iconSizes = new java.util.ArrayList<>();
    for (var icon : manifest.get("icons")) {
      assertEquals(200, page.request().get(baseUrl + icon.get("src").asText()).status(), icon.toString());
      iconSizes.add(icon.get("sizes").asText() + " " + icon.get("purpose").asText());
    }
    assertTrue(iconSizes.containsAll(List.of("192x192 any", "512x512 any", "512x512 maskable")), iconSizes.toString());

  }

  @Test
  void serviceWorkerCacheVersionIsLeftForTheImageBuildToStamp() throws IOException {
    String source = Files.readString(publicDirectory.resolve("sw.js"));

    assertEquals(1, source.split("'__BUILD_ID__'", -1).length - 1,
        "the frontend Dockerfile replaces exactly one quoted __BUILD_ID__ placeholder");
  }

  @Test
  void serviceWorkerNeverStoresProtectedPagesOrApiResponses() {
    page.navigate(baseUrl + "/files");
    page.evaluate("""
        async () => {
          await navigator.serviceWorker.ready;
          if (!navigator.serviceWorker.controller) {
            await new Promise(resolve =>
                navigator.serviceWorker.addEventListener('controllerchange', resolve, { once: true }));
          }
        }""");
    page.reload();
    assertThat(page.locator("#file-list, main").first()).isVisible();
    @SuppressWarnings("unchecked")
    List<String> cached = (List<String>) page.evaluate("""
        async () => {
          const urls = [];
          for (const name of await caches.keys()) {
            for (const request of await (await caches.open(name)).keys()) {
              urls.push(new URL(request.url).pathname);
            }
          }
          return urls;
        }""");
    assertTrue(cached.containsAll(List.of("/offline.html", "/files.js", "/ops-metrics.css",
        "/how-map.js", "/how-map.css", "/how-it-works.css", "/api-client.js",
        "/files-library.js", "/assistant-answers.js", "/assistant-pipeline.js")), cached.toString());
    assertTrue(!cached.contains("/ops-guide.css"), cached.toString());
    assertTrue(cached.stream().noneMatch(path -> path.startsWith("/api/") || path.equals("/")
        || path.equals("/files") || path.equals("/index.html")), cached.toString());

    context.setOffline(true);
    try {
      page.navigate(baseUrl + "/files");
      assertThat(page.locator("h1")).hasText("You are offline");
      page.navigate(baseUrl + "/assistant");
      assertThat(page.locator("h1")).hasText("You are offline");
    } finally {
      context.setOffline(false);
    }
    // Offline API calls and resource loads fail by design; only the assertions above matter here.
    browserErrors.clear();
  }

  /** A deploy activates the new worker; it must offer a reload, not reload by itself mid-answer or mid-upload. */
  @Test
  void aNewWorkerOffersAReloadInsteadOfReloadingOpenPages() {
    page.navigate(baseUrl + "/files");
    page.evaluate("""
        async () => {
          await navigator.serviceWorker.ready;
          if (!navigator.serviceWorker.controller) {
            await new Promise(resolve =>
              navigator.serviceWorker.addEventListener('controllerchange', resolve, { once: true }));
          }
        }""");
    // Load again under the worker, so the page starts with a controller, as an open tab does during a deploy.
    page.reload(new Page.ReloadOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.NETWORKIDLE));
    page.evaluate("() => { window.__stillTheSamePage = true; }");

    page.evaluate("() => navigator.serviceWorker.dispatchEvent(new Event('controllerchange'))");

    assertThat(page.locator("#pwa-banner")).containsText("A new version of the app is available");
    page.waitForTimeout(300);
    assertTrue((Boolean) page.evaluate("() => window.__stillTheSamePage === true"));
    browserErrors.clear();
  }

  /**
   * Polls inside the page: waitForFunction takes the pending promise of an async predicate as true and returns at
   * once. The new worker deletes the old cache while it is still activating, so its state has to be checked too.
   */
  static void awaitNewWorkerWithoutTheLegacyCache(Page page) {
    page.evaluate("""
        async () => {
          const deadline = Date.now() + 20000;
          while (Date.now() < deadline) {
            const active = (await navigator.serviceWorker.getRegistration())?.active;
            if (active?.state === 'activated' && active === navigator.serviceWorker.controller
                && !(await caches.keys()).includes('rag-shell-legacy')) return;
            await new Promise(resolve => setTimeout(resolve, 50));
          }
          throw new Error('The new service worker did not replace the legacy one in time');
        }""");
  }

  @Test
  void newWorkerAutomaticallyRemovesLegacyCachedPages() {
    legacyWorker = true;
    page.navigate(baseUrl + "/files");
    page.evaluate("""
        async () => {
          await navigator.serviceWorker.ready;
          if (!navigator.serviceWorker.controller) {
            await new Promise(resolve =>
              navigator.serviceWorker.addEventListener('controllerchange', resolve, { once: true }));
          }
        }""");
    assertTrue((Boolean) page.evaluate("async () => (await caches.keys()).includes('rag-shell-legacy')"));
    legacyWorker = false;
    page.evaluate("async () => (await navigator.serviceWorker.getRegistration()).update()");
    awaitNewWorkerWithoutTheLegacyCache(page);
    page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
    context.setOffline(true);
    try {
      page.navigate(baseUrl + "/files");
      assertThat(page.locator("h1")).hasText("You are offline");
    } finally {
      context.setOffline(false);
    }
    browserErrors.clear();
  }

  @Test
  void everyPageShowsAuthorCredit() {
    for (String path : List.of("/", "/assistant", "/files", "/ops", "/offline.html")) {
      page.navigate(baseUrl + path,
          new Page.NavigateOptions().setWaitUntil(com.microsoft.playwright.options.WaitUntilState.NETWORKIDLE));
      assertThat(page.locator("body")).containsText("Slaven Begic");
      assertThat(page.locator("a[href='mailto:slaven@begic.ai']")).isVisible();
    }
  }

  @Test
  void everyPageMeetsTheBasicAccessibilityRules() {
    for (boolean anonymous : new boolean[] {false, true}) {
      signedIn = !anonymous;
      for (String path : List.of("/", "/files", "/ops", "/access-denied.html")) {
        page.navigate(baseUrl + path);
        page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);

        @SuppressWarnings("unchecked")
        List<String> violations = (List<String>) page.evaluate(ACCESSIBILITY_AUDIT);

        assertEquals(List.of(), violations,
            "Accessibility violations on " + path + (anonymous ? " (anonymous)" : " (signed in)"));
      }
    }
  }

  // Dependency-free subset of WCAG checks: document language and title, one main landmark, at least
  // one h1, no skipped heading levels, unique ids, image alternatives, and accessible names for
  // every visible form control, button, link, and disclosure summary.
  private static final String ACCESSIBILITY_AUDIT = """
      () => {
        const violations = [];
        const describe = el => el.tagName.toLowerCase() + (el.id ? '#' + el.id : '')
            + (el.className && typeof el.className === 'string' ? '.' + el.className.trim().split(/\\s+/).join('.') : '');
        const visible = el => el.checkVisibility({ visibilityProperty: true });
        const labelledBy = el => (el.getAttribute('aria-labelledby') || '').split(/\\s+/)
            .map(id => document.getElementById(id)).filter(Boolean)
            .map(ref => ref.textContent.trim()).join(' ');
        const text = el => [...el.childNodes].map(node => node.nodeType === Node.TEXT_NODE ? node.textContent
            : node.nodeType === Node.ELEMENT_NODE && node.getAttribute('aria-hidden') !== 'true'
              ? (node.tagName === 'IMG' ? node.getAttribute('alt') || '' : text(node)) : '').join('').trim();
        const name = el => (el.getAttribute('aria-label') || '').trim() || labelledBy(el)
            || [...(el.labels || [])].map(label => label.textContent.trim()).join(' ')
            || (el.getAttribute('title') || '').trim();

        if (!document.documentElement.lang) violations.push('html has no lang attribute');
        if (!document.title.trim()) violations.push('document has no title');
        if (document.querySelectorAll('main, [role=main]').length !== 1) violations.push('page needs exactly one main landmark');
        const headings = [...document.querySelectorAll('h1, h2, h3, h4, h5, h6')];
        if (!headings.some(h => h.tagName === 'H1')) violations.push('page has no h1');
        headings.reduce((previous, heading) => {
          const level = Number(heading.tagName[1]);
          if (level > previous + 1) violations.push('heading level skipped at ' + describe(heading));
          return level;
        }, 0);
        const ids = {};
        document.querySelectorAll('[id]').forEach(el => { ids[el.id] = (ids[el.id] || 0) + 1; });
        Object.entries(ids).filter(([, count]) => count > 1).forEach(([id]) => violations.push('duplicate id ' + id));
        document.querySelectorAll('img:not([alt])').forEach(img => violations.push('image without alt: ' + describe(img)));
        document.querySelectorAll('input:not([type=hidden]), select, textarea').forEach(control => {
          if (visible(control) && !name(control)) violations.push('form control without accessible name: ' + describe(control));
        });
        document.querySelectorAll('button, a[href], summary, [role=button]').forEach(control => {
          if (visible(control) && !name(control) && !text(control)) violations.push('control without accessible name: ' + describe(control));
        });
        return violations;
      }
      """;
}
