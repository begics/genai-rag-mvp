package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.CDPSession;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.PlaywrightException;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;

/**
 * Loads the static frontend in a headless browser against a stubbed same-origin backend. Pages are
 * served with the response headers from the Nginx configuration, so a script or style blocked by
 * the deployed Content-Security-Policy fails these tests. No application, provider, or network
 * service is contacted.
 */
abstract class FrontendSmokeSupport {
  protected static final String SMALL_TARGETS = """
      () => {
        const found = new Set();
        const controls = document.querySelectorAll('button, a[href], input, select, textarea, summary, [role=button]');
        for (const element of controls) {
          if (element.closest('[hidden], dialog:not([open])') || element.matches('[type=hidden], .skip-link')) continue;
          const style = getComputedStyle(element);
          if (style.visibility === 'hidden' || style.display === 'none') continue;
          // A link inside a sentence is sized by its text; a checkbox is clicked through its label.
          if (element.tagName === 'A' && element.closest('p, li') && style.display === 'inline') continue;
          let box = element.getBoundingClientRect();
          const label = element.labels && element.labels[0];
          if (label && ['checkbox', 'radio'].includes(element.type)) box = label.getBoundingClientRect();
          if (box.width <= 1 || box.height <= 1) continue; // visually hidden inputs behind a styled button
          if (box.height < 43.5 || box.width < 43.5 && !element.matches('input[type=text], input[type=search], input[type=number], select, textarea')) {
            found.add(`${element.tagName.toLowerCase()}#${element.id}.${element.className} ${Math.round(box.width)}x${Math.round(box.height)} "${(element.textContent || element.value || element.getAttribute('aria-label') || '').trim().slice(0, 25)}"`);
          }
        }
        return Array.from(found);
      }
      """;

  static final String WORKSPACE_ID = "11111111-2222-3333-4444-555555555555";

  static final String UPLOADS = "uploads/" + WORKSPACE_ID + "/";

  static final String CSRF_TOKEN = "csrf-smoke-token";

  static final Pattern NGINX_HEADER =
      Pattern.compile("^\\s*add_header\\s+(\\S+)\\s+(?:\"([^\"]*)\"|(\\S+))\\s+always;\\s*$");

  static final Map<String, String> CONTENT_TYPES = Map.of(
      "html", "text/html; charset=utf-8",
      "js", "text/javascript; charset=utf-8",
      "css", "text/css; charset=utf-8",
      "svg", "image/svg+xml",
      "png", "image/png",
      "ico", "image/x-icon",
      "webmanifest", "application/manifest+json");

  static Path publicDirectory;

  static Path nextPublicDirectory;

  static Map<String, String> securityHeaders;

  static HttpServer server;


  static String baseUrl;

  static String nextBaseUrl;

  static Playwright playwright;

  static Browser browser;

  static volatile boolean signedIn;

  static volatile String activeCsrfToken = CSRF_TOKEN;

  static volatile boolean legacyWorker;

  static volatile String documentStatistics;

  static final List<ApiCall> apiCalls = new CopyOnWriteArrayList<>();

  static final Map<String, Set<Integer>> executableJavascriptLines = new ConcurrentHashMap<>();

  static final Map<String, Set<Integer>> coveredJavascriptLines = new ConcurrentHashMap<>();

  static final Set<String> unmeasuredJavascriptUrls = ConcurrentHashMap.newKeySet();

  final List<String> browserErrors = new CopyOnWriteArrayList<>();

  BrowserContext context;

  Page page;

  CDPSession cdp;

  record ApiCall(String method, String path, Map<String, String> headers, String body) {}

  @BeforeAll
  static void serveFrontendAndStartBrowser() throws IOException {
    Path repository = RagEvaluationSession.findRepositoryRoot(Path.of(System.getProperty("user.dir")));
    Path frontend = repository.resolve("frontend-service");
    publicDirectory = frontend.resolve("public").toRealPath();
    nextPublicDirectory = publicDirectory;
    securityHeaders = readSecurityHeaders(frontend.resolve("nginx/security-headers.conf"));
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/", exchange -> handle(exchange, publicDirectory));
    server.start();
    baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    nextBaseUrl = baseUrl;
    playwright = Playwright.create();
    browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
  }

  @AfterAll
  static void stopBrowserAndServer() {
    writeJavascriptCoverage();
    if (browser != null) browser.close();
    if (playwright != null) playwright.close();
    if (server != null) server.stop(0);
  }

  /**
   * Set by a test whose answer stream reports an error: the page then cancels the stream, which the browser reports
   * as an aborted request unless the whole response had already arrived.
   */
  volatile boolean pageMayCancelAnswerStream;

  /** Answer streams the page cancelled in this test. */
  final List<String> cancelledStreams = new CopyOnWriteArrayList<>();

  @BeforeEach
  void openPage() {
    signedIn = true;
    legacyWorker = false;
    documentStatistics = """
        {"available":true,"characters":100,"letters":80,"words":15,
         "physicalPages":4,"detectedPictures":0,"detectedTables":null,"slideCount":3}
        """;
    apiCalls.clear();
    context = browser.newContext();
    page = context.newPage();
    cdp = context.newCDPSession(page);
    cdp.send("Debugger.enable");
    cdp.send("Profiler.enable");
    cdp.send("Profiler.startPreciseCoverage", object("callCount", true, "detailed", true));
    page.onPageError(error -> browserErrors.add("page error: " + error));
    page.onConsoleMessage(message -> {
      // Chromium logs every non-2xx fetch; the 401 of an anonymous visitor is expected behavior.
      if ("error".equals(message.type()) && !message.text().contains("status of 401")) {
        browserErrors.add("console error: " + message.text());
      }
    });
    page.onRequestFailed(request -> {
      if (pageMayCancelAnswerStream && "net::ERR_ABORTED".equals(request.failure())
          && URI.create(request.url()).getPath().matches("/api/(agent/)?query/stream(-failure)?")) {
        cancelledStreams.add(request.url());
      } else {
        browserErrors.add("request failed: " + request.url());
      }
    });
    page.onResponse(response -> {
      if (response.status() >= 400 && response.status() != 401) {
        browserErrors.add("HTTP " + response.status() + ": " + response.url());
      }
    });
  }

  @AfterEach
  void closePageWithoutBrowserErrors() {
    collectJavascriptCoverage();
    context.close();
    assertEquals(List.of(), browserErrors,
        "The page reported script, Content-Security-Policy, or loading errors");
  }

  static JsonObject object(String firstKey, Object firstValue, String secondKey, Object secondValue) {
    JsonObject object = new JsonObject();
    object.addProperty(firstKey, (Boolean) firstValue);
    object.addProperty(secondKey, (Boolean) secondValue);
    return object;
  }

  void collectJavascriptCoverage() {
    JsonArray scripts = cdp.send("Profiler.takePreciseCoverage")
        .getAsJsonArray("result");
    for (JsonElement scriptElement : scripts) {
      JsonObject script = scriptElement.getAsJsonObject();
      String url = script.get("url").getAsString();
      if (url.isBlank() || !url.startsWith("http") || !url.endsWith(".js")) {
        continue;
      }
      String source;
      try {
        source = cdp.send("Debugger.getScriptSource", object(
            "scriptId", script.get("scriptId").getAsString()))
            .get("scriptSource").getAsString();
      } catch (PlaywrightException exception) {
        // Navigations can unload a script before takePreciseCoverage returns its script ID.
        unmeasuredJavascriptUrls.add(scriptKey(url));
        continue;
      }
      List<Integer> lineOffsets = lineOffsets(source);
      JsonArray functions = script.getAsJsonArray("functions");
      Map<Integer, Long> selected = new LinkedHashMap<>();
      Map<Integer, Integer> smallestRange = new LinkedHashMap<>();
      for (JsonElement function : functions) {
        for (JsonElement rangeElement : function.getAsJsonObject().getAsJsonArray("ranges")) {
          JsonObject range = rangeElement.getAsJsonObject();
          int start = range.get("startOffset").getAsInt();
          int end = range.get("endOffset").getAsInt();
          long count = range.get("count").getAsLong();
          for (int line = lineAtOrAfter(lineOffsets, start);
              line < lineOffsets.size() && lineOffsets.get(line) < end; line++) {
            int width = end - start;
            if (smallestRange.getOrDefault(line, Integer.MAX_VALUE) > width) {
              smallestRange.put(line, width);
              selected.put(line, count);
            }
          }
        }
      }
      if (selected.isEmpty()) {
        continue;
      }
      String scriptKey = scriptKey(url);
      Set<Integer> executable = executableJavascriptLines.computeIfAbsent(scriptKey,
          ignored -> ConcurrentHashMap.newKeySet());
      Set<Integer> covered = coveredJavascriptLines.computeIfAbsent(scriptKey,
          ignored -> ConcurrentHashMap.newKeySet());
      executable.addAll(selected.keySet());
      selected.forEach((line, count) -> {
        if (count > 0) covered.add(line);
      });
    }
    cdp.send("Profiler.stopPreciseCoverage");
    cdp.detach();
  }

  /**
   * Browser classes run in parallel JVMs, so each JVM keeps its raw line sets in its own file and every write merges
   * those of this run into the summary. {@code test.sh frontend} clears the raw files before a run; files written
   * before this JVM started are ignored in any case.
   */
  static void writeJavascriptCoverage() {
    Path rawDirectory = Path.of("target", "frontend-js-coverage");
    Path report = Path.of("target", "frontend-js-coverage.txt");
    try {
      Files.createDirectories(rawDirectory);
      Path raw = rawDirectory.resolve("jvm-" + ProcessHandle.current().pid() + ".tsv");
      long runStarted = java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime() - 60_000;
      writeAtomically(raw, rawCoverage(executableJavascriptLines, coveredJavascriptLines, unmeasuredJavascriptUrls));
      Map<String, Set<Integer>> executable = new java.util.TreeMap<>();
      Map<String, Set<Integer>> covered = new java.util.TreeMap<>();
      Set<String> unmeasured = new java.util.TreeSet<>();
      try (var files = Files.list(rawDirectory)) {
        for (Path file : files.filter(path -> path.toString().endsWith(".tsv")).sorted().toList()) {
          if (Files.getLastModifiedTime(file).toMillis() < runStarted) continue;
          readRawCoverage(Files.readString(file), executable, covered, unmeasured);
        }
      }
      writeAtomically(report, coverageSummary(executable, covered, unmeasured));
    } catch (IOException exception) {
      throw new IllegalStateException("Could not write frontend JavaScript coverage", exception);
    }
  }

  static String rawCoverage(Map<String, Set<Integer>> executable, Map<String, Set<Integer>> covered,
      Set<String> unmeasured) {
    StringBuilder text = new StringBuilder();
    for (String url : executable.keySet().stream().sorted().toList()) {
      text.append("LINES\t").append(url).append('\t').append(joined(executable.get(url))).append('\t')
          .append(joined(covered.getOrDefault(url, Set.of()))).append('\n');
    }
    unmeasured.stream().sorted().forEach(url -> text.append("UNMEASURED\t").append(url).append('\n'));
    return text.toString();
  }

  static void readRawCoverage(String text, Map<String, Set<Integer>> executable,
      Map<String, Set<Integer>> covered, Set<String> unmeasured) {
    for (String line : text.split("\n")) {
      String[] fields = line.split("\t", -1);
      if (fields.length == 2 && fields[0].equals("UNMEASURED")) {
        unmeasured.add(fields[1]);
      } else if (fields.length == 4 && fields[0].equals("LINES")) {
        executable.computeIfAbsent(fields[1], ignored -> new java.util.TreeSet<>()).addAll(numbers(fields[2]));
        covered.computeIfAbsent(fields[1], ignored -> new java.util.TreeSet<>()).addAll(numbers(fields[3]));
      }
    }
  }

  static String coverageSummary(Map<String, Set<Integer>> executableLines, Map<String, Set<Integer>> coveredLines,
      Set<String> unmeasured) {
    StringBuilder text = new StringBuilder(
        "# Frontend JavaScript V8 precise coverage; executable line approximation from nested ranges\n");
    int covered = 0;
    int executable = 0;
    for (String url : executableLines.keySet().stream().sorted().toList()) {
      Set<Integer> all = executableLines.get(url);
      Set<Integer> hit = coveredLines.getOrDefault(url, Set.of());
      covered += hit.size();
      executable += all.size();
      double percent = all.isEmpty() ? 100 : 100.0 * hit.size() / all.size();
      text.append(String.format(java.util.Locale.ROOT, "%6.2f%% %4d/%-4d %s%n",
          percent, hit.size(), all.size(), url));
    }
    double total = executable == 0 ? 100 : 100.0 * covered / executable;
    text.append(String.format(java.util.Locale.ROOT, "TOTAL %6.2f%% %d/%d%n",
        total, covered, executable));
    // A script one JVM could not measure may still have been measured by another.
    List<String> missing = unmeasured.stream().filter(url -> !executableLines.containsKey(url)).sorted().toList();
    if (!missing.isEmpty()) {
      text.append("UNMEASURED ").append(missing.size()).append(" unloaded script URLs:\n");
      missing.forEach(url -> text.append("  ").append(url).append('\n'));
    }
    return text.toString();
  }

  private static String joined(Set<Integer> lines) {
    return lines.stream().sorted().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
  }

  private static List<Integer> numbers(String field) {
    if (field.isEmpty()) return List.of();
    return java.util.Arrays.stream(field.split(",")).map(Integer::valueOf).toList();
  }

  private static void writeAtomically(Path target, String text) throws IOException {
    Path temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
    Files.writeString(temporary, text);
    Files.move(temporary, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
  }

  static List<Integer> lineOffsets(String source) {
    List<Integer> offsets = new java.util.ArrayList<>();
    offsets.add(0);
    for (int index = 0; index < source.length(); index++) {
      if (source.charAt(index) == '\n') offsets.add(index + 1);
    }
    return List.copyOf(offsets);
  }

  static int lineAtOrAfter(List<Integer> offsets, int position) {
    int low = 0;
    int high = offsets.size();
    while (low < high) {
      int middle = (low + high) >>> 1;
      if (offsets.get(middle) < position) low = middle + 1;
      else high = middle;
    }
    return low < offsets.size() && offsets.get(low) == position ? low : Math.max(0, low - 1);
  }

  static JsonObject object(String key, String value) {
    JsonObject object = new JsonObject();
    object.addProperty(key, value);
    return object;
  }

  static String scriptKey(String url) {
    URI uri = URI.create(url);
    return "next" + uri.getPath();
  }

  static ApiCall singleCall(String method, String path) {
    List<ApiCall> matching = apiCalls.stream()
        .filter(call -> call.method().equals(method) && call.path().equals(path))
        .toList();
    assertEquals(1, matching.size(), "Expected exactly one " + method + " " + path + " but saw " + apiCalls);
    return matching.getFirst();
  }

  static Map<String, String> readSecurityHeaders(Path configuration) throws IOException {
    Map<String, String> headers = new LinkedHashMap<>();
    for (String line : Files.readAllLines(configuration)) {
      Matcher matcher = NGINX_HEADER.matcher(line);
      if (matcher.matches()) {
        headers.put(matcher.group(1), matcher.group(2) != null ? matcher.group(2) : matcher.group(3));
      }
    }
    if (!headers.containsKey("Content-Security-Policy")) {
      throw new IllegalStateException("No Content-Security-Policy found in " + configuration);
    }
    return headers;
  }

  static void handle(HttpExchange exchange, Path frontendDirectory) throws IOException {
    try (exchange) {
      String path = exchange.getRequestURI().getPath();
      if (path.startsWith("/api/")) {
        handleApi(exchange, path);
        return;
      }
      if (path.equals("/sw.js") && legacyWorker) {
        respond(exchange, 200, "text/javascript; charset=utf-8", """
            self.addEventListener('install', event => event.waitUntil(
              caches.open('rag-shell-legacy').then(cache => cache.add('/files'))
                .then(() => self.skipWaiting())));
            self.addEventListener('activate', event => event.waitUntil(self.clients.claim()));
            """);
        return;
      }
      // Mirrors the rewrites in frontend-service/nginx/default.conf.
      String resource = switch (path) {
        case "/" -> "index.html";
        case "/assistant" -> "index.html";
        case "/how-it-works" -> "how-it-works.html";
        case "/files" -> "files.html";
        case "/ops" -> "ops.html";
        default -> path.substring(1);
      };
      Path assetRoot = frontendDirectory;
      Path file = assetRoot.resolve(resource).normalize();
      if (!file.startsWith(assetRoot) || !Files.isRegularFile(file)) {
        respond(exchange, 404, "text/plain; charset=utf-8", "Not found");
        return;
      }
      String name = file.getFileName().toString();
      String type = CONTENT_TYPES.getOrDefault(
          name.substring(name.lastIndexOf('.') + 1), "application/octet-stream");
      securityHeaders.forEach(exchange.getResponseHeaders()::set);
      byte[] content = Files.readAllBytes(file);
      exchange.getResponseHeaders().set("Content-Type", type);
      exchange.sendResponseHeaders(200, content.length);
      exchange.getResponseBody().write(content);
    }
  }

  static void handleApi(HttpExchange exchange, String path) throws IOException {
    String method = exchange.getRequestMethod();
    Map<String, String> headers = new LinkedHashMap<>();
    exchange.getRequestHeaders().forEach((name, values) ->
        headers.put(name.toLowerCase(java.util.Locale.ROOT), String.join(",", values)));
    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    apiCalls.add(new ApiCall(method, path, headers, body));

    if (path.equals("/api/csrf")) {
      json(exchange, 200, "{\"token\":\"" + activeCsrfToken + "\"}");
      return;
    }
    if (!signedIn) {
      // Spring answers anonymous /api/ calls with a bare 401 (HttpStatusEntryPoint).
      exchange.sendResponseHeaders(401, -1);
      return;
    }
    if (!method.equals("GET") && !activeCsrfToken.equals(headers.get("x-xsrf-token"))) {
      json(exchange, 403, "{\"detail\":\"Invalid CSRF token\"}");
      return;
    }
    String route = method + " " + path;
    switch (route) {
      case "GET /api/me" -> json(exchange, 200, "{\"subject\":\"smoke-user\",\"authorities\":[\"ROLE_USER\",\"ROLE_FULL_ACCESS\"]}");
      case "GET /api/limits" -> json(exchange, 200,
          "{\"fileBytes\":52428800,\"batchFiles\":50,\"batchBytes\":262144000,"
              + "\"storageBytes\":1000000000,\"indexBytes\":1000000000,\"extractedCharacters\":2500000}");
      case "GET /api/budget" -> json(exchange, 200,
          "{\"budgetChf\":1.00,\"estimatedChf\":1.250000000001,\"calls\":2,\"incompleteCalls\":1}");
      case "GET /api/budget/requests" -> json(exchange, 200,
          "[{\"requestedChf\":5.00,\"status\":\"PENDING\"}]");
      case "POST /api/budget/requests" -> { exchange.sendResponseHeaders(201, -1); }
      case "POST /api/uploads/batch" -> json(exchange, 201, "[]");
      case "GET /api/workspaces" -> json(exchange, 200,
          "[{\"id\":\"" + WORKSPACE_ID + "\",\"name\":\"Personal workspace\",\"role\":\"OWNER\"}]");
      case "GET /api/ops/metrics" -> json(exchange, 200, """
          {"from":"2026-01-01T00:00:00Z","until":"2026-01-08T00:00:00Z",
           "feedback":{"helpfulPercent":75.0,"helpful":3,"sampleSize":4},
           "cost":{"medianChf":0.00025,"meanChf":0.0003,"knownTotalChf":0.0012,"pricedQueries":3,"sampleSize":4,"calls":9,"unpricedCalls":1},
           "speed":{"medianMs":200.0,"p95Ms":290.0,"sampleSize":3},
           "answered":{"completedPercent":75.0,"completed":3,"sampleSize":4},
           "quality":{"sampleSize":2,"relevance":3.0,"groundedness":2.5,"citationSupport":3.5,"inputTokens":100,"outputTokens":20}}
          """);
      case "GET /api/ops/readiness" -> json(exchange, 200,
          "{\"state\":\"HEALTHY\",\"checkedAt\":\"2026-01-08T00:00:00Z\"}");
      case "GET /api/ops/signals", "GET /api/ops/incidents" -> json(exchange, 200, "[]");
      case "GET /api/ops/ragas/jobs" -> json(exchange, 200, "[]");
      case "GET /api/operating-mode" -> json(exchange, 200, "{\"mode\":\"NORMAL\"}");
      case "GET /api/ops/audit" -> json(exchange, 200,
          "{\"verification\":{\"valid\":true,\"checked\":0,\"firstBrokenId\":null},\"events\":[]}");
      case "GET /api/ops/evaluations/datasets" -> json(exchange, 200,
          "[{\"id\":\"synthetic-ragas\",\"description\":\"Synthetic RAGAS\","
              + "\"mode\":\"RAGAS\",\"documentCount\":0,\"questionCount\":2,\"available\":true},"
              + "{\"id\":\"all\",\"description\":\"All datasets\",\"mode\":\"ALL\","
              + "\"documentCount\":0,\"questionCount\":-1,\"available\":true}]");
      case "GET /api/ops/evaluations" -> json(exchange, 200, "[]");
      case "POST /api/ops/evaluations" -> json(exchange, 202,
          "{\"id\":\"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaab\",\"dataset\":\"synthetic-ragas\","
              + "\"mode\":\"RAGAS\",\"status\":\"QUEUED\",\"totalCases\":2,\"completedCases\":0,"
              + "\"createdAt\":\"2026-01-01T00:00:00Z\",\"events\":[]}");
      case "POST /api/ops/ragas/jobs" -> json(exchange, 202,
          "{\"id\":\"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa\",\"status\":\"QUEUED\","
              + "\"dataset\":\"evaluation\",\"recordCount\":1,\"events\":[]}");
      case "GET /api/self-improvement/retrieval-config" -> json(exchange, 200,
          "{\"maxResults\":5,\"candidateResults\":20}");
      case "GET /api/self-improvement/prompts" -> json(exchange, 200,
          "[{\"version\":\"v1\",\"instruction\":\"private instruction\",\"status\":\"ACTIVE\"}]");
      case "GET /api/self-improvement/events" -> json(exchange, 200,
          "[{\"eventType\":\"RETRIEVAL_TUNED\",\"detail\":\"changed\",\"createdAt\":\"2026-01-01T00:00:00Z\"}]");
      case "GET /api/storage" -> json(exchange, 200, STORAGE);
      case "GET /api/indexing-jobs" -> json(exchange, 200, "[" + REVIEW_JOB + "]");
      case "GET /api/documents" -> json(exchange, 200,
          "[{\"id\":\"doc-1\",\"source\":\"" + UPLOADS + "handbook.pdf\",\"chunks\":4}]");
      case "GET /api/documents/doc-1/statistics" -> json(exchange, 200, documentStatistics);
      case "GET /api/pipeline-info" -> json(exchange, 200, PIPELINE_INFO);
      case "GET /api/feedback/summary" -> json(exchange, 200,
          "{\"totalResponses\":4,\"helpfulResponses\":3,\"unhelpfulResponses\":1,\"helpfulRatePercent\":75.0}");
      case "POST /api/indexing-jobs/s3" -> json(exchange, 202, QUEUED_JOB);
      case "POST /api/query" -> json(exchange, 200, "{" + ANSWER + "}");
      case "POST /api/agent/query" -> json(exchange, 200,
          "{" + ANSWER.replace("\"plannerModelId\":null", "\"plannerModelId\":\"planner-effective\"")
              + "," + AGENT_TRACE + "}");
      // The draft differs from the result, as it does when grounding replaces an unverified draft.
      case "POST /api/query/stream" -> respond(exchange, 200, "text/event-stream;charset=UTF-8",
          "event: draft\ndata: {\"text\":\"Unverified \"}\n\n"
              + "event: draft\ndata: {\"text\":\"draft text\"}\n\n"
              + "event: result\ndata: " + oneLine("{" + ANSWER + "}") + "\n\n");
      case "POST /api/agent/query/stream" -> respond(exchange, 200, "text/event-stream;charset=UTF-8",
          "event: step\ndata: {\"tool\":\"planner\",\"status\":\"completed\",\"title\":\"Plan the task\","
              + "\"detail\":\"Selected 1 workspace search query.\",\"durationMillis\":3}\n\n"
              + "event: draft\ndata: {\"text\":\"Unverified draft text\"}\n\n"
              + "event: result\ndata: " + oneLine("{"
                  + ANSWER.replace("\"plannerModelId\":null", "\"plannerModelId\":\"planner-effective\"")
                  + "," + AGENT_TRACE + "}") + "\n\n");
      case "POST /api/query/stream-failure" -> respond(exchange, 200, "text/event-stream;charset=UTF-8",
          "event: draft\ndata: {\"text\":\"Unverified draft text\"}\n\n"
              + "event: error\ndata: {\"status\":503,\"message\":\"The model stopped responding.\"}\n\n");
      default -> json(exchange, 404, "{\"detail\":\"No stub for " + route + "\"}");
    }
  }

  /** An event's data must stay on one line; the JSON fixtures are text blocks. */
  static String oneLine(String json) {
    return json.replaceAll("\\s*\\R\\s*", "");
  }

  /** Answers a request pattern with this JSON. */
  void routeJson(String url, String body) {
    routeJson(url, () -> body);
  }

  /** Answers a request pattern with JSON that is read again for every request. */
  void routeJson(String url, java.util.function.Supplier<String> body) {
    page.route(url, route -> route.fulfill(new com.microsoft.playwright.Route.FulfillOptions()
        .setContentType("application/json").setBody(body.get())));
  }

  /** The storage answer for these files, given as JSON objects separated by commas. */
  static String storageJson(String files) {
    return "{\"s3UsedBytes\":2048,\"s3LimitBytes\":1000000000,\"indexUsedBytes\":0,\"indexLimitBytes\":1000000000,"
        + "\"files\":[" + files + "]}";
  }

  /** Opens the Library's "Add files" dialog on a tab: upload, import or catalog. */
  void openAddFiles(String tab) {
    page.evaluate("tab => openAddFiles(tab)", tab);
  }

  /** Chooses the named action in every dialog the page opens from now on, also after a navigation. */
  void confirmEveryDialog() {
    String script = """
        (() => {
          if (window.__confirmsDialogs) return;
          window.__confirmsDialogs = true;
          new MutationObserver(() => document.querySelector('#app-dialog[open] #app-dialog-confirm')?.click())
            .observe(document, {subtree: true, childList: true, attributes: true, attributeFilter: ['open']});
        })()""";
    page.addInitScript(script);
    page.evaluate(script);
  }

  static void json(HttpExchange exchange, int status, String body) throws IOException {
    respond(exchange, status, "application/json", body);
  }

  static void respond(HttpExchange exchange, int status, String contentType, String body)
      throws IOException {
    byte[] content = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", contentType);
    exchange.sendResponseHeaders(status, content.length);
    exchange.getResponseBody().write(content);
  }

  // Shapes follow ApiModels.StorageUsageResponse, IndexingJobResponse, and PipelineInfoResponse.
  static final String STORAGE = """
      {"s3UsedBytes":3500000,"s3LimitBytes":1000000000,"indexUsedBytes":12000,"indexLimitBytes":1000000000,
       "files":[
        {"key":"%1$shandbook.pdf","filename":"handbook.pdf","sizeBytes":2000000,"indexed":true,"indexable":true,
         "chunks":4,"indexedBytes":12000,"status":"COMPLETED","stage":"COMPLETED","errorMessage":null},
        {"key":"%1$scontract.docx","filename":"contract.docx","sizeBytes":1400000,"indexed":false,"indexable":true,
         "chunks":0,"indexedBytes":0,"status":"AWAITING_APPROVAL","stage":"REVIEW_PENDING","errorMessage":null},
        {"key":"%1$snotes.txt","filename":"notes.txt","sizeBytes":100000,"indexed":false,"indexable":true,
         "chunks":0,"indexedBytes":0,"status":"UPLOADED","stage":null,"errorMessage":null}]}
      """.formatted(UPLOADS);

  static final String JOB = """
      {"id":"%s","source":"%s","status":"%s","stage":"%s","chunks":0,"errorMessage":null,"jobType":"INDEX",
       "reviewFindings":%s,"screenedAt":%s,"submittedBy":"smoke-user","uploadedBy":"smoke-user",
       "uploadedAt":"2026-01-01T10:00:00Z","reviewedBy":null,"reviewedAt":null,"indexedDocumentId":null,
       "indexedAt":null,"attemptCount":0,"nextAttemptAt":null}
      """;

  static final String REVIEW_JOB = JOB.formatted(
      "aaaaaaaa-0000-0000-0000-000000000001", UPLOADS + "contract.docx", "AWAITING_APPROVAL", "REVIEW_PENDING",
      "\"[]\"", "\"2026-01-01T10:01:00Z\"");

  static final String QUEUED_JOB = JOB.formatted(
      "aaaaaaaa-0000-0000-0000-000000000002", UPLOADS + "notes.txt", "QUEUED", "QUEUED", "null", "null");

  // Shapes follow ApiModels.QueryResponse and AgentQueryResponse.
  static final String ANSWER = """
      "answer":"The maintenance window starts on Sunday at 02:00.",
      "sources":[{"documentId":"doc-1","source":"%shandbook.pdf","chunk":2,
                  "excerpt":"The quarterly maintenance window starts on Sunday at 02:00.",
                  "pageNumber":3,"statistics":{"physicalPages":4,"slideCount":3,"detectedPictures":0,"detectedTables":null,
                    "characters":100,"letters":70,"words":20}}],
      "executionMetadata":{"preset":"FAST","answerModelId":"<img src=x onerror=alert(1)>","plannerModelId":null,
                           "groundingModelId":"grounding-effective","answerCacheHit":true,
                           "diagnosticId":"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                           "traceId":"0123456789abcdef0123456789abcdef"}
      """.formatted(UPLOADS);

  static final String AGENT_TRACE = """
      "steps":[
       {"tool":"workspace-search","status":"completed","title":"Search workspace",
        "detail":"Planned query: maintenance window start. Executed in the bounded combined search run.",
        "durationMillis":12},
       {"tool":"answer","status":"completed","title":"Compose answer","detail":"Answered from 1 passage.",
        "durationMillis":3}],
      "maxSteps":5
      """;

  static final String PIPELINE_INFO = """
      {"provider":"Offline test mode","embeddingService":"Deterministic local embedding implementation",
       "embeddingModel":"hash-based test embeddings","embeddingDimensions":3584,
       "rerankService":"No external reranker call","rerankModel":"pass-through",
       "chatService":"No external chat LLM call","chatModel":"canned test response",
       "agentPlanner":"Deterministic local single-query planner · no provider calls",
       "agentTools":"Workspace hybrid search",
       "maxAgentSearches":3,"chatContextTokens":null,"agentPlannerContextTokens":null,
       "transcriptionService":"Unavailable in offline mode",
       "stages":[
        {"name":"Data preparation","packageName":"com.begics.rag.preparation","components":["Load","Split"]},
        {"name":"Retrieval","packageName":"com.begics.rag.retrieval","components":["Hybrid search"]},
        {"name":"Generation","packageName":"com.begics.rag.generation","components":["LLM"]}]}
      """;
}
