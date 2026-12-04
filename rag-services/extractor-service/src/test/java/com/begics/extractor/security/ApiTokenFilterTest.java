package com.begics.extractor.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ApiTokenFilterTest {
  private static final String TOKEN = "0123456789abcdef0123456789abcdef";

  @Test
  void requiresStrongToken() {
    assertThatThrownBy(() -> new ApiTokenFilter("")).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new ApiTokenFilter(null)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new ApiTokenFilter("short")).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void exemptsHealthProbesOnly() throws Exception {
    ApiTokenFilter filter = new ApiTokenFilter(TOKEN);
    for (String path : new String[] {"/actuator/health", "/actuator/health/liveness"}) {
      MockHttpServletResponse response = new MockHttpServletResponse();
      MockFilterChain chain = new MockFilterChain();
      filter.doFilter(new MockHttpServletRequest("GET", path), response, chain);
      assertThat(chain.getRequest()).isNotNull();
    }
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(new MockHttpServletRequest("GET", "/actuator/healthz"), response, new MockFilterChain());
    assertThat(response.getStatus()).isEqualTo(401);
    assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
  }
}
