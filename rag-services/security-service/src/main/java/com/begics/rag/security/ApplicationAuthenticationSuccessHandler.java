package com.begics.rag.security;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;

public class ApplicationAuthenticationSuccessHandler implements AuthenticationSuccessHandler {
  private final AuthenticationSuccessHandler defaultHandler =
      new SavedRequestAwareAuthenticationSuccessHandler();

  @Override
  public void onAuthenticationSuccess(
      HttpServletRequest request, HttpServletResponse response, Authentication authentication)
      throws IOException, ServletException {
    var session = request.getSession(false);
    boolean fullAccess = authentication.getAuthorities().stream()
        .anyMatch(authority -> "ROLE_FULL_ACCESS".equals(authority.getAuthority()));
    if (!fullAccess) {
      if (session != null) {
        session.removeAttribute(SignInReturnPath.SESSION_ATTRIBUTE);
      }
      new org.springframework.security.web.savedrequest.HttpSessionRequestCache()
          .removeRequest(request, response);
      response.sendRedirect(request.getContextPath() + "/assistant");
      return;
    }
    if (session != null) {
      Object returnKey = session.getAttribute(SignInReturnPath.SESSION_ATTRIBUTE);
      if (returnKey instanceof String key) {
        session.removeAttribute(SignInReturnPath.SESSION_ATTRIBUTE);
        response.sendRedirect(request.getContextPath() + SignInReturnPath.pathFor(key));
        return;
      }
    }
    defaultHandler.onAuthenticationSuccess(request, response, authentication);
  }
}
