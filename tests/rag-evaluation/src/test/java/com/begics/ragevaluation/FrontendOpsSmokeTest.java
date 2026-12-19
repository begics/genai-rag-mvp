package com.begics.ragevaluation;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.microsoft.playwright.Page;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Operations page: metrics, diagnostics, incident notes and the debrief map. */
@Tag("frontend")
class FrontendOpsSmokeTest extends FrontendSmokeSupport {
  @Test
  void operationsShowsInterruptedRunsAfterRefresh() {
    page.route("**/api/ops/evaluations", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("""
                [{"id":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaab","dataset":"all","mode":"ALL",
                  "status":"FAILED","errorType":"InterruptedRun","totalCases":3,"completedCases":1,
                  "events":[{"message":"Worker heartbeat expired."}]},
                 {"id":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaac","dataset":"example","status":"COMPLETED",
                  "totalCases":2,"completedCases":2,"report":{"source_retrieval":{"cases":2,"hits":1,"mrr":0.25}}}]
                """)));
    page.route("**/api/ops/evaluations/datasets", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json").setBody("[]")));
    page.navigate(baseUrl + "/ops");
    assertThat(page.locator("#evaluation-runs")).containsText("FAILED");
    // Reloading while the page's other first requests (such as the budget) are in flight would abort them.
    page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
    page.reload();
    assertThat(page.locator("#evaluation-runs")).containsText("FAILED");
    assertThat(page.locator("#evaluation-runs")).containsText("expected source 1/2, MRR 0.250");
    page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
  }

  @Test
  void operationsStartsRegisteredReusableEvaluationRun() {
    AtomicInteger starts = new AtomicInteger();
    page.route("**/api/ops/evaluations", route -> {
      if (route.request().method().equals("POST")) {
        starts.incrementAndGet();
        assertEquals(WORKSPACE_ID, route.request().headers().get("x-workspace-id"));
        assertTrue(route.request().postData().contains("\"dataset\":\"all\""));
        assertTrue(route.request().postData().contains("\"paidRunConfirmed\":true"));
        route.fulfill(new com.microsoft.playwright.Route.FulfillOptions().setStatus(202)
            .setContentType("application/json").setBody("""
                {"id":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaab","dataset":"all","mode":"ALL",
                 "status":"QUEUED","totalCases":515,"completedCases":0,"events":[]}
                """));
      } else {
        route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
            .setContentType("application/json").setBody("[]"));
      }
    });
    page.route("**/api/ops/evaluations/datasets", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("[{\"id\":\"all\",\"description\":\"All datasets\",\"mode\":\"ALL\","
                + "\"documentCount\":34,\"questionCount\":515,\"available\":true}]")));
    page.navigate(baseUrl + "/ops");
    page.locator("#evaluation-dataset").selectOption("all");
    page.locator("#evaluation-paid-confirmed").check();
    page.waitForResponse(response -> response.url().endsWith("/api/ops/evaluations")
            && response.request().method().equals("POST"),
        () -> page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
            new Page.GetByRoleOptions().setName("Run dataset or all")).click());
    assertEquals(1, starts.get());
    assertThat(page.locator("#evaluation-status")).containsText("queued");
  }

  @Test
  void operationsKeepsTheChosenDatasetWhenTheCatalogIsRefreshed() {
    AtomicInteger datasetAvailable = new AtomicInteger(1);
    page.route("**/api/ops/evaluations", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json").setBody("[]")));
    page.route("**/api/ops/evaluations/datasets", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("[{\"id\":\"a\",\"description\":\"Dataset A\",\"mode\":\"GOLDEN\",\"available\":true},"
                + "{\"id\":\"b\",\"description\":\"Dataset B\",\"mode\":\"GOLDEN\",\"available\":"
                + (datasetAvailable.get() == 1) + "}]")));
    page.navigate(baseUrl + "/ops");
    assertThat(page.locator("#evaluation-dataset")).hasValue("a");
    page.locator("#evaluation-dataset").selectOption("b");
    page.evaluate("() => window.dispatchEvent(new Event('ops-workspaces-ready'))");
    page.waitForTimeout(300);
    assertThat(page.locator("#evaluation-dataset")).hasValue("b");

    datasetAvailable.set(0);
    page.evaluate("() => window.dispatchEvent(new Event('ops-workspaces-ready'))");
    assertThat(page.locator("#evaluation-status")).containsText("no longer available");
    assertThat(page.locator("#evaluation-dataset")).hasValue("");
  }

  @Test
  void operationsStartsAndDisplaysRagasJobsWithWorkspaceAndCsrf() {
    AtomicInteger starts = new AtomicInteger();
    page.route("**/api/ops/ragas/jobs", route -> {
      if (route.request().method().equals("POST")) {
        starts.incrementAndGet();
        assertEquals(WORKSPACE_ID, route.request().headers().get("x-workspace-id"));
        assertEquals(CSRF_TOKEN, route.request().headers().get("x-xsrf-token"));
        assertTrue(route.request().postData().contains("\"dataset\":\"all-fixtures\""));
        route.fulfill(new com.microsoft.playwright.Route.FulfillOptions().setStatus(202)
            .setContentType("application/json").setBody("""
                {"id":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa","workspaceId":"11111111-2222-3333-4444-555555555555",
                 "dataset":"all-fixtures","status":"COMPLETED","recordCount":1,"events":[
                  {"at":"2026-01-01T00:00:00Z","message":"Infomaniak RAGAS evaluation completed."}],
                 "report":{"evaluator_model":"judge-model","mean_scores":{"faithfulness":1.0,"context_recall":1.0,
                  "context_precision":1.0,"factual_correctness":0.9}}}
                """));
      } else {
        route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
            .setContentType("application/json").setBody("""
                [{"id":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa","dataset":"all-fixtures",
                  "status":"COMPLETED","recordCount":1,"events":[],
                  "report":{"evaluator_model":"judge-model","mean_scores":{"faithfulness":1.0}}}]
                """));
      }
    });
    page.navigate(baseUrl + "/ops");
    page.locator("#ragas-dataset").fill("all-fixtures");
    page.locator("#ragas-file").setInputFiles(new com.microsoft.playwright.options.FilePayload(
        "records.json", "application/json", """
            [{"user_input":"Question?","response":"Answer.","retrieved_contexts":["Evidence."],
              "reference":"Reference."}]
            """.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    page.waitForResponse(response -> response.url().endsWith("/api/ops/ragas/jobs")
            && response.request().method().equals("POST"),
        () -> page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
            new Page.GetByRoleOptions().setName("Start evaluation")).click());

    assertThat(page.locator("#ragas-jobs")).containsText("all-fixtures · COMPLETED · 1 records");
    assertThat(page.locator("#ragas-jobs")).containsText("judge-model");
    assertEquals(1, starts.get());
  }

  @Test
  void incidentNotesUseWorkspaceAndCsrfAndShowRecordedStage() {
    page.route("**/api/ops/signals?*", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("[{\"type\":\"FEEDBACK\",\"id\":1,\"createdAt\":\"2026-01-01T00:00:00Z\","
                + "\"description\":\"Wrong answer\",\"diagnosticId\":null,\"failureMode\":null}]")));
    page.route("**/api/ops/incidents", route -> {
      if (route.request().method().equals("POST")) {
        assertEquals(WORKSPACE_ID, route.request().headers().get("x-workspace-id"));
        assertEquals(CSRF_TOKEN, route.request().headers().get("x-xsrf-token"));
        assertTrue(route.request().postData().contains("\"signalType\":\"FEEDBACK\""));
        route.fulfill(new com.microsoft.playwright.Route.FulfillOptions().setStatus(201)
            .setContentType("application/json").setBody("{\"id\":\"aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa\"}"));
      } else {
        route.fulfill(new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("[{\"id\":\"aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa\",\"signalType\":null,\"signalId\":null,"
                + "\"stage\":\"check\",\"symptom\":\"Investigate\",\"cause\":\"\",\"action\":\"\","
                + "\"verification\":\"\",\"followUp\":\"\",\"status\":\"OPEN\",\"updatedAt\":\"2026-01-01T00:00:00Z\"}]"));
      }

    });
    page.navigate(baseUrl + "/ops");
    assertThat(page.locator("#incident-debrief")).containsText("check: 1 open");
    assertThat(page.locator("#incident-debrief")).containsText("withheld claims");
    assertThat(page.locator("#incident-map [data-step=check] .how-map-marker")).hasText("1");
    page.getByText("Create note").click();
    assertThat(page.locator("[name=symptom]")).hasValue("Wrong answer");
    assertThat(page.locator("#incident-guidance")).containsText("do not assume the cause");
    page.locator("#incident-form [name=stage]").selectOption("search");
    assertThat(page.locator("#incident-guidance")).containsText("approved and searchable");
    page.getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
        new Page.GetByRoleOptions().setName("Save note")).click();
    assertThat(page.locator("#incident-form")).isHidden();
  }

  @Test
  void incidentWorkspaceSwitchDiscardsLateResponses() {
    String other = "22222222-2222-3333-4444-555555555555";
    page.route("**/api/workspaces", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("[{\"id\":\"" + WORKSPACE_ID + "\",\"name\":\"First\"},"
                + "{\"id\":\"" + other + "\",\"name\":\"Second\"}]")));
    page.route("**/api/ops/incidents", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody(route.request().headers().get("x-workspace-id").equals(other) ? "[]" :
                "[{\"id\":\"aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa\",\"stage\":\"unknown\","
                    + "\"symptom\":\"first workspace private note\",\"status\":\"OPEN\","
                    + "\"updatedAt\":\"2026-01-01T00:00:00Z\"}]")));
    page.addInitScript("""
        (() => {
          const fetchOriginal = window.fetch;
          window.fetch = async (url, options) => {
            const result = await fetchOriginal(url, options);
            if (url === '/api/ops/incidents' &&
                options?.headers?.['X-Workspace-ID'] === '11111111-2222-3333-4444-555555555555') {
              await new Promise(resolve => setTimeout(resolve, 600));
            }
            return result;
          };
        })();
        """);
    page.navigate(baseUrl + "/ops");
    page.locator("#ops-workspace").selectOption(other);
    assertThat(page.locator("#incident-list")).hasText("No incident notes yet.");
    page.waitForTimeout(800);
    assertThat(page.locator("#incident-list")).hasText("No incident notes yet.");
  }

  @Test
  void debriefMapsOnlyUnambiguousRecordedFileStages() {
    page.setViewportSize(1280, 800);
    page.route("**/api/indexing-jobs", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("[{\"source\":\"safe.txt\",\"status\":\"FAILED\",\"stage\":\"EMBEDDING\"},"
                + "{\"source\":\"other.txt\",\"status\":\"FAILED\",\"stage\":\"READING\"}]")));
    page.navigate(baseUrl + "/ops");
    assertThat(page.locator("#incident-debrief")).containsText("embed: 0 open note(s), 1 file outcome(s)");
    assertThat(page.locator("#incident-debrief")).containsText("Unknown stage: 0 open note(s), 1 file outcome(s)");
    assertThat(page.locator("#incident-map [data-step=embed] .how-map-marker")).hasText("1");
    assertThat(page.locator("#incident-map [data-step=scan] .how-map-marker.is-empty"))
        .hasAttribute("aria-label", "No linked item in current results");
    assertThat(page.locator("#incident-map [data-step=embed] .how-map-marker.is-empty")).hasCount(0);
    assertTrue((Boolean) page.evaluate("""
        () => document.querySelector('#incident-debrief').getBoundingClientRect().left
          >= document.querySelector('#incident-map').getBoundingClientRect().right
        """));
    page.setViewportSize(390, 844);
    assertTrue((Boolean) page.evaluate("""
        () => document.querySelector('#incident-debrief').getBoundingClientRect().top
          >= document.querySelector('#incident-map').getBoundingClientRect().bottom
          && document.documentElement.scrollWidth <= window.innerWidth
        """));
  }

  @Test
  void failedQueryShowsObservedStageWithoutClaimingCause() {
    page.route("**/api/ops/signals?*", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("[{\"type\":\"QUERY_FAILURE\",\"id\":1,\"createdAt\":\"2026-01-01T00:00:00Z\","
                + "\"description\":\"Query execution failed\",\"failureStage\":\"rerank\","
                + "\"failureStageDurationMs\":12}]")));
    page.navigate(baseUrl + "/ops");
    assertThat(page.locator("#incident-signals")).containsText("Failed during rerank (12 ms); cause not established");
    page.getByText("Create note").click();
    assertThat(page.locator("#incident-form [name=stage]")).hasValue("unknown");
  }

  @Test
  void debriefEmptyMarkersAppearOnlyAfterSuccessfulLoad() {
    page.navigate(baseUrl + "/ops");
    assertThat(page.locator("#incident-debrief")).containsText("No open incident notes.");
    assertThat(page.locator("#incident-map .how-map-marker.is-empty")).hasCount(15);
    assertThat(page.getByRole(com.microsoft.playwright.options.AriaRole.IMG,
        new Page.GetByRoleOptions().setName("No linked item in current results"))).hasCount(15);

    page.route("**/api/ops/incidents", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setStatus(503)));
    page.locator("#incident-retry").click();
    assertThat(page.locator("#incident-status")).containsText("Incident records could not be loaded");
    assertThat(page.locator("#incident-map .how-map-marker")).hasCount(0);
    browserErrors.removeIf(error -> error.equals("HTTP 503: " + baseUrl + "/api/ops/incidents")
        || error.equals("console error: Failed to load resource: the server responded with a status of 503 (Service Unavailable)"));
  }

  @Test
  void opsDiagnosticShowsRecordedDurationsWithoutInventingOtherStages() {
    page.route("**/api/ops/signals?*", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("[{\"type\":\"QUERY_FAILURE\",\"id\":1,\"createdAt\":\"2026-01-01T00:00:00Z\","
                + "\"description\":\"Query execution failed\",\"diagnosticId\":\"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\"}]")));
    page.route("**/api/query-diagnostics/*", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("{\"verification\":\"REJECTED\",\"answerDurationMs\":123,\"groundingDurationMs\":45,"
                + "\"searchDurationMs\":56,\"rerankDurationMs\":7,"
                + "\"plannerDurationMs\":88,\"plannerModelId\":\"planner-test\"}")));
    page.navigate(baseUrl + "/ops");
    page.locator("#incident-signals summary").click();
    assertThat(page.locator("#incident-signals [data-step=answer]")).containsText("123 ms");
    assertThat(page.locator("#incident-signals [data-step=check]")).containsText("45 ms");
    assertThat(page.locator("#incident-signals [data-step=search]")).containsText("56 ms");
    assertThat(page.locator("#incident-signals [data-step=rerank]")).containsText("7 ms");
    assertThat(page.locator("#incident-signals [data-step=plan]")).containsText("88 ms");
    assertThat(page.locator("#incident-signals")).containsText("Planner model: planner-test");
    assertThat(page.locator("#incident-signals [data-step=search]")).not().hasClass(
        java.util.regex.Pattern.compile(".*is-skipped.*"));
  }

  @Test
  void operationsShowsWorkspaceFeedbackCostAndHonestStates() {
    page.setViewportSize(375, 812);
    page.navigate(baseUrl + "/ops");
    assertThat(page.locator("#ops-feedback")).hasText("75.0%");
    assertThat(page.locator("#ops-feedback-note")).hasText("3 helpful of 4 ratings.");
    assertThat(page.locator("#ops-cost")).hasText("CHF 0.00025");
    assertThat(page.locator("#ops-cost-note")).containsText("3 fully priced of 4 queries");
    assertThat(page.locator("#ops-cost-note")).containsText("1 calls without a known price, so the true cost is higher");
    assertThat(page.locator("#ops-speed")).hasText("0.20 s");
    assertThat(page.locator("#ops-answered")).hasText("75.0%");
    assertThat(page.locator("#ops-quality")).hasText("3.00 / 4");
    assertThat(page.locator("#ops-quality-note")).containsText("2 samples; relevance 3.00, groundedness 2.50, citations 3.50 / 4. Judge tokens 120.");
    assertThat(page.locator("#ops-feedback")).not().hasClass(java.util.regex.Pattern.compile(".*not-measured.*"));
    assertThat(page.locator("#ops-retrieval")).containsText("Maximum results: 5; candidates: 20");
    assertThat(page.locator("#ops-prompts")).containsText("v1 · ACTIVE");
    assertThat(page.locator("#ops-events")).containsText("RETRIEVAL_TUNED");
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));
    assertTrue(apiCalls.stream().anyMatch(call -> call.path().equals("/api/ops/metrics")
        && WORKSPACE_ID.equals(call.headers().get("x-workspace-id"))));
  }

  /** A refused request shows the server's reason and error reference, not only "Request failed (400)". */
  @Test
  void operationsShowsTheServersReasonWhenARequestIsRefusedInBothClients() {
    String problem = "{\"status\":400,\"code\":\"BAD_REQUEST\",\"detail\":\"%s\",\"errorId\":\"ref-123\"}";
    page.route("**/api/ops/metrics?*", route -> route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
        .setStatus(400).setContentType("application/problem+json")
        .setBody(problem.formatted("Period must be between 1 and 90 days"))));
    page.route("**/api/ops/incidents", route -> route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
        .setStatus(400).setContentType("application/problem+json")
        .setBody(problem.formatted("Incident notes are not available for this workspace"))));
    for (String origin : java.util.List.of(baseUrl)) {
      page.navigate(origin + "/ops");
      assertThat(page.locator("#ops-status")).containsText("Period must be between 1 and 90 days");
      assertThat(page.locator("#ops-status")).containsText("Error reference: ref-123");
      assertThat(page.locator("#incident-status")).containsText("Incident notes are not available for this workspace");
    }
    browserErrors.clear(); // the refused requests are expected HTTP 400s
  }

  @Test
  void operationsShowsSignInInsteadOfMetricsWhenAnonymous() {
    signedIn = false;
    page.navigate(baseUrl + "/ops");
    assertThat(page.locator("#ops-status")).containsText("Sign in");
    assertThat(page.locator("#ops-login")).isVisible();
    assertThat(page.locator("#ops-tiles")).isHidden();
  }

  @Test
  void operationsShowsNotMeasuredWhenThereAreNoAttempts() {
    page.route("**/api/ops/metrics?*", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("""
                {"from":"2026-01-01T00:00:00Z","until":"2026-01-08T00:00:00Z",
                 "feedback":{"helpfulPercent":null,"helpful":0,"sampleSize":0},
                 "cost":{"medianChf":null,"meanChf":null,"knownTotalChf":0,"pricedQueries":0,"sampleSize":0,"calls":0,"unpricedCalls":0},
                 "speed":{"medianMs":null,"p95Ms":null,"sampleSize":0},
                 "answered":{"completedPercent":null,"completed":0,"sampleSize":0}}
                """)));
    page.navigate(baseUrl + "/ops");
    assertThat(page.locator("#ops-feedback")).hasText("Not measured");
    assertThat(page.locator("#ops-speed")).hasText("Not measured");
    assertThat(page.locator("#ops-answered")).hasText("Not measured");
    assertThat(page.locator("#ops-quality")).hasText("Not measured");
    assertThat(page.locator("#ops-tiles .not-measured")).hasCount(5);
    assertEquals("tabular-nums", page.locator("#ops-feedback").evaluate(
        "node => getComputedStyle(node).fontVariantNumeric"));
    assertThat(page.locator("#ops-answered-note")).hasText("0 completed of 0 recorded attempts.");
    assertThat(page.locator("#ops-cost")).hasText("Not measured");
    assertThat(page.locator("#ops-cost-note")).hasText("No queries with recorded provider calls yet.");
  }

  @Test
  void nextOperationsLeadsWithGuideAndRefreshesOverallReadiness() {
    AtomicInteger checks = new AtomicInteger();
    page.route("**/api/ops/readiness", route -> {
      String state = switch (checks.incrementAndGet()) {
        case 1 -> "HEALTHY";
        case 2 -> "DEGRADED";
        default -> "UNAVAILABLE";
      };
      route.fulfill(new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
          .setBody("{\"state\":\"" + state + "\",\"checkedAt\":\"2026-12-07T20:00:00Z\"}"));
    });
    page.addInitScript("""
        (() => {
          const original = window.setInterval.bind(window);
          window.setInterval = (callback, delay, ...args) => {
            if (delay === 15000) window.__opsReadinessPoll = callback;
            return original(callback, delay, ...args);
          };
        })();
        """);
    page.setViewportSize(375, 812);
    page.navigate(nextBaseUrl + "/ops");

    assertThat(page.locator("#ops-overview")).containsText("How RAG works");
    assertThat(page.locator("#ops-readiness-state")).hasText("Healthy");
    assertThat(page.locator("#ops-readiness-checked-at")).containsText("Last checked");
    assertThat(page.locator("#ops-readiness-copy")).containsText("does not test every provider");
    assertThat(page.locator("#ops-answered")).hasText("75.0%");
    assertThat(page.locator("#ops-quality")).hasText("3.00 / 4");
    assertThat(page.locator("#incident-title")).hasText("Incident workflow");
    assertThat(page.locator("#ops-changes-title")).hasText("Changes and current settings");
    assertThat(page.locator("#ops-workspace")).isEnabled();
    assertThat(page.locator("#ops-tiles")).isVisible();
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));
    assertTrue((Boolean) page.evaluate("""
        () => {
          const guide = document.querySelector('#ops-overview').getBoundingClientRect();
          const readiness = document.querySelector('#ops-readiness').getBoundingClientRect();
          const metrics = document.querySelector('#ops-tiles').getBoundingClientRect();
          return guide.top < readiness.top && readiness.top < metrics.top;
        }
        """));

    page.waitForResponse(response -> response.url().endsWith("/api/ops/readiness"),
        () -> page.evaluate("() => window.__opsReadinessPoll()"));
    assertEquals(2, checks.get());
    assertThat(page.locator("#ops-readiness-state")).hasText("Degraded");
    page.waitForResponse(response -> response.url().endsWith("/api/ops/readiness"),
        () -> page.evaluate("() => window.__opsReadinessPoll()"));
    assertEquals(3, checks.get());
    assertThat(page.locator("#ops-readiness-state")).hasText("Unavailable");

    page.setViewportSize(1280, 900);
    assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= innerWidth"));
    assertTrue((Boolean) page.evaluate("""
        () => getComputedStyle(document.querySelector('#ops-tiles')).gridTemplateColumns.split(' ').length >= 3
        """));
  }

  @Test
  void nextOperationsShowsUnknownForFailedOrMalformedReadiness() {
    AtomicInteger checks = new AtomicInteger();
    page.route("**/api/ops/readiness", route -> {
      if (checks.incrementAndGet() == 1) {
        route.fulfill(new com.microsoft.playwright.Route.FulfillOptions().setStatus(503));
      } else {
        route.fulfill(new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("{\"state\":\"HEALTHY\",\"checkedAt\":\"not-a-time\"}"));
      }
    });
    page.addInitScript("""
        (() => {
          const original = window.setInterval.bind(window);
          window.setInterval = (callback, delay, ...args) => {
            if (delay === 15000) window.__opsReadinessPoll = callback;
            return original(callback, delay, ...args);
          };
        })();
        """);
    page.waitForResponse(response -> response.url().endsWith("/api/ops/readiness"),
        () -> page.navigate(nextBaseUrl + "/ops"));

    assertThat(page.locator("#ops-readiness-state")).hasText("Unknown");
    assertThat(page.locator("#ops-readiness-checked-at")).containsText("not available");
    page.waitForResponse(response -> response.url().endsWith("/api/ops/readiness"),
        () -> page.evaluate("() => window.__opsReadinessPoll()"));
    assertThat(page.locator("#ops-readiness-state")).hasText("Unknown");
    assertThat(page.locator("#ops-readiness-checked-at")).containsText("not available");
    assertEquals(2, checks.get());
    browserErrors.removeIf(error -> error.contains(
            "Failed to load resource: the server responded with a status of 503 (Service Unavailable)")
        || error.matches("HTTP 503: https?://[^ ]+/api/ops/readiness"));
  }

  @Test
  void operationsDistinguishesRecordedTuningInputFromUnknownHistory() {
    page.route("**/api/self-improvement/events?*", route -> route.fulfill(
        new com.microsoft.playwright.Route.FulfillOptions().setContentType("application/json")
            .setBody("""
                [{"eventType":"RETRIEVAL_TUNED","detail":"{\\"from\\":{\\"maxResults\\":5,\\"candidateResults\\":20},\\"to\\":{\\"maxResults\\":6,\\"candidateResults\\":24}}","createdAt":"2026-01-01T00:00:00Z"},
                 {"eventType":"RETRIEVAL_TUNED","detail":"not-json","createdAt":"2026-01-02T00:00:00Z"},
                 {"eventType":"RETRIEVAL_CONFIG_SET","detail":"{\\"maxResults\\":8}","createdAt":"2026-01-03T00:00:00Z"},
                 {"eventType":"RETRIEVAL_CONFIG_SET","detail":"{\\"atomic\\":true,\\"from\\":{\\"maxResults\\":6,\\"candidateResults\\":24},\\"to\\":{\\"maxResults\\":7,\\"candidateResults\\":30}}","createdAt":"2026-01-04T00:00:00Z"},
                 {"eventType":"PROMPT_PROMOTED","detail":"{\\"version\\":\\"v2\\"}","createdAt":"2026-01-05T00:00:00Z"},
                 {"eventType":"PROMPT_PROMOTED","detail":"{\\"atomic\\":true,\\"from\\":\\"v2\\",\\"to\\":\\"v3\\"}","createdAt":"2026-01-06T00:00:00Z"}]
                """)));
    page.navigate(baseUrl + "/ops");
    assertThat(page.locator("#ops-events")).containsText(
        "Tuning input: maximum results 5, candidates 20. Proposed: maximum results 6, candidates 24.");
    assertThat(page.locator("#ops-events")).containsText("Recorded values may not reflect concurrent changes.");
    assertThat(page.locator("#ops-events")).containsText("Recorded details could not be parsed: not-json");
    assertThat(page.locator("#ops-events")).containsText("Previous value not recorded. Recorded new value:");
    assertThat(page.locator("#ops-events")).containsText(
        "Old: maximum results 6, candidates 24. New: maximum results 7, candidates 30.");
    assertThat(page.locator("#ops-events")).containsText("Old: v2. New: v3.");
  }
}
