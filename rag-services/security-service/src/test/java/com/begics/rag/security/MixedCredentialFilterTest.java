package com.begics.rag.security;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class MixedCredentialFilterTest {
  @Test
  void detectsOnlyNonBlankBearerAndSessionCredentialCombinations() throws Exception {
    assertThat(MixedCredentialFilter.hasBearerAuthorization(null)).isFalse();
    assertThat(MixedCredentialFilter.hasBearerAuthorization("Basic token")).isFalse();
    assertThat(MixedCredentialFilter.hasBearerAuthorization("bearer token")).isTrue();
    assertThat(MixedCredentialFilter.hasBearerAuthorization("Bearer")).isFalse();

    for (Cookie[] cookies : new Cookie[][] {
        null,
        {new Cookie("OTHER", "value")},
        {new Cookie("SECURITYSESSION", " ")}
    }) {
      MockHttpServletRequest request = request(cookies);
      MockHttpServletResponse response = new MockHttpServletResponse();
      new MixedCredentialFilter().doFilter(request, response, new MockFilterChain());
      assertThat(response.getStatus()).isEqualTo(200);
    }

    MockHttpServletResponse blocked = new MockHttpServletResponse();
    new MixedCredentialFilter().doFilter(
        request(new Cookie[] {new Cookie("SECURITYSESSION", "session")}),
        blocked, new MockFilterChain());
    assertThat(blocked.getStatus()).isEqualTo(400);
  }

  private static MockHttpServletRequest request(Cookie[] cookies) {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.addHeader("Authorization", "Bearer token");
    if (cookies != null) request.setCookies(cookies);
    return request;
  }
}
