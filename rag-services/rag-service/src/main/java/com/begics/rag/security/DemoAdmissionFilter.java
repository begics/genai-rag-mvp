package com.begics.rag.security;

import com.begics.rag.admission.DemoAdmission;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.SQLException;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

final class DemoAdmissionFilter extends OncePerRequestFilter {
  private static final Logger log = LoggerFactory.getLogger(DemoAdmissionFilter.class);
  private static final Set<String> EXEMPT = Set.of("/api/me", "/api/csrf", "/api/limits", "/api/page-access");
  private static final Set<String> QUESTIONS = Set.of(
      "/api/query", "/api/query/stream", "/api/agent/query", "/api/agent/query/stream");
  private final ObjectProvider<DemoAdmission> admission;

  DemoAdmissionFilter(ObjectProvider<DemoAdmission> admission) {
    this.admission = admission;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    DemoAdmission guard = admission.getIfAvailable();
    var authentication = SecurityContextHolder.getContext().getAuthentication();
    String path = request.getServletPath();
    if (guard == null || !path.startsWith("/api/") || EXEMPT.contains(path)
        || authentication == null || !authentication.isAuthenticated()
        || authentication instanceof AnonymousAuthenticationToken) {
      chain.doFilter(request, response);
      return;
    }
    DemoAdmission.Lease lease;
    try {
      lease = guard.acquire(authentication.getName(), "POST".equals(request.getMethod()) && QUESTIONS.contains(path));
    } catch (DemoAdmission.Rejected rejected) {
      error(response, rejected.status(), rejected.retrySeconds(), rejected.getMessage());
      return;
    } catch (SQLException | org.springframework.dao.DataAccessException exception) {
      log.error("Demo admission store unavailable", exception);
      error(response, 503, 30, "Demo capacity cannot be checked right now. Wait and retry; "
          + "contact the demo operator if the problem persists.");
      return;
    }
    try (lease) {
      chain.doFilter(request, response);
    }
  }

  private static void error(HttpServletResponse response, int status, int retrySeconds, String detail)
      throws IOException {
    response.setStatus(status);
    response.setHeader("Retry-After", Integer.toString(retrySeconds));
    response.setHeader("Cache-Control", "no-store");
    response.setContentType("application/problem+json");
    response.setCharacterEncoding("UTF-8");
    response.getWriter().write("{\"status\":" + status + ",\"code\":\"DEMO_LIMIT_REACHED\",\"detail\":\""
        + detail + "\"}");
  }
}
