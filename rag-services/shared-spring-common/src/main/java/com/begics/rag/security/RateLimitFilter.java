package com.begics.rag.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

public class RateLimitFilter extends OncePerRequestFilter {
  private static final long WINDOW_MILLIS = 60_000;
  private static final int MAX_TRACKED_CLIENTS = 10_000;
  private static final int GLOBAL_LIMIT = 300;
  private static final Pattern INDEXING_JOB_ACTION =
      Pattern.compile("^/api/indexing-jobs/[^/]+/(approve|reject)$");
  private static final Pattern INDEXING_JOB_CANCEL = Pattern.compile("^/api/indexing-jobs/[^/]+/cancel$");
  // Routes that start paid provider work.
  private static final java.util.Set<String> PAID_ROUTES =
      java.util.Set.of("/api/ops/ragas/jobs", "/api/ops/evaluations", "/api/self-improvement/cycle",
          // Up to twelve grounding checks per draft.
          "/api/drafts/verify");
  private static final java.util.Set<String> WRITE_ROUTES = java.util.Set.of("/api/workspaces", "/api/feedback");
  private static final Pattern INDEXING_JOB =
      Pattern.compile("^/api/indexing-jobs/[^/]+$");

  private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
  private final AtomicLong requests = new AtomicLong();
  private final AtomicLong lastSweptWindow = new AtomicLong(-1);
  private final Clock clock;
  private final int agentQueryLimit;

  public RateLimitFilter() {
    this(Clock.systemUTC(), 30);
  }

  RateLimitFilter(Clock clock) {
    this(clock, 30);
  }

  public RateLimitFilter(Clock clock, int agentQueryLimit) {
    if (agentQueryLimit < 1) {
      throw new IllegalArgumentException("Agent query rate limit must be positive");
    }
    this.clock = clock;
    this.agentQueryLimit = agentQueryLimit;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String routeTemplate = routeTemplate(request.getMethod(), request.getRequestURI());
    int limit = limitFor(request.getMethod(), routeTemplate);
    long now = clock.millis();
    long windowStart = now / WINDOW_MILLIS * WINDOW_MILLIS;
    // Sweep expired windows when a new window starts and every 128 requests. Sweeping on every request while the
    // table is full would scan it each time without removing anything (all entries belong to the current window).
    long swept = lastSweptWindow.get();
    if ((swept != windowStart && lastSweptWindow.compareAndSet(swept, windowStart))
        || requests.incrementAndGet() % 128 == 0) {
      windows.entrySet().removeIf(entry -> entry.getValue().startMillis() + WINDOW_MILLIS <= now);
    }
    String client = request.getRemoteAddr();
    // The route limit is checked first, so a refused retry of a paid route does not use up the global budget.
    boolean routeAllowed = limit <= 0 || allow(
        client + ':' + request.getMethod().toUpperCase(java.util.Locale.ROOT) + ':' + routeTemplate,
        windowStart, limit);
    if (!routeAllowed || !allow(client + ":all", windowStart, GLOBAL_LIMIT)) {
      long retrySeconds = Math.max(1, (windowStart + WINDOW_MILLIS - now + 999) / 1000);
      response.setHeader("Retry-After", Long.toString(retrySeconds));
      response.setHeader("Cache-Control", "no-store");
      response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
      response.setContentType("application/problem+json");
      response.setCharacterEncoding("UTF-8");
      String errorId = java.util.UUID.randomUUID().toString();
      String message = "Too many requests. Wait " + retrySeconds + " seconds, then try again.";
      response.setHeader("X-Error-ID", errorId);
      logger.info("API failure reference=" + errorId + " status=429 code=RATE_LIMITED");
      response.getWriter().write("{\"status\":429,\"code\":\"RATE_LIMITED\","
          + "\"detail\":\"" + message + "\",\"message\":\"" + message + "\","
          + "\"errorId\":\"" + errorId + "\",\"retryAfterSeconds\":" + retrySeconds + "}");
      return;
    }
    chain.doFilter(request, response);
  }

  private boolean allow(String key, long windowStart, int limit) {
    boolean[] allowed = {false};
    windows.compute(key, (ignored, current) -> {
      if (current == null && windows.size() >= MAX_TRACKED_CLIENTS) {
        // Full: admit without tracking rather than refusing every new client for the rest of the window.
        allowed[0] = true;
        return null;
      }
      if (current == null || current.startMillis() != windowStart) {
        allowed[0] = true;
        return new Window(windowStart, 1);
      }
      if (current.count() < limit) {
        allowed[0] = true;
        return new Window(windowStart, current.count() + 1);
      }
      return current;
    });
    return allowed[0];
  }

  private static String routeTemplate(String method, String path) {
    // The streamed variants run the same paid work, so they share the plain route's budget.
    if ("POST".equalsIgnoreCase(method)
        && ("/api/query/stream".equals(path) || "/api/agent/query/stream".equals(path))) {
      return path.substring(0, path.length() - "/stream".length());
    }
    if ("POST".equalsIgnoreCase(method) && INDEXING_JOB_ACTION.matcher(path).matches()) {
      if (path.endsWith("/approve")) {
        return "/api/indexing-jobs/{id}/approve";
      }
      return "/api/indexing-jobs/{id}/reject";
    }
    if ("POST".equalsIgnoreCase(method) && INDEXING_JOB_CANCEL.matcher(path).matches()) {
      return "/api/indexing-jobs/{id}/cancel";
    }
    if (INDEXING_JOB.matcher(path).matches()) {
      return "/api/indexing-jobs/{id}";
    }
    return path;
  }

  private int limitFor(String method, String path) {
    if (!path.startsWith("/api/")) {
      return 0;
    }
    if ("POST".equalsIgnoreCase(method) && ("/api/query".equals(path) || "/api/mcp".equals(path))) {
      return 30;
    }
    if ("POST".equalsIgnoreCase(method) && "/api/agent/query".equals(path)) {
      return agentQueryLimit;
    }
    if ("POST".equalsIgnoreCase(method) && "/api/documents/reindex-embeddings".equals(path)) {
      return 2;
    }
    if ("POST".equalsIgnoreCase(method) && ("/api/uploads".equals(path)
        || "/api/uploads/batch".equals(path)
        // Paper imports also make outbound requests and download up to the upload limit.
        || "/api/uploads/arxiv".equals(path)
        || "/api/uploads/doi".equals(path)
        || "/api/uploads/catalog-text".equals(path)
        // Each catalog search asks up to 28 outside catalogs.
        || "/api/catalog/search/stream".equals(path)
        || path.equals("/api/indexing-jobs")
        || path.equals("/api/indexing-jobs/s3"))) {
      return 10;
    }
    if ("POST".equalsIgnoreCase(method) && INDEXING_JOB_ACTION.matcher(path).matches()) {
      return 10;
    }
    if ("POST".equalsIgnoreCase(method) && PAID_ROUTES.contains(path)) {
      return 10;
    }
    // Writes that are not paid but are easy to repeat by mistake or by script.
    if (("POST".equalsIgnoreCase(method) && (WRITE_ROUTES.contains(path)
        || "/api/indexing-jobs/{id}/cancel".equals(path)))
        || ("DELETE".equalsIgnoreCase(method) && "/api/uploads".equals(path))) {
      return 30;
    }
    if ("GET".equalsIgnoreCase(method)
        && (path.equals("/api/indexing-jobs") || INDEXING_JOB.matcher(path).matches())) {
      return 120;
    }
    if ("GET".equalsIgnoreCase(method) && "/api/csrf".equals(path)) {
      return 60;
    }
    return 0;
  }

  private record Window(long startMillis, int count) {}
}
