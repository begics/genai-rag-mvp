package com.begics.rag.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.security.web.csrf.InvalidCsrfTokenException;
import org.springframework.security.web.csrf.MissingCsrfTokenException;

class ApiProblemResponsesTest {
  private final MockHttpServletRequest request = new MockHttpServletRequest();

  @Test
  void anUnauthenticatedRequestGetsAJsonProblemWithAReference() throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();

    ApiProblemResponses.AUTHENTICATION_REQUIRED.commence(
        request, response, new InsufficientAuthenticationException("no credentials"));

    assertThat(response.getStatus()).isEqualTo(401);
    assertThat(response.getContentType()).startsWith("application/problem+json");
    assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    String errorId = response.getHeader("X-Error-ID");
    assertThat(response.getContentAsString()).isEqualTo(
        "{\"status\":401,\"code\":\"AUTHENTICATION_REQUIRED\","
            + "\"detail\":\"Your session has expired. Sign in again.\","
            + "\"message\":\"Your session has expired. Sign in again.\",\"errorId\":\"" + errorId + "\"}");
  }

  @Test
  void aDeniedRequestSaysSoAndACsrfFailureSaysToReloadThePage() throws Exception {
    MockHttpServletResponse denied = new MockHttpServletResponse();
    ApiProblemResponses.ACCESS_DENIED.handle(request, denied, new AccessDeniedException("no"));
    MockHttpServletResponse missing = new MockHttpServletResponse();
    ApiProblemResponses.ACCESS_DENIED.handle(request, missing, new MissingCsrfTokenException(null));
    MockHttpServletResponse stale = new MockHttpServletResponse();
    ApiProblemResponses.ACCESS_DENIED.handle(request, stale, new InvalidCsrfTokenException(
        new DefaultCsrfToken("X-XSRF-TOKEN", "_csrf", "expected"), "actual"));

    assertThat(denied.getStatus()).isEqualTo(403);
    assertThat(denied.getContentAsString()).contains("\"code\":\"ACCESS_DENIED\"")
        .contains("\"message\":\"You do not have permission for this action.\"");
    for (MockHttpServletResponse csrf : new MockHttpServletResponse[] {missing, stale}) {
      assertThat(csrf.getStatus()).isEqualTo(403);
      assertThat(csrf.getContentAsString()).contains("\"code\":\"ACCESS_DENIED\"")
          .contains("Reload the page and try again.");
    }
  }

  @Test
  void everyRejectionHasItsOwnReference() throws Exception {
    MockHttpServletResponse first = new MockHttpServletResponse();
    MockHttpServletResponse second = new MockHttpServletResponse();
    ApiProblemResponses.ACCESS_DENIED.handle(request, first, new AccessDeniedException("no"));
    ApiProblemResponses.ACCESS_DENIED.handle(request, second, new AccessDeniedException("no"));

    assertThat(first.getHeader("X-Error-ID")).isNotEqualTo(second.getHeader("X-Error-ID"));
  }
}
