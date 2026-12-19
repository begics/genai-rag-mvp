package com.begics.rag.api;

import org.springframework.security.core.Authentication;

/** Paper import (and therefore paper suggestions) is limited to accounts with full access. */
final class PaperImportAccess {
  private PaperImportAccess() {}

  static boolean allowed(Authentication authentication) {
    return authentication != null && authentication.getAuthorities().stream()
        .anyMatch(authority -> "ROLE_FULL_ACCESS".equals(authority.getAuthority()));
  }
}
