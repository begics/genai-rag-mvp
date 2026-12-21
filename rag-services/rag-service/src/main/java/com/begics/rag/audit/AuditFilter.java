package com.begics.rag.audit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Records every state-changing API request and every read of document originals and passages in the audit trail:
 * who, which workspace, which method and path, and the response status. Never the body, so no question text or
 * document content. Anonymous requests are not recorded. A failure to record is logged and never fails the request.
 */
@Component
public class AuditFilter extends OncePerRequestFilter {
  private static final Logger log = LoggerFactory.getLogger(AuditFilter.class);
  private static final Set<String> READS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");
  private static final Pattern AUDITED_READ = Pattern.compile(
      "^/api/(documents/[^/]+/(original|content)|ops/audit|feedback/golden-draft)$");
  private static final Pattern WORKSPACE = Pattern.compile("[0-9a-fA-F-]{36}");

  private final org.springframework.beans.factory.ObjectProvider<AuditTrail> trails;

  /** Without an audit trail (a web test slice has no database) requests pass unrecorded. */
  @org.springframework.beans.factory.annotation.Autowired
  public AuditFilter(org.springframework.beans.factory.ObjectProvider<AuditTrail> trails) {
    this.trails = trails;
  }

  AuditFilter(AuditTrail trail) {
    this(new org.springframework.beans.factory.support.StaticListableBeanFactory(
        java.util.Map.of("auditTrail", trail)).getBeanProvider(AuditTrail.class));
  }

  static boolean audited(String method, String path) {
    if (path == null || !path.startsWith("/api/") || path.equals("/api/csrf")) return false;
    return !READS.contains(method) || AUDITED_READ.matcher(path).matches();
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    try {
      chain.doFilter(request, response);
    } finally {
      String path = request.getRequestURI();
      Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
      AuditTrail trail = trails.getIfAvailable();
      if (trail != null && audited(request.getMethod(), path) && authentication != null
          && authentication.isAuthenticated()
          && !"anonymousUser".equals(authentication.getName())) {
        String workspace = request.getHeader("X-Workspace-ID");
        try {
          trail.append(authentication.getName(),
              workspace != null && WORKSPACE.matcher(workspace).matches() ? workspace : null,
              request.getMethod(), path, response.getStatus());
        } catch (RuntimeException failure) {
          log.warn("Could not record an audit event ({})", failure.getClass().getSimpleName());
        }
      }
    }
  }
}
