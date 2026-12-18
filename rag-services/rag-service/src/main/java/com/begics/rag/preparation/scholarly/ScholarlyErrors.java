package com.begics.rag.preparation.scholarly;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class ScholarlyErrors {
  private ScholarlyErrors() {}

  static ResponseStatusException licenseRefused(String reported) {
    String shown = reported == null || reported.isBlank()
        ? "none given"
        : reported.strip().substring(0, Math.min(reported.strip().length(), 120));
    return new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,
        "This paper's licence is missing or not on the allowed list, so it was not imported (licence: "
            + shown + ")");
  }
}
