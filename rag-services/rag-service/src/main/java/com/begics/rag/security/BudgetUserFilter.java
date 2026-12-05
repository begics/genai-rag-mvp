package com.begics.rag.security;

import com.begics.rag.observability.BudgetUserContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

final class BudgetUserFilter extends OncePerRequestFilter {
  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    String user = authentication != null && authentication.isAuthenticated()
        && !(authentication instanceof AnonymousAuthenticationToken) ? authentication.getName() : null;
    try (var ignored = BudgetUserContext.open(user)) {
      chain.doFilter(request, response);
    }
  }
}
