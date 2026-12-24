package com.begics.rag.operating;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Enforces the operating mode on API requests. Reads are always served; so are the admin routes, so an operator can
 * switch back, and the CSRF token and feedback, which call no model. A refused request gets 503 with the reason.
 */
@Component
public class OperatingModeFilter extends OncePerRequestFilter {
  private static final Set<String> READS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");
  private static final Pattern ALWAYS = Pattern.compile("^/api/(ops/.*|csrf|feedback)$");
  private static final Pattern CHANGES_CONTENT = Pattern.compile(
      "^/api/(uploads(/.*)?|indexing-jobs(/.*)?|catalog/.*|documents/.*|self-improvement/.*)$");

  private final org.springframework.beans.factory.ObjectProvider<OperatingModeStore> modes;

  /** Without a store (a web test slice has no database) every request is served. */
  @org.springframework.beans.factory.annotation.Autowired
  public OperatingModeFilter(org.springframework.beans.factory.ObjectProvider<OperatingModeStore> modes) {
    this.modes = modes;
  }

  OperatingModeFilter(OperatingModeStore modes) {
    this(new org.springframework.beans.factory.support.StaticListableBeanFactory(
        java.util.Map.of("operatingModeStore", modes)).getBeanProvider(OperatingModeStore.class));
  }

  /** Whether the mode refuses this request; MCP uses it so its catalog tool follows the same rule. */
  public static boolean refused(OperatingMode mode, String method, String path) {
    if (path == null || !path.startsWith("/api/") || READS.contains(method) || ALWAYS.matcher(path).matches()) {
      return false;
    }
    return switch (mode) {
      case NORMAL, WARN -> false;
      case READ_ONLY -> CHANGES_CONTENT.matcher(path).matches();
      case SUSPENDED -> true;
    };
  }

  public static String message(OperatingModeStore.State state) {
    String reason = state.reason() == null ? "" : " Reason: " + state.reason();
    return (state.mode() == OperatingMode.SUSPENDED
        ? "The operator has suspended the service; nothing is sent to the AI models or outside services."
        : "The operator has made the service read-only; uploads, imports, catalog searches and indexing are paused.")
        + reason;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    OperatingModeStore store = modes.getIfAvailable();
    OperatingModeStore.State state = store == null ? null : store.current();
    if (state == null || !refused(state.mode(), request.getMethod(), request.getRequestURI())) {
      chain.doFilter(request, response);
      return;
    }
    response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
    response.setContentType("application/json");
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    response.setHeader("Retry-After", "300");
    String message = message(state).replace("\\", "\\\\").replace("\"", "\\\"");
    response.getWriter().write("{\"status\":503,\"code\":\"OPERATING_MODE_" + state.mode().name()
        + "\",\"message\":\"" + message + "\"}");
  }
}
