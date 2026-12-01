package com.begics.rag.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import jakarta.servlet.FilterChain;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class InternalServiceAuthFilterTest {
  @Test
  void rejectsInternalRequestsWhenTheServiceTokenIsNotConfigured() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/indexing/document");
    request.setServletPath("/internal/indexing/document");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    new InternalServiceAuthFilter("").doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(503);
    org.mockito.Mockito.verifyNoInteractions(chain);
  }

  @Test
  void rejectsMissingOrIncorrectServiceTokens() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/indexing/document");
    request.setServletPath("/internal/indexing/document");
    request.addHeader("Authorization", "Bearer wrong-token");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    new InternalServiceAuthFilter("expected-token").doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(401);
    org.mockito.Mockito.verifyNoInteractions(chain);
  }

  @Test
  void acceptsTheConfiguredServiceTokenOnlyForInternalRoutes() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/indexing/document");
    request.setServletPath("/internal/indexing/document");
    request.addHeader("Authorization", "Bearer expected-token");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    new InternalServiceAuthFilter("expected-token").doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(200);
    verify(chain).doFilter(request, response);
  }
}
