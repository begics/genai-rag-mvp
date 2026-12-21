package com.begics.rag.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

class AuditFilterTest {
  private final AuditTrail trail = mock(AuditTrail.class);
  private final AuditFilter filter = new AuditFilter(trail);

  @AfterEach
  void clear() {
    SecurityContextHolder.clearContext();
  }

  private static void signIn(String name) {
    var authentication = new TestingAuthenticationToken(name, "n/a", "ROLE_USER");
    authentication.setAuthenticated(true);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  @Test
  void auditsChangesAndReadsOfOriginalsButNotPolling() {
    assertThat(AuditFilter.audited("POST", "/api/query")).isTrue();
    assertThat(AuditFilter.audited("DELETE", "/api/uploads")).isTrue();
    assertThat(AuditFilter.audited("GET", "/api/documents/123/original")).isTrue();
    assertThat(AuditFilter.audited("GET", "/api/documents/123/content")).isTrue();
    assertThat(AuditFilter.audited("GET", "/api/ops/audit")).isTrue();
    assertThat(AuditFilter.audited("GET", "/api/storage")).isFalse();
    assertThat(AuditFilter.audited("GET", "/api/indexing-jobs")).isFalse();
    assertThat(AuditFilter.audited("POST", "/api/csrf")).isFalse();
    assertThat(AuditFilter.audited("POST", "/actuator/health")).isFalse();
  }

  @Test
  void recordsWhoWhereWhatAndTheStatusAfterTheRequest() throws Exception {
    signIn("alice");
    var request = new MockHttpServletRequest("POST", "/api/uploads");
    request.addHeader("X-Workspace-ID", "11111111-2222-3333-4444-555555555555");
    var response = new MockHttpServletResponse();
    response.setStatus(201);

    filter.doFilter(request, response, new MockFilterChain());

    verify(trail).append("alice", "11111111-2222-3333-4444-555555555555", "POST", "/api/uploads", 201);
  }

  @Test
  void aWorkspaceHeaderThatIsNotAnIdIsNotStored() throws Exception {
    signIn("alice");
    var request = new MockHttpServletRequest("POST", "/api/query");
    request.addHeader("X-Workspace-ID", "'; drop table x; --");

    filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

    verify(trail).append("alice", null, "POST", "/api/query", 200);
  }

  @Test
  void anonymousRequestsAndPollingAreNotRecorded() throws Exception {
    SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken("key", "anonymousUser",
        AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
    filter.doFilter(new MockHttpServletRequest("POST", "/api/query"), new MockHttpServletResponse(),
        new MockFilterChain());
    signIn("alice");
    filter.doFilter(new MockHttpServletRequest("GET", "/api/storage"), new MockHttpServletResponse(),
        new MockFilterChain());

    verifyNoInteractions(trail);
  }

  @Test
  void aFailureToRecordNeverFailsTheRequest() throws Exception {
    signIn("alice");
    doThrow(new IllegalStateException("database down")).when(trail)
        .append(anyString(), any(), anyString(), anyString(), anyInt());
    var response = new MockHttpServletResponse();

    filter.doFilter(new MockHttpServletRequest("POST", "/api/query"), response, new MockFilterChain());

    assertThat(response.getStatus()).isEqualTo(200);
  }
}
