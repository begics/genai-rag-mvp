package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Route;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Assertions;

final class RagEvaluationSession implements AutoCloseable {
  private static final java.util.Set<String> ALLOWED_EVALUATION_ENV_FILES =
      java.util.Set.of(".env.dev_test_2", ".env.integration_test");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Pattern UUID_PATTERN = Pattern.compile(
      "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$",
      Pattern.CASE_INSENSITIVE);
  private static final String RUN_ID =
      System.getenv().getOrDefault("RAG_USAGE_RUN_ID", UUID.randomUUID().toString());
  static final String REQUEST_SCRIPT = """
      async request => {
        const signal = request.timeoutMillis ? AbortSignal.timeout(request.timeoutMillis) : undefined;
        const headers = request.workspaceId ? {"X-Workspace-ID": request.workspaceId} : {};
    if (request.usageRunId) headers["X-Rag-Usage-Run"] = request.usageRunId;
    if (request.usageSuite) headers["X-Rag-Usage-Suite"] = request.usageSuite;
    if (request.method !== "GET") {
      const csrfResponse = await fetch("/api/csrf", {signal});
          if (!csrfResponse.ok) return JSON.stringify({status: csrfResponse.status});
          headers["X-XSRF-TOKEN"] = (await csrfResponse.json()).token;
        }

        let body;
        if (request.file) {
          body = new FormData();
          const bytes = Uint8Array.from(atob(request.file.base64), value => value.charCodeAt(0));
          body.append("file", new Blob([bytes], {type: request.file.contentType}), request.file.filename);
        } else if (request.payload !== undefined) {
          headers["Content-Type"] = "application/json";
          body = JSON.stringify(request.payload);
        }
        const started = performance.now();
        const response = await fetch(request.path, {method: request.method, headers, body, signal});
        if (request.profileStream && response.ok) {
          const reader = response.body.getReader();
          const decoder = new TextDecoder();
          let text = "";
          let firstDraftMillis = null;
          try {
            while (true) {
              const chunk = await reader.read();
              if (chunk.done) break;
              text += decoder.decode(chunk.value, {stream: true});
              if (firstDraftMillis === null && text.includes("event: draft")) {
                firstDraftMillis = performance.now() - started;
              }
            }
            text += decoder.decode();
          } finally {
            reader.releaseLock();
          }
          return JSON.stringify({status: response.status, text, firstDraftMillis,
            elapsedMillis: performance.now() - started});
        }
        return JSON.stringify({
          status: response.status,
          text: await response.text(),
          retryAfter: response.headers.get("Retry-After"),
          ablationArm: response.headers.get("X-Rag-Evaluation-Ablation-Arm"),
          wwwAuthenticate: response.headers.get("WWW-Authenticate")
        });
      }
      """;

  private final Path repositoryRoot;
  private final Map<String, String> settings;
  private final Playwright playwright;
  private final Browser browser;
  private final BrowserContext context;
  private final Page page;
  private final String usageRunId;
  private final String usageSuite;
  private String loginDiagnostics = "not captured";
  // Stays false until login confirms the admin role; the server rejects usage headers from anyone else.
  private boolean reportUsage;
  private final List<String> uploadedKeys = new ArrayList<>();
  private final List<String> createdJobs = new ArrayList<>();
  private String workspaceId;
  private boolean closed;

  static RagEvaluationSession open() {
    return openAs("KEYCLOAK_ADMIN_USERNAME", "KEYCLOAK_ADMIN_PASSWORD");
  }

  /** Signs in with the account whose username and password are stored under the given setting names. */
  static RagEvaluationSession openAs(String usernameSetting, String passwordSetting) {
    return new RagEvaluationSession(
        findRepositoryRoot(Path.of(System.getProperty("user.dir"))), usernameSetting, passwordSetting);
  }

  static Path findRepositoryRoot(Path workingDirectory) {
    Path current = workingDirectory.toAbsolutePath().normalize();
    for (Path path = current; path != null; path = path.getParent()) {
      // The Maven wrapper marks the root; deployment release folders have no .git.
      if (Files.isRegularFile(path.resolve("mvnw")) && Files.isRegularFile(path.resolve("pom.xml"))) {
        return path;
      }
    }
    throw new IllegalStateException("Could not locate the repository root for the evaluation run.");
  }

  private RagEvaluationSession(Path repositoryRoot, String usernameSetting, String passwordSetting) {
    this.repositoryRoot = repositoryRoot;
    this.settings = loadSettings(repositoryRoot);
    String baseUrl = System.getProperty("rag.evaluation.base-url");
    if (baseUrl == null || baseUrl.isBlank()) {
      baseUrl = setting("RAG_EVAL_BASE_URL", settings.getOrDefault("RAG_APP_URL", "https://app.localhost"));
    }
    assertLoopbackUrl(baseUrl);
    usageRunId = RUN_ID;
    usageSuite = System.getProperty("rag.evaluation.suite", System.getenv("RAG_EVAL_SUITE"));
    boolean usageRequested = "KEYCLOAK_ADMIN_USERNAME".equals(usernameSetting);
    if (usageRequested && (!UUID_PATTERN.matcher(usageRunId).matches() || usageSuite == null
        || !usageSuite.matches("[a-z0-9][a-z0-9-]{0,63}"))) {
      throw new IllegalArgumentException("Invalid evaluation usage run or suite.");
    }

    playwright = Playwright.create();
    browser = playwright.chromium().launch(new com.microsoft.playwright.BrowserType.LaunchOptions()
        .setHeadless(true)
        .setArgs(List.of("--ignore-certificate-errors")));
    context = browser.newContext(new Browser.NewContextOptions().setIgnoreHTTPSErrors(true));
    page = context.newPage();
    JsonNode account = login(baseUrl, usernameSetting, passwordSetting);
    reportUsage = usageRequested && holdsAdminRole(account);
    if (reportUsage) {
      installUsageHeaders(baseUrl);
    } else if (usageRequested) {
      System.err.println("Usage attribution is off for this run: the signed-in account is not an administrator.");
    }
  }

  static boolean holdsAdminRole(JsonNode account) {
    for (JsonNode authority : account.path("authorities")) {
      if ("ROLE_ADMIN".equals(authority.asText())) return true;
    }
    return false;
  }

  /** A 429 is refused before any work starts; gateway errors are only safe to repeat for reads. */
  static boolean retryable(String method, int status) {
    return status == 429 || ("GET".equals(method) && (status == 502 || status == 503 || status == 504));
  }

  private void installUsageHeaders(String baseUrl) {
    String script = usageHeaderScript(baseUrl, usageRunId, usageSuite);
    context.addInitScript(script);
    page.evaluate(script);
  }

  static String usageHeaderScript(String baseUrl, String runId, String suite) {
    try {
      java.net.URI uri = java.net.URI.create(baseUrl);
      String origin = uri.getScheme() + "://" + uri.getHost()
          + ((uri.getPort() < 0 || ("https".equals(uri.getScheme()) && uri.getPort() == 443)
              || ("http".equals(uri.getScheme()) && uri.getPort() == 80)) ? "" : ":" + uri.getPort());
      return """
          (() => {
            if (location.origin !== %s || window.__ragUsageHeadersInstalled) return;
            window.__ragUsageHeadersInstalled = true;
            const originalFetch = window.fetch;
            window.fetch = (input, init) => {
              const url = new URL(input instanceof Request ? input.url : input, location.href);
              if (url.origin !== location.origin || !url.pathname.startsWith("/api/")) {
                return originalFetch(input, init);
              }
              const request = new Request(input, init);
              const headers = new Headers(request.headers);
              headers.set("X-Rag-Usage-Run", %s);
              headers.set("X-Rag-Usage-Suite", %s);
              return originalFetch(new Request(request, {headers, redirect: "error"}));
            };
          })();
          """.formatted(JSON.writeValueAsString(origin), JSON.writeValueAsString(runId),
          JSON.writeValueAsString(suite));
    } catch (IOException exception) {
      throw new IllegalStateException("Could not configure evaluation usage context.", exception);
    }
  }

  private JsonNode login(String baseUrl, String usernameSetting, String passwordSetting) {
    page.navigate(baseUrl + "/oauth2/authorization/keycloak");
    page.locator("input[name='username']").waitFor(
        new com.microsoft.playwright.Locator.WaitForOptions().setTimeout(30_000));
    String username = settings.getOrDefault(
        usernameSetting, "KEYCLOAK_ADMIN_USERNAME".equals(usernameSetting) ? "admin" : "");
    String password = settings.get(passwordSetting);
    if (username.isBlank() || password == null || password.isBlank()) {
      fail("Set " + usernameSetting + " and " + passwordSetting
          + " in the ignored .env file before running live evaluations.");
    }
    page.locator("input[name='username']").fill(username);
    page.locator("input[name='password']").fill(password);
    page.locator("button[type='submit'], input[type='submit']").first().click();
    page.waitForURL(url -> java.net.URI.create(url).getHost().equalsIgnoreCase(java.net.URI.create(baseUrl).getHost()),
        new Page.WaitForURLOptions().setTimeout(60_000));
    Object csrfStatus = page.evaluate("async () => (await fetch('/api/csrf')).status");
    loginDiagnostics = "CSRF status=" + csrfStatus + ", app session cookies=" + context.cookies().stream()
        .filter(cookie -> "SECURITYSESSION".equals(cookie.name))
        .map(cookie -> cookie.domain + cookie.path)
        .toList();
    return api("GET", "/api/me", null, null, null);
  }

  JsonNode api(String method, String path, String targetWorkspaceId, JsonNode payload, Upload upload) {
    return readSuccess(path, apiResponse(method, path, targetWorkspaceId, payload, upload));
  }

  private JsonNode readSuccess(String path, JsonNode response) {
    int status = response.path("status").asInt();
    if (status < 200 || status >= 300) {
      boolean hasSessionCookie = context.cookies().stream()
          .anyMatch(cookie -> "SECURITYSESSION".equals(cookie.name));
      Assertions.fail("Authenticated request to " + path + " returned HTTP " + status
          + " at " + page.url() + " (session cookie present: " + hasSessionCookie
          + "; " + loginDiagnostics + "): "
          + response.path("text").asText("") + " WWW-Authenticate="
          + response.path("wwwAuthenticate").asText("<none>"));
    }
    String text = response.path("text").asText("");
    try {
      return text.isBlank() ? JSON.createObjectNode() : JSON.readTree(text);
    } catch (IOException exception) {
      throw new IllegalStateException("Could not read the authenticated API response.", exception);
    }
  }

  int apiStatus(String method, String path, String targetWorkspaceId, JsonNode payload) {
    return apiResponse(method, path, targetWorkspaceId, payload, null).path("status").asInt();
  }

  /** The status of a single attempt, for checks that expect a 429. */
  int apiStatusOnce(String method, String path, String targetWorkspaceId, JsonNode payload) {
    return apiResponse(method, path, targetWorkspaceId, payload, null, 1).path("status").asInt();
  }

  JsonNode profiledStream(String path, JsonNode payload) {
    if (!reportUsage) throw new IllegalStateException("Profiled streams require usage attribution");
    Map<String, Object> request = Map.of("method", "POST", "path", path,
        "workspaceId", currentWorkspaceId(), "payload", JSON.convertValue(payload, Object.class),
        "usageRunId", usageRunId, "usageSuite", usageSuite, "profileStream", true);
    JsonNode response = executeRequest(request, "POST", 3);
    Assertions.assertEquals(200, response.path("status").asInt(), "Profiled stream HTTP error");
    return response;
  }

  JsonNode profiledStreamOnce(String path, JsonNode payload, long timeoutMillis) {
    if (!reportUsage) throw new IllegalStateException("p99 requires administrator usage attribution");
    JsonNode response = executeRequest(Map.of("method", "POST", "path", path,
        "workspaceId", currentWorkspaceId(), "payload", JSON.convertValue(payload, Object.class),
        "usageRunId", usageRunId, "usageSuite", usageSuite, "profileStream", true,
        "timeoutMillis", timeoutMillis), "POST", 1);
    Assertions.assertEquals(200, response.path("status").asInt(), "p99 stream HTTP error; no retry");
    return response;
  }

  private JsonNode apiResponse(String method, String path, String targetWorkspaceId, JsonNode payload, Upload upload) {
    return apiResponse(method, path, targetWorkspaceId, payload, upload, 3);
  }

  private JsonNode apiResponse(
      String method, String path, String targetWorkspaceId, JsonNode payload, Upload upload, int attempts) {
    Map<String, Object> request = new HashMap<>();
    request.put("method", method);
    request.put("path", path);
    request.put("workspaceId", targetWorkspaceId);
    if (reportUsage) {
      request.put("usageRunId", usageRunId);
      request.put("usageSuite", usageSuite);
    }
    // Playwright serializes only plain Java types, not JsonNode.
    if (payload != null) request.put("payload", JSON.convertValue(payload, Object.class));
    if (upload != null) {
      request.put("file", Map.of(
          "filename", upload.filename(),
          "contentType", upload.contentType(),
          "base64", Base64.getEncoder().encodeToString(upload.content())));
    }
    return executeRequest(request, method, attempts);
  }

  private JsonNode executeRequest(Map<String, Object> request, String method, int attempts) {
    try {
      for (int attempt = 1; attempt <= attempts; attempt++) {
        String responseText = (String) page.evaluate(REQUEST_SCRIPT, request);
        JsonNode response = JSON.readTree(responseText);
        int status = response.path("status").asInt();
        if (retryable(method, status) && attempt < attempts) {
          int seconds = status == 429
              ? parseRetryAfter(response.path("retryAfter").asText())
              : 2;
          page.waitForTimeout(seconds * 1_000L);
          continue;
        }
        return response;
      }
      throw new IllegalStateException("Transient API retry loop ended without a response.");
    } catch (IOException exception) {
      throw new IllegalStateException("Could not read the authenticated API response.", exception);
    }
  }

  private static int parseRetryAfter(String value) {
    try {
      int seconds = Integer.parseInt(value);
      return Math.max(1, Math.min(seconds, 65));
    } catch (RuntimeException exception) {
      return 60;
    }
  }

  String createWorkspace(String name) {
    JsonNode workspace = api("POST", "/api/workspaces", null, json(Map.of("name", name)), null);
    String id = workspace.path("id").asText();
    Assertions.assertTrue(UUID_PATTERN.matcher(id).matches(), "The API must return a valid workspace ID.");
    workspaceId = id;
    return id;
  }

  void trackUploadedKey(String key) {
    Assertions.assertFalse(key.isBlank(), "Cannot track an empty upload key.");
    uploadedKeys.add(key);
  }

  /** A signed-out browser context that reaches Keycloak the same way this session does. */
  BrowserContext newAnonymousContext() {
    BrowserContext anonymous = browser.newContext(new Browser.NewContextOptions().setIgnoreHTTPSErrors(true));
    return anonymous;
  }

  /**
   * Keycloak links name its public address. When the application is reached on another port (an SSH
   * tunnel), the same port leads to Keycloak; this returns the link with that port.
   */
  String throughApplicationPort(String keycloakLink) {
    java.net.URI link = java.net.URI.create(keycloakLink);
    int port = java.net.URI.create(baseUrl()).getPort();
    if (port < 0 || !"auth.localhost".equalsIgnoreCase(link.getHost())) return keycloakLink;
    try {
      return new java.net.URI(link.getScheme(), link.getUserInfo(), link.getHost(), port,
          link.getPath(), link.getQuery(), link.getFragment()).toString();
    } catch (java.net.URISyntaxException exception) {
      throw new IllegalStateException("Could not address Keycloak through the application port.", exception);
    }
  }

  /** Whether both the username and the password of an optional account are configured. */
  boolean hasAccount(String usernameSetting, String passwordSetting) {
    return !settings.getOrDefault(usernameSetting, "").isBlank()
        && !settings.getOrDefault(passwordSetting, "").isBlank();
  }

  String currentWorkspaceId() {
    Assertions.assertNotNull(workspaceId, "No evaluation workspace has been created.");
    return workspaceId;
  }

  void indexText(String source, String text) {
    JsonNode job = api("POST", "/api/indexing-jobs", workspaceId,
        json(Map.of("source", source, "text", text)), null);
    createdJobs.add(job.path("id").asText());
    waitForIndexing(job.path("id").asText(), source, Duration.ofMinutes(15));
  }

  /** Marks the indexed document {@code olderSource} as replaced by {@code newerSource}, both in the active workspace. */
  void markReplaced(String olderSource, String newerSource) {
    Map<String, String> ids = new java.util.HashMap<>();
    for (JsonNode document : api("GET", "/api/documents", workspaceId, null, null)) {
      ids.put(document.path("source").asText(), document.path("id").asText());
    }
    String older = ids.get(olderSource);
    String newer = ids.get(newerSource);
    Assertions.assertNotNull(older, "No indexed document " + olderSource);
    Assertions.assertNotNull(newer, "No indexed document " + newerSource);
    JsonNode marked = api("PUT", "/api/documents/" + older + "/replaced-by", workspaceId,
        json(Map.of("documentId", newer)), null);
    Assertions.assertEquals(newer, marked.path("replacedBy").asText(), "The older version must be marked replaced.");
  }

  /** Imports an open text from a catalog (for example a Fedlex act) into the active workspace; returns the upload. */
  JsonNode importCatalogText(String source, String id) {
    return api("POST", "/api/uploads/catalog-text", workspaceId, json(Map.of("source", source, "id", id)), null);
  }

  void indexUploadedKey(String key, String source) {
    JsonNode job = api("POST", "/api/indexing-jobs/s3", workspaceId, json(Map.of("key", key)), null);
    createdJobs.add(job.path("id").asText());
    waitForIndexing(job.path("id").asText(), source, Duration.ofMinutes(15));
  }

  void uploadAndIndex(Upload upload) {
    JsonNode response = api("POST", "/api/uploads", workspaceId, null, upload);
    String key = response.path("key").asText();
    Assertions.assertFalse(key.isBlank(), "Upload API returned no object key.");
    uploadedKeys.add(key);
    JsonNode job = api("POST", "/api/indexing-jobs/s3", workspaceId, json(Map.of("key", key)), null);
    createdJobs.add(job.path("id").asText());
    waitForIndexing(job.path("id").asText(), upload.filename(), Duration.ofMinutes(15));
  }

  /** Uploads a file, stops its job at once and returns the job as the server reports it afterwards. */
  JsonNode uploadAndCancel(Upload upload) {
    JsonNode response = api("POST", "/api/uploads", workspaceId, null, upload);
    String key = response.path("key").asText();
    Assertions.assertFalse(key.isBlank(), "Upload API returned no object key.");
    uploadedKeys.add(key);
    String jobId = api("POST", "/api/indexing-jobs/s3", workspaceId, json(Map.of("key", key)), null)
        .path("id").asText();
    createdJobs.add(jobId);
    String cancel = "/api/indexing-jobs/" + jobId + "/cancel";
    Assertions.assertEquals("CANCELLED",
        api("POST", cancel, workspaceId, json(Map.of()), null).path("status").asText());
    Assertions.assertEquals("CANCELLED",
        api("POST", cancel, workspaceId, json(Map.of()), null).path("status").asText(),
        "Stopping an already stopped job must stay stopped.");
    // Long enough for a worker that ignored the stop to move the job on.
    page.waitForTimeout(8_000);
    return api("GET", "/api/indexing-jobs/" + jobId, workspaceId, null, null);
  }

  private void waitForIndexing(String jobId, String source, Duration timeout) {
    Instant deadline = Instant.now().plus(timeout);
    boolean approved = false;
    while (Instant.now().isBefore(deadline)) {
      JsonNode status = api("GET", "/api/indexing-jobs/" + jobId, workspaceId, null, null);
      String value = status.path("status").asText();
      if ("AWAITING_APPROVAL".equals(value) && !approved) {
        api("POST", "/api/indexing-jobs/" + jobId + "/approve", workspaceId, json(Map.of()), null);
        approved = true;
      } else if ("COMPLETED".equals(value)) {
        return;
      } else if (List.of("FAILED", "DEAD_LETTER", "REJECTED").contains(value)) {
        String error = status.path("errorMessage").asText("");
        String screeningPrefix = "The AI provider returned document screening results that failed validation: invalid ";
        String diagnostic = "";
        if (error.startsWith(screeningPrefix)) {
          String field = error.substring(screeningPrefix.length());
          if (List.of("JSON", "structure", "findings", "finding structure", "category", "evidence",
              "uncertainty").contains(field)) {
            diagnostic = " (screening response invalid " + field + ")";
          }
        }
        fail("Indexing failed for " + source + " with status " + value
            + " at stage " + status.path("stage").asText("unknown") + diagnostic + ".");
      }
      page.waitForTimeout(1_000);
    }
    fail("Indexing timed out for " + source + ".");
  }

  JsonNode query(String question) {
    return query("/api/query", question);
  }

  /** Asks a question; when the provider or the service is busy (429 or 503) it waits and asks again, twice at most. */
  JsonNode query(String endpoint, String question) {
    return query(endpoint, question, false);
  }

  /** {@code noCache}: answer anew, so an earlier answer to the same question cannot stand in for this one. */
  JsonNode query(String endpoint, String question, boolean noCache) {
    Map<String, Object> body = noCache ? Map.of("question", question, "noCache", true) : Map.of("question", question);
    JsonNode response = retryWhileBusy(
        () -> apiResponse("POST", endpoint, workspaceId, json(body), null),
        BUSY_RETRIES, millis -> page.waitForTimeout(millis));
    return readSuccess(endpoint, response);
  }

  /** Sends a JSON-RPC request or notification to the MCP endpoint in the active workspace. */
  JsonNode postMcp(JsonNode payload) {
    return retryWhileBusy(
        () -> apiResponse("POST", "/api/mcp", workspaceId, payload, null),
        BUSY_RETRIES, millis -> page.waitForTimeout(millis));
  }

  /** The usage run this session's provider calls are recorded under. */
  String usageRunId() {
    return usageRunId;
  }

  static final int BUSY_RETRIES = 2;
  static final long BUSY_WAIT_MILLIS = 30_000;

  /** Calls until the answer is not "busy" (429 or 503) or the retries are used up; waits longer each time. */
  static JsonNode retryWhileBusy(java.util.function.Supplier<JsonNode> call, int retries,
                                 java.util.function.LongConsumer waiter) {
    JsonNode response = call.get();
    for (int attempt = 1; attempt <= retries; attempt++) {
      int status = response.path("status").asInt();
      if (status != 429 && status != 503) return response;
      waiter.accept(BUSY_WAIT_MILLIS * attempt);
      response = call.get();
    }
    return response;
  }

  /** A pause between paid questions ({@code RAG_EVAL_QUESTION_PAUSE_MS}), so a run stays under provider limits. */
  void pauseBetweenQuestions(long defaultMillis) {
    long millis = Long.parseLong(setting("RAG_EVAL_QUESTION_PAUSE_MS", Long.toString(defaultMillis)));
    if (millis > 0) page.waitForTimeout(millis);
  }

  /** Runs a streamed query and returns its server-sent events in order. */
  List<StreamEvent> queryStream(String endpoint, String question) {
    JsonNode response = apiResponse("POST", endpoint, workspaceId, json(Map.of("question", question)), null);
    int status = response.path("status").asInt();
    if (status != 200) {
      Assertions.fail("Streamed request to " + endpoint + " returned HTTP " + status + ".");
    }
    List<StreamEvent> events = new ArrayList<>();
    for (String frame : response.path("text").asText("").replace("\r\n", "\n").split("\n\n")) {
      String event = null;
      String data = null;
      for (String line : frame.split("\n")) {
        if (line.startsWith("event:")) event = line.substring(6).strip();
        if (line.startsWith("data:")) data = line.substring(5).strip();
      }
      if (event == null || data == null) continue;
      try {
        events.add(new StreamEvent(event, JSON.readTree(data)));
      } catch (IOException exception) {
        throw new IllegalStateException("Could not read a streamed event.", exception);
      }
    }
    return events;
  }

  record StreamEvent(String name, JsonNode data) {}

  JsonNode pipeline() {
    return api("GET", "/api/pipeline-info", null, null, null);
  }

  String activeAblationArm() {
    JsonNode response = apiResponse("GET", "/api/pipeline-info", null, null, null);
    Assertions.assertEquals(200, response.path("status").asInt(), "Could not verify the deployed ablation arm.");
    return response.path("ablationArm").asText("");
  }

  Page page() {
    return page;
  }

  String setting(String name, String fallback) {
    return settings.getOrDefault(name, fallback);
  }

  String baseUrl() {
    String configured = System.getProperty("rag.evaluation.base-url");
    if (configured != null && !configured.isBlank()) return configured;
    return setting("RAG_EVAL_BASE_URL", settings.getOrDefault("RAG_APP_URL", "https://app.localhost"));
  }

  private static JsonNode json(Object value) {
    return JSON.valueToTree(value);
  }

  static void assertLoopbackUrl(String value) {
    java.net.URI uri = java.net.URI.create(value);
    String host = uri.getHost();
    boolean local = "localhost".equalsIgnoreCase(host)
        || "127.0.0.1".equals(host)
        || "app.localhost".equalsIgnoreCase(host);
    if (!local || !List.of("http", "https").contains(uri.getScheme())
        || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
        || (uri.getPath() != null && !uri.getPath().isEmpty() && !"/".equals(uri.getPath()))) {
      throw new IllegalArgumentException("Evaluation is restricted to localhost and app.localhost URLs.");
    }
  }

  private static Map<String, String> loadSettings(Path root) {
    Map<String, String> result = new HashMap<>();
    readEnvFile(root.resolve(".env"), result);
    String selected = System.getenv("RAG_EVAL_ENV_FILE");
    if (selected != null && !selected.isBlank()) {
      validateEvaluationEnvFile(selected);
      readEnvFile(root.resolve(selected), result);
    }
    System.getenv().forEach(result::put);
    return withRealmAdminPassword(result);
  }

  /**
   * The application administrator may have a password of its own (KEYCLOAK_REALM_ADMIN_PASSWORD); the evaluation
   * only signs in to the application, so that password then stands for the administrator's.
   */
  static Map<String, String> withRealmAdminPassword(Map<String, String> settings) {
    String own = settings.get("KEYCLOAK_REALM_ADMIN_PASSWORD");
    if (own != null && !own.isBlank()) settings.put("KEYCLOAK_ADMIN_PASSWORD", own);
    return settings;
  }

  static String validateEvaluationEnvFile(String selected) {
    if (!ALLOWED_EVALUATION_ENV_FILES.contains(selected)) {
      throw new IllegalArgumentException(
          "RAG_EVAL_ENV_FILE must name .env.dev_test_2 or .env.integration_test.");
    }
    return selected;
  }

  private static void readEnvFile(Path file, Map<String, String> destination) {
    if (!Files.isRegularFile(file)) return;
    try {
      for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
        String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
        int separator = trimmed.indexOf('=');
        if (separator <= 0) continue;
        String key = trimmed.substring(0, separator).trim();
        String value = trimmed.substring(separator + 1).trim();
        if (value.length() >= 2 && ((value.startsWith("\"") && value.endsWith("\""))
            || (value.startsWith("'") && value.endsWith("'")))) {
          value = value.substring(1, value.length() - 1);
        }
        destination.put(key, value);
      }
    } catch (IOException exception) {
      throw new IllegalStateException("Could not read local evaluation settings.", exception);
    }
  }

  private void cleanupWorkspace() {
    if (workspaceId == null) return;
    for (String key : uploadedKeys) {
      api("DELETE", "/api/uploads?key=" + java.net.URLEncoder.encode(key, StandardCharsets.UTF_8),
          workspaceId, null, null);
    }

    String sql = "BEGIN;\n"
        + "DELETE FROM indexing_jobs WHERE workspace_id = '" + workspaceId + "'::uuid;\n"
        + "DELETE FROM documents WHERE workspace_id = '" + workspaceId + "'::uuid;\n"
        + "DELETE FROM workspaces WHERE id = '" + workspaceId + "'::uuid;\n"
        + "COMMIT;\n";
    executeCleanup(sql);
    workspaceId = null;
  }

  JsonNode currentUsageReport() {
    if (!reportUsage) throw new IllegalStateException("Paired evaluation requires administrator usage attribution");
    return readUsageReport(usageSuite);
  }

  private JsonNode readUsageReport(String suite) {
    int offset = 0;
    var calls = JSON.createArrayNode();
    JsonNode first = null;
    while (true) {
      String suiteParameter = suite == null ? "" : "&suite=" + suite;
      JsonNode pageReport = api("GET", "/api/admin/provider-usage?runId=" + usageRunId
          + suiteParameter + "&limit=1000&offset=" + offset, null, null, null);
      if (first == null) first = pageReport;
      pageReport.path("calls").forEach(calls::add);
      int received = pageReport.path("calls").size();
      offset += received;
      if (received < 1000) break;
    }
    ((com.fasterxml.jackson.databind.node.ObjectNode) first).set("calls", calls);
    return first;
  }

  private JsonNode writeUsageReport() {
    JsonNode suiteReport = readUsageReport(usageSuite);
    JsonNode runReport = readUsageReport(null);
    var result = JSON.createObjectNode();
    result.set("suite", suiteReport);
    result.set("run", runReport);
    String directory = System.getenv().getOrDefault("RAG_USAGE_REPORT_DIR", "tests/results/usage");
    Path report = repositoryRoot.resolve(directory).resolve(usageRunId + "-" + usageSuite + ".json");
    try {
      Files.createDirectories(report.getParent());
      JSON.writerWithDefaultPrettyPrinter().writeValue(report.toFile(), result);
    } catch (IOException exception) {
      throw new IllegalStateException("Could not save evaluation usage report.", exception);
    }
    printUsage("suite", suiteReport, report);
    printUsage("run", runReport, report);
    return runReport;
  }

  private void printUsage(String scope, JsonNode result, Path report) {
    JsonNode totals = result.path("totals");
    System.out.printf("USAGE run=%s suite=%s scope=%s calls=%d input=%s output=%s known_chf=%s "
            + "unknown_cost=%d unknown_retries=%d http_client_invocations=%s "
            + "unknown_http_client_invocations=%s in_flight=%d unfinished_jobs=%d report=%s%n",
        usageRunId, usageSuite, scope, totals.path("calls").asLong(), totals.path("inputTokens").asText("unknown"),
        totals.path("outputTokens").asText("unknown"), totals.path("estimatedChf").asText("unknown"),
        totals.path("unknownCost").asLong(), totals.path("unknownRetries").asLong(),
        totals.path("httpClientInvocations").asText("unknown"),
        totals.path("unknownHttpClientInvocations").asText("unknown"),
        totals.path("inFlight").asLong(), result.path("unfinishedJobs").asLong(), report);
  }

  private void executeCleanup(String sql) {
    List<String> command = new ArrayList<>();
    String envFile = settings.getOrDefault("RAG_EVAL_ENV_FILE", "");
    command.addAll(List.of("docker", "compose", "--env-file", ".env"));
    if (!envFile.isBlank()) {
      String overlay = switch (validateEvaluationEnvFile(envFile)) {
        case ".env.dev_test_2" -> "compose.dev_test_2.yaml";
        case ".env.integration_test" -> "compose.integration_test.yaml";
        default -> throw new IllegalStateException("Unexpected evaluation environment: " + envFile);
      };
      command.addAll(List.of("--env-file", envFile, "-f", "compose.yaml", "-f", overlay));
    } else {
      command.addAll(List.of("-f", "compose.yaml"));
    }
    command.addAll(List.of("exec", "-T", "postgres", "sh", "-c",
        "psql -v ON_ERROR_STOP=1 -U \"$POSTGRES_USER\" -d \"$POSTGRES_DB\""));
    try {
      Process process = new ProcessBuilder(command)
          .directory(repositoryRoot.toFile())
          .redirectErrorStream(true)
          .start();
      try (var output = process.getOutputStream()) {
        output.write(sql.getBytes(StandardCharsets.UTF_8));
      }
      byte[] output = process.getInputStream().readAllBytes();
      if (!process.waitFor(90, java.util.concurrent.TimeUnit.SECONDS) || process.exitValue() != 0) {
        throw new IllegalStateException("Could not remove temporary evaluation workspace records.");
      }
    } catch (IOException exception) {
      throw new IllegalStateException("Could not start evaluation cleanup.", exception);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Evaluation cleanup was interrupted.", exception);
    }
  }

  @Override
  public void close() {
    if (closed) return;
    try {
      finishUsageAndWorkspace(
          () -> { if (reportUsage) writeUsageReport(); },
          () -> workspaceId == null ? JSON.createArrayNode()
              : jobsForCleanup(api("GET", "/api/indexing-jobs", workspaceId, null, null), createdJobs,
                  id -> api("GET", "/api/indexing-jobs/" + id, workspaceId, null, null)),
          this::cleanupWorkspace, workspaceId);
    } finally {
      context.close();
      browser.close();
      playwright.close();
      closed = true;
    }
  }

  static void finishUsageAndWorkspace(
      Runnable report, java.util.function.Supplier<JsonNode> jobs, Runnable cleanup, String workspaceId) {
    Throwable reportFailure = null;
    try {
      report.run();
    } catch (RuntimeException | AssertionError exception) {
      reportFailure = exception;
    }
    try {
      if (allJobsTerminal(jobs.get())) {
        cleanup.run();
      } else {
        System.err.println("Evaluation workspace " + workspaceId
            + " retained: indexing job state is unfinished or incomplete.");
      }
    } catch (RuntimeException | AssertionError exception) {
      if (reportFailure == null) throw exception;
      reportFailure.addSuppressed(exception);
    }
    if (reportFailure instanceof RuntimeException exception) throw exception;
    if (reportFailure instanceof AssertionError error) throw error;
  }

  /**
   * The job list shows at most 20 entries. A full list may hide older jobs, so each job this
   * session created is then read on its own; without that record the state stays unknown.
   */
  static JsonNode jobsForCleanup(JsonNode listed, List<String> created,
      java.util.function.Function<String, JsonNode> fetch) {
    if (listed == null || !listed.isArray() || listed.size() < 20) return listed;
    if (created.size() < listed.size()) return JSON.createObjectNode();
    var jobs = JSON.createArrayNode();
    created.forEach(id -> jobs.add(fetch.apply(id)));
    return jobs;
  }

  static boolean allJobsTerminal(JsonNode jobs) {
    if (jobs == null || !jobs.isArray()) return false;
    for (JsonNode job : jobs) {
      if (!UUID_PATTERN.matcher(job.path("id").asText()).matches()
          || !List.of("COMPLETED", "FAILED", "DEAD_LETTER", "REJECTED", "CANCELLED")
              .contains(job.path("status").asText())) return false;
    }
    return true;
  }

  record Upload(String filename, String contentType, byte[] content) {
    Upload {
      Assertions.assertFalse(filename.isBlank());
      Assertions.assertFalse(contentType.isBlank());
      Assertions.assertTrue(content.length > 0);
    }

    static Upload from(Path path, String contentType) throws IOException {
      return new Upload(path.getFileName().toString(), contentType, Files.readAllBytes(path));
    }
  }
}
