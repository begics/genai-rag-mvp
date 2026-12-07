package com.begics.rag.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.begics.rag.admission.DemoAdmission;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class DemoAdmissionFilterTest {
  @SuppressWarnings("unchecked")
  private final ObjectProvider<DemoAdmission> provider = mock(ObjectProvider.class);
  private final DemoAdmission admission = mock(DemoAdmission.class);
  private final DemoAdmissionFilter filter = new DemoAdmissionFilter(provider);

  @AfterEach
  void clearContext() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void exemptsPageAuthenticationAndAllowsLogoutEvenWhenFull() throws Exception {
    when(provider.getIfAvailable()).thenReturn(admission);
    authenticate();
    for (String path : new String[] {"/api/me", "/api/csrf", "/api/limits", "/api/page-access", "/logout"}) {
      var request = request("GET", path);
      var response = new MockHttpServletResponse();
      filter.doFilter(request, response, (req, res) -> res.getWriter().write("allowed"));
      assertThat(response.getContentAsString()).isEqualTo("allowed");
    }
    verifyNoInteractions(admission);
  }

  @Test
  void returnsActionableCapacityErrorBeforeStreamingStarts() throws Exception {
    when(provider.getIfAvailable()).thenReturn(admission);
    authenticate();
    when(admission.acquire("alice", true)).thenThrow(
        new DemoAdmission.Rejected(429, 7, "Wait 7 seconds, then try again."));
    var response = new MockHttpServletResponse();
    filter.doFilter(request("POST", "/api/agent/query/stream"), response,
        (req, res) -> { throw new AssertionError("request should not run"); });
    assertThat(response.getStatus()).isEqualTo(429);
    assertThat(response.getHeader("Retry-After")).isEqualTo("7");
    assertThat(response.getContentAsString()).contains("Wait 7 seconds", "DEMO_LIMIT_REACHED");
  }

  @Test
  void releasesLeaseWhenTheRequestFails() throws Exception {
    when(provider.getIfAvailable()).thenReturn(admission);
    authenticate();
    var lease = mock(DemoAdmission.Lease.class);
    when(admission.acquire("alice", true)).thenReturn(lease);
    assertThatThrownBy(() -> filter.doFilter(request("POST", "/api/query"),
        new MockHttpServletResponse(), (req, res) -> { throw new ServletException("failed"); }))
        .isInstanceOf(ServletException.class);
    verify(lease).close();
  }

  @Test
  void failsClosedWhenTheStoreIsUnavailable() throws Exception {
    when(provider.getIfAvailable()).thenReturn(admission);
    authenticate();
    when(admission.acquire("alice", false)).thenThrow(new java.sql.SQLException("not for user"));
    var response = new MockHttpServletResponse();
    filter.doFilter(request("GET", "/api/storage"), response,
        (req, res) -> { throw new AssertionError("request should not run"); });
    assertThat(response.getStatus()).isEqualTo(503);
    assertThat(response.getContentAsString()).contains("cannot be checked", "retry").doesNotContain("not for user");
  }

  private static void authenticate() {
    SecurityContextHolder.getContext().setAuthentication(
        UsernamePasswordAuthenticationToken.authenticated("alice", "unused", java.util.List.of()));
  }

  private static MockHttpServletRequest request(String method, String path) {
    var request = new MockHttpServletRequest(method, path);
    request.setServletPath(path);
    return request;
  }
}
