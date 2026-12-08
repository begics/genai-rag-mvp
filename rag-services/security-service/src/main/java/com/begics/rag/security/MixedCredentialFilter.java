package com.begics.rag.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

public final class MixedCredentialFilter extends OncePerRequestFilter {
  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String authorization = request.getHeader("Authorization");
    if (hasBearerAuthorization(authorization) && hasSessionCookie(request)) {
      response.sendError(HttpServletResponse.SC_BAD_REQUEST,
          "Bearer authorization cannot be combined with a browser session");
      return;
    }
    filterChain.doFilter(request, response);
  }

  static boolean hasBearerAuthorization(String authorization) {
    return authorization != null
        && authorization.regionMatches(true, 0, "Bearer ", 0, 7);
  }

  private static boolean hasSessionCookie(HttpServletRequest request) {
    Cookie[] cookies = request.getCookies();
    if (cookies == null) {
      return false;
    }
    for (Cookie cookie : cookies) {
      if ("SECURITYSESSION".equals(cookie.getName()) && !cookie.getValue().isBlank()) {
        return true;
      }
    }
    return false;
  }
}
