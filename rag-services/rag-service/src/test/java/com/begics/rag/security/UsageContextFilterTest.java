package com.begics.rag.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.observability.UsageContext;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class UsageContextFilterTest {
  private final UsageContextFilter filter = new UsageContextFilter();

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void scopesValidAdminContextToRequest() throws Exception {
    UUID run = UUID.randomUUID();
    var request = request(run.toString(), "rag-live");
    var response = new MockHttpServletResponse();
    authenticate("ROLE_ADMIN");
    filter.doFilter(request, response, (ignoredRequest, ignoredResponse) ->
        assertThat(UsageContext.current()).isEqualTo(new UsageContext(run, "rag-live")));
    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(UsageContext.current()).isNull();
  }

  @Test
  void rejectsOrdinaryUsersAndMalformedContext() throws Exception {
    authenticate("ROLE_USER");
    var forbidden = new MockHttpServletResponse();
    filter.doFilter(request(UUID.randomUUID().toString(), "rag-live"), forbidden,
        (request, response) -> { throw new AssertionError("request should not run"); });
    assertThat(forbidden.getStatus()).isEqualTo(403);

    authenticate("ROLE_ADMIN");
    var invalid = new MockHttpServletResponse();
    filter.doFilter(request("not-a-uuid", "rag-live"), invalid,
        (request, response) -> { throw new AssertionError("request should not run"); });
    assertThat(invalid.getStatus()).isEqualTo(400);
  }

  @Test
  void rejectsASuiteWithoutARunId() throws Exception {
    authenticate("ROLE_ADMIN");
    var response = new MockHttpServletResponse();
    filter.doFilter(request(null, "rag-live"), response,
        (request, ignored) -> { throw new AssertionError("request should not run"); });
    assertThat(response.getStatus()).isEqualTo(400);
  }

  private static void authenticate(String role) {
    SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("test", "n/a", role));
  }

  private static MockHttpServletRequest request(String run, String suite) {
    var request = new MockHttpServletRequest("GET", "/api/query");
    request.setServletPath("/api/query");
    if (run != null) request.addHeader("X-Rag-Usage-Run", run);
    request.addHeader("X-Rag-Usage-Suite", suite);
    return request;
  }
}
