package com.begics.rag.api;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
@ConditionalOnProperty(name = "app.file-service.enabled", havingValue = "true")
public class HomeController {
  private static final String FILES_LOGIN_RETURN_ATTRIBUTE = "workspaceFilesLoginReturn";

  @GetMapping("/files/sign-in")
  public String signInForFiles(HttpServletRequest request) {
    request.getSession(true).setAttribute(FILES_LOGIN_RETURN_ATTRIBUTE, Boolean.TRUE);
    return "redirect:/oauth2/authorization/keycloak";
  }
}
