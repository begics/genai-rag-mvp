package com.begics.rag.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
public class HomeController {
  @GetMapping({"/sign-in", "/files/sign-in"})
  public String signIn(
      @RequestParam(name = "returnTo", required = false) String returnTo,
      HttpServletRequest request) {
    String filesSignInPath = request.getContextPath() + "/files/sign-in";
    String defaultReturnTo = filesSignInPath.equals(request.getRequestURI()) ? "files" : "assistant";
    String requestedReturnTo = returnTo == null ? defaultReturnTo : returnTo;
    String returnKey = switch (requestedReturnTo) {
      case "assistant", "files", "ops", "mockup-answer-notebook", "mockup-search-library",
          "mockup-evidence-review-desk" -> requestedReturnTo;
      default -> "assistant";
    };
    request.getSession(true).setAttribute(SignInReturnPath.SESSION_ATTRIBUTE, returnKey);
    return "redirect:/oauth2/authorization/keycloak";
  }
}
