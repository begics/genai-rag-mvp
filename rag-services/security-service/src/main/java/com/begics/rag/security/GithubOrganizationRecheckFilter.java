package com.begics.rag.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** Ends a GitHub-brokered session once the user is no longer an active organization member. */
public class GithubOrganizationRecheckFilter extends OncePerRequestFilter {
  static final String TOKEN_ATTRIBUTE = GithubOrganizationRecheckFilter.class.getName() + ".token";
  static final String CHECKED_AT_ATTRIBUTE =
      GithubOrganizationRecheckFilter.class.getName() + ".checkedAt";

  private final GithubOrganizationAdmission admission;
  private final Clock clock;

  public GithubOrganizationRecheckFilter(GithubOrganizationAdmission admission, Clock clock) {
    this.admission = admission;
    this.clock = clock;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    var session = request.getSession(false);
    if (admission.enabled() && session != null
        && session.getAttribute(TOKEN_ATTRIBUTE) instanceof String token) {
      long now = clock.millis();
      Object checkedAt = session.getAttribute(CHECKED_AT_ATTRIBUTE);
      long last = checkedAt instanceof Long value ? value : 0L;
      if (now - last >= admission.recheckInterval().toMillis()) {
        if (admission.isActiveMember(token)) {
          session.setAttribute(CHECKED_AT_ATTRIBUTE, now);
        } else {
          session.invalidate();
          SecurityContextHolder.clearContext();
        }
      }
    }
    chain.doFilter(request, response);
  }
}
