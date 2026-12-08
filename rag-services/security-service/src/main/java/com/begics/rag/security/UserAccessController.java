package com.begics.rag.security;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class UserAccessController {
  @GetMapping("/security/me")
  public UserResponse me(Authentication authentication) {
    return new UserResponse(
        authentication.getName(),
        authentication.getAuthorities().stream()
            .map(authority -> authority.getAuthority())
            .sorted()
            .toList());
  }

  @GetMapping("/security/page-access")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void pageAccess() {}

  public record UserResponse(String subject, List<String> authorities) {}
}
