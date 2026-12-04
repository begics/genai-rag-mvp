package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
