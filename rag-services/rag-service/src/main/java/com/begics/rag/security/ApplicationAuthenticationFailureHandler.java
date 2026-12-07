package com.begics.rag.security;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;

public class ApplicationAuthenticationFailureHandler implements AuthenticationFailureHandler {
  @Override
  public void onAuthenticationFailure(
      HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
      throws IOException, ServletException {
    var session = request.getSession(false);
    String returnPath = "/";
    if (session != null) {
      Object returnKey = session.getAttribute(SignInReturnPath.SESSION_ATTRIBUTE);
      if (returnKey instanceof String key) {
        returnPath = SignInReturnPath.pathFor(key);
      }
      session.removeAttribute(SignInReturnPath.SESSION_ATTRIBUTE);
    }
    response.sendRedirect(request.getContextPath() + returnPath + "?login=failed");
  }
}
