package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Standalone GUI concept routes use live page workflows and remain responsive. */
@Tag("frontend")
class FrontendMockupsSmokeTest extends FrontendSmokeSupport {
  @Test
  void eachConceptLoadsItsLandingOnMobileAndDesktop() {
    List<String> runtimeViewRequests = new ArrayList<>();
    page.onRequest(request -> {
      String path = URI.create(request.url()).getPath();
      if (List.of("/index.html", "/files.html", "/ops.html").contains(path)) {
        runtimeViewRequests.add(path);
      }
    });
    List<String[]> concepts = List.of(
        new String[] {"answer-notebook", "ask", "Answer Notebook"},
        new String[] {"search-library", "ask", "Search Library"},
        new String[] {"evidence-review-desk", "files", "Evidence Review Desk"});

    for (String[] concept : concepts) {
      page.setViewportSize(375, 812);
      page.navigate(nextBaseUrl + "/mockups/" + concept[0] + ".html");
      page.waitForFunction("() => window.__prototypeLoaded === true");

      assertThat(page.locator("body")).hasAttribute("data-concept", concept[0]);
      assertThat(page.locator(".prototype-brand small")).hasText(concept[2] + " concept");
      assertThat(page.locator(".live-data-note")).containsText("affect real data");
      assertThat(page.locator("#login-link")).hasAttribute("href", "/sign-in?returnTo=mockup-" + concept[0]);
      assertThat(page.locator(".prototype-nav a[aria-current=page]")).hasCount(1);
      assertThat(page.locator(".prototype-nav a[data-full-access]")).hasCount(2);
      assertThat(page.locator(".prototype-nav a[data-full-access]").first()).isVisible();
      assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));

      page.setViewportSize(1280, 900);
      assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));

      for (String view : List.of("ask", "files", "ops")) {
        page.setViewportSize(375, 812);
        page.navigate(nextBaseUrl + "/mockups/" + concept[0] + ".html?view=" + view);
        page.waitForFunction("() => window.__prototypeLoaded === true");
        assertThat(page.locator(".prototype-nav a[aria-current=page]")).hasAttribute("data-view", view);
        assertThat(page.locator("main")).hasCount(1);
        assertThat(page.locator("#prototype-content > main")).isVisible();
        String mainId = switch (view) {
          case "ask" -> "assistant-main";
          case "files" -> "files-main";
          case "ops" -> "ops-main";
          default -> throw new IllegalStateException("Unexpected view: " + view);
        };
        assertThat(page.locator("#prototype-content > main")).hasAttribute("id", mainId);
        switch (view) {
          case "ask" -> assertThat(page.locator("#workspace")).isVisible();
          case "files" -> assertThat(page.locator("#file-rows")).isVisible();
          case "ops" -> assertThat(page.locator("#ops-tiles")).isVisible();
          default -> throw new IllegalStateException("Unexpected view: " + view);
        }
        assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));
      }
    }
    assertEquals(List.of(), runtimeViewRequests, "Mockups must not fetch runtime view HTML");
  }

  @Test
  void searchLibraryBrowsesLiveDocumentsAndQueriesTheWorkspace() {
    page.addInitScript("window.__workspaceReadyIds = [];"
        + "window.addEventListener('rag:workspace-ready', event => "
        + "window.__workspaceReadyIds.push(event.detail.workspaceId));");
    page.route("**/api/documents/doc-1/content*", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("{\"documentId\":\"doc-1\",\"filename\":\"handbook.pdf\","
                + "\"text\":\"First indexed passage for preview.\",\"matchOffset\":0}")));
    page.setViewportSize(375, 812);
    page.navigate(nextBaseUrl + "/mockups/search-library.html");
    page.waitForFunction("() => window.__prototypeLoaded === true");

    assertThat(page.locator("#prototype-document-filter")).isVisible();
    assertThat(page.locator("#prototype-document-results")).containsText("handbook.pdf");
    assertTrue((Boolean) page.evaluate("() => window.__workspaceReadyIds.includes('"
        + WORKSPACE_ID + "')"), "The assistant must announce the selected workspace");
    page.locator("#prototype-document-results button").click();
    assertThat(page.locator("#prototype-document-preview")).containsText("First indexed passage for preview.");
    assertThat(page.locator("#prototype-document-results button")).hasAttribute("aria-pressed", "true");
    assertThat(page.locator(".prototype-query-scope")).containsText("whole workspace");

    page.locator("#question").fill("When is maintenance scheduled?");
    page.waitForResponse(response -> response.url().endsWith("/api/agent/query/stream")
            && response.request().method().equals("POST"),
        () -> page.locator("#ask-button").click());
    assertTrue(apiCalls.stream().anyMatch(call -> call.path().equals("/api/agent/query/stream")
        && call.body().contains("\"sources\":null") && !call.body().contains("\"source\":")));
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));
  }

  @Test
  void searchLibraryIgnoresPreviewResponsesFromPreviousFilesAndWorkspaces() {
    page.addInitScript("""
        (() => {
          const originalFetch = window.fetch.bind(window);
          window.__pendingPassages = [];
          window.fetch = (input, init = {}) => {
            const url = new URL(input, window.location.href);
            if (url.pathname === "/api/documents") {
              const workspaceId = new Headers(init.headers).get("X-Workspace-ID");
              const documents = workspaceId === "workspace-b"
                ? [{id: "doc-3", source: "workspace-b/third.pdf", chunks: 1}]
                : [
                    {id: "doc-1", source: "workspace-a/first.pdf", chunks: 1},
                    {id: "doc-2", source: "workspace-a/second.pdf", chunks: 1}
                  ];
              return Promise.resolve(new Response(JSON.stringify(documents), {
                status: 200, headers: {"Content-Type": "application/json"}
              }));
            }
            if (url.pathname.endsWith("/content")) {
              const id = url.pathname.split("/").at(-2);
              return new Promise((resolve, reject) => {
                window.__pendingPassages.push({id, resolve, reject});
              });
            }
            return originalFetch(input, init);
          };
        })();
        """);
    page.navigate(nextBaseUrl + "/mockups/search-library.html");
    page.waitForFunction("() => window.__prototypeLoaded === true");
    page.waitForFunction("() => document.querySelectorAll('.prototype-document-result').length === 2");

    page.locator(".prototype-document-result").nth(0).click();
    page.waitForFunction("() => window.__pendingPassages.length === 1");
    page.locator(".prototype-document-result").nth(1).click();
    page.waitForFunction("() => window.__pendingPassages.length === 2");

    page.evaluate("() => window.dispatchEvent(new CustomEvent('rag:workspace-ready', "
        + "{detail: {workspaceId: 'workspace-b'}}))");
    page.waitForFunction("() => document.querySelector('#prototype-document-count')?.textContent "
        + "=== '1 of 1 searchable files'");
    assertThat(page.locator("#prototype-document-preview"))
        .containsText("Select a document to preview its first indexed passage.");

    page.locator(".prototype-document-result").click();
    page.waitForFunction("() => window.__pendingPassages.length === 3");
    page.evaluate("""
        () => window.__pendingPassages.find(request => request.id === "doc-2").resolve(
          new Response(JSON.stringify({filename: "second.pdf", text: "Stale file passage."}), {
            status: 200, headers: {"Content-Type": "application/json"}
          }))
        """);
    page.waitForTimeout(25);
    assertThat(page.locator("#prototype-document-preview")).not().containsText("Stale file passage.");

    page.evaluate("""
        () => window.__pendingPassages.find(request => request.id === "doc-1").reject(
          new Error("Stale file failure."))
        """);
    page.waitForTimeout(25);
    assertThat(page.locator("#prototype-document-preview")).not().containsText("Stale file failure.");

    page.evaluate("""
        () => window.__pendingPassages.find(request => request.id === "doc-3").resolve(
          new Response(JSON.stringify({filename: "third.pdf", text: "Current workspace passage."}), {
            status: 200, headers: {"Content-Type": "application/json"}
          }))
        """);
    assertThat(page.locator("#prototype-document-preview")).containsText("Current workspace passage.");
    assertThat(page.locator("#prototype-document-preview")).not().containsText("second.pdf");
    page.locator(".prototype-document-result").click();
    assertThat(page.locator("#prototype-document-preview"))
        .containsText("Select a document to preview its first indexed passage.");
    assertEquals(3, ((Number) page.evaluate("() => window.__pendingPassages.length")).intValue());
  }

  @Test
  void searchLibraryShowsAnEmptyStateForAWorkspaceWithoutIndexedDocuments() {
    page.route("**/api/documents", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("[]")));
    page.navigate(nextBaseUrl + "/mockups/search-library.html");
    page.waitForFunction("() => window.__prototypeLoaded === true");

    assertThat(page.locator("#prototype-document-count")).hasText("0 of 0 searchable files");
    assertThat(page.locator("#prototype-document-results .prototype-search-empty"))
        .hasText("No indexed documents are available in this workspace.");
  }

  @Test
  void searchLibraryShowsAnErrorAndRetryForAnInvalidDocumentResponse() {
    page.route("**/api/documents", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("{}")));
    page.navigate(nextBaseUrl + "/mockups/search-library.html");
    page.waitForFunction("() => window.__prototypeLoaded === true");

    page.locator("#prototype-document-filter").fill("handbook");
    assertThat(page.locator("#prototype-document-count")).containsText("Could not load documents");
    assertThat(page.locator("#prototype-document-results .prototype-search-error"))
        .containsText("The document list response was invalid.");
    assertThat(page.locator("#prototype-document-results button")).hasText("Retry");
  }

  @Test
  void conceptTabsRespectFullAccessAndOperationsLoadsThroughTheConceptRoute() {
    page.route("**/api/me", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("{\"subject\":\"reader\",\"authorities\":[\"ROLE_USER\"]}")));
    page.navigate(nextBaseUrl + "/mockups/answer-notebook.html?view=ops");

    assertThat(page.locator("#prototype-status")).containsText("only available");
    assertThat(page.locator(".prototype-nav a[data-view=files]")).isHidden();
    assertThat(page.locator(".prototype-nav a[data-view=ops]")).isHidden();
  }
}