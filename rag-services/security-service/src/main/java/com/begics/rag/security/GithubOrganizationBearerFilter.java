package com.begics.rag.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/** Enforces GitHub organization admission for brokered bearer-token requests. */
public class GithubOrganizationBearerFilter extends OncePerRequestFilter {
  private final GithubOrganizationAdmission admission;

  public GithubOrganizationBearerFilter(GithubOrganizationAdmission admission) {
    this.admission = admission;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    var authentication = SecurityContextHolder.getContext().getAuthentication();
    if (admission.enabled() && authentication instanceof JwtAuthenticationToken jwtAuthentication) {
      var token = jwtAuthentication.getToken();
      if ("broker".equals(token.getClaim("rag_authentication_origin"))) {
        String identity = token.getIssuer() + "|" + token.getSubject();
        if (!admission.isAdmitted(identity, token.getTokenValue())) {
          SecurityContextHolder.clearContext();
          response.sendError(HttpStatus.FORBIDDEN.value());
          return;
        }
      }
    }
    chain.doFilter(request, response);
  }
}
