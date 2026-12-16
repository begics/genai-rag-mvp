package com.begics.rag.security;

import com.begics.rag.observability.UsageContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

final class UsageContextFilter extends OncePerRequestFilter {
  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String run = request.getHeader("X-Rag-Usage-Run");
    String suite = request.getHeader("X-Rag-Usage-Suite");
    if (run == null && suite == null) {
      chain.doFilter(request, response);
      return;
    }
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (!request.getServletPath().startsWith("/api/") || authentication == null
        || !authentication.isAuthenticated() || authentication.getAuthorities().stream()
            .noneMatch(authority -> authority.getAuthority().equals("ROLE_ADMIN"))) {
      response.sendError(HttpServletResponse.SC_FORBIDDEN);
      return;
    }
    UsageContext usage;
    try {
      if (run == null) {
        throw new IllegalArgumentException("Missing usage run ID");
      }
      UUID id = UUID.fromString(run);
      if (!id.toString().equalsIgnoreCase(run)) {
        throw new IllegalArgumentException("Invalid usage run ID");
      }
      usage = new UsageContext(id, suite);
    } catch (IllegalArgumentException exception) {
      response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid usage context");
      return;
    }
    try (var ignored = usage.makeCurrent()) {
      chain.doFilter(request, response);
    }
  }
}
