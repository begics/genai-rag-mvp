package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Route;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("frontend")
class RagUsageHeadersBrowserTest {
  @Test
  void profilesDraftAndCachedStreamsWithoutInventingTokenLatency() throws Exception {
    try (Playwright playwright = Playwright.create();
         Browser browser = playwright.chromium().launch(new com.microsoft.playwright.BrowserType.LaunchOptions()
             .setHeadless(true))) {
      Page page = browser.newPage();
      page.setContent("<html></html>");
      page.evaluate("""
          () => {
          window.fetch = async (path, options) => {
            if (path === "/api/csrf") return new Response('{"token":"csrf-test"}');
            window.capturedHeaders = options.headers;
            return new Response(new ReadableStream({start(controller) {
              const encoder = new TextEncoder();
              if (window.includeDraft) controller.enqueue(
                encoder.encode('event: draft\\ndata: {"text":"unverified"}\\n\\n'));
              setTimeout(() => {
                controller.enqueue(encoder.encode('event: result\\ndata: {"answer":"verified"}\\n\\n'));
                controller.close();
              }, 10);
            }}));
          };
          }
          """);
      var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
      for (boolean draft : List.of(true, false)) {
        page.evaluate("draft => window.includeDraft = draft", draft);
        var response = mapper.readTree((String) page.evaluate(RagEvaluationSession.REQUEST_SCRIPT,
            Map.of("method", "POST", "path", "/api/query/stream", "workspaceId", "workspace",
                "usageRunId", "run", "usageSuite", "preprod-model-comparison",
                "payload", Map.of("question", "synthetic"), "profileStream", true)));
        assertEquals(200, response.path("status").asInt());
        assertEquals("verified", ModelComparisonEvaluation.streamResult(
            response.path("text").asText()).path("answer").asText());
        if (draft) {
          assertTrue(response.path("firstDraftMillis").isNumber());
          assertTrue(response.path("elapsedMillis").asDouble()
              >= response.path("firstDraftMillis").asDouble());
        } else {
          assertTrue(response.path("firstDraftMillis").isNull());
        }
        assertEquals(Map.of("X-Workspace-ID", "workspace", "X-Rag-Usage-Run", "run",
            "X-Rag-Usage-Suite", "preprod-model-comparison", "X-XSRF-TOKEN", "csrf-test",
            "Content-Type", "application/json"), page.evaluate("window.capturedHeaders"));
      }
    }
  }

  @Test
  void addsCorrelationOnlyToSameOriginApiCalls() {
    String runId = UUID.randomUUID().toString();
    String script = RagEvaluationSession.usageHeaderScript("http://app.test:80/", runId, "rag-live");
    try (Playwright playwright = Playwright.create();
         Browser browser = playwright.chromium().launch(new com.microsoft.playwright.BrowserType.LaunchOptions()
             .setHeadless(true))) {
      Page page = browser.newPage();
      page.route("**/*", route -> route.fulfill(new Route.FulfillOptions()
          .setStatus(200).setContentType("text/html").setBody("<html></html>")));
      page.navigate("http://app.test/");
      page.evaluate("""
          window.fetch = (input, init) => {
            const request = new Request(input, init);
            const headers = request.headers;
            return Promise.resolve({
              run: headers.get("X-Rag-Usage-Run"),
              suite: headers.get("X-Rag-Usage-Suite"),
              redirect: headers.has("X-Rag-Usage-Run") ? request.redirect : null
            });
          };
          """);
      page.evaluate(script);
      page.evaluate(script);

      Object result = page.evaluate("""
          async () => Promise.all([
            fetch(new Request("/api/first", {headers: {"X-Test": "existing"}})),
            fetch("/other"),
            fetch("https://auth.test/api/other"),
            fetch("https://github.com/api/other")
          ])
          """);
      assertEquals(List.of(
          Map.of("run", runId, "suite", "rag-live", "redirect", "error"),
          nullableResult(), nullableResult(), nullableResult()), result);

      page.navigate("https://github.com/");
      page.evaluate(script);
      assertEquals(false, page.evaluate("Boolean(window.__ragUsageHeadersInstalled)"));
    }
  }

  private static Map<String, Object> nullableResult() {
    var result = new java.util.HashMap<String, Object>();
    result.put("run", null);
    result.put("suite", null);
    result.put("redirect", null);
    return result;
  }
}
