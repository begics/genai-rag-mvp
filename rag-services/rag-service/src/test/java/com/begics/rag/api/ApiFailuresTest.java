package com.begics.rag.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.failure.CapacityExceededException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class ApiFailuresTest {
  @Test
  void exposesActionableCapacityMessage() {
    var failure = ApiFailures.describe(new CapacityExceededException("The AI service is busy. Try again shortly."), 503);
    assertThat(failure.get("message")).isEqualTo("The AI service is busy. Try again shortly.");
  }

  @Test
  void doesNotExposeArbitraryServerErrorReasons() {
    var failure = ApiFailures.describe(new ResponseStatusException(
        HttpStatus.SERVICE_UNAVAILABLE, "sensitive upstream detail"), 503);
    assertThat(failure.get("message")).doesNotHaveToString("sensitive upstream detail");
  }
}
