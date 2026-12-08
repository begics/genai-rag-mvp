package com.begics.rag.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;

class GithubOrganizationRecheckFilterTest {
  private final GithubOrganizationAdmission admission = mock(GithubOrganizationAdmission.class);
  private final long[] now = {1_000_000L};
  private final Clock clock = new Clock() {
    @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
    @Override public Clock withZone(java.time.ZoneId zone) { return this; }
    @Override public Instant instant() { return Instant.ofEpochMilli(now[0]); }
  };
  private GithubOrganizationRecheckFilter filter;
  private MockHttpSession session;
  private MockHttpServletRequest request;

  @BeforeEach
  void setUp() {
    when(admission.enabled()).thenReturn(true);
    when(admission.recheckInterval()).thenReturn(Duration.ofMinutes(15));
    filter = new GithubOrganizationRecheckFilter(admission, clock);
    session = new MockHttpSession();
    session.setAttribute(GithubOrganizationRecheckFilter.TOKEN_ATTRIBUTE, "gho");
    session.setAttribute(GithubOrganizationRecheckFilter.CHECKED_AT_ATTRIBUTE, now[0]);
    request = new MockHttpServletRequest();
    request.setSession(session);
  }

  private void run() throws Exception {
    filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
  }

  @Test
  void skipsCheckWithinInterval() throws Exception {
    now[0] += Duration.ofMinutes(14).toMillis();
    run();
    verify(admission, never()).isActiveMember("gho");
    assertThat(session.isInvalid()).isFalse();
  }

  @Test
  void keepsSessionOfMemberAfterInterval() throws Exception {
    now[0] += Duration.ofMinutes(16).toMillis();
    when(admission.isActiveMember("gho")).thenReturn(true);
    run();
    assertThat(session.isInvalid()).isFalse();
    assertThat(session.getAttribute(GithubOrganizationRecheckFilter.CHECKED_AT_ATTRIBUTE))
        .isEqualTo(now[0]);
  }

  @Test
  void endsSessionOfRemovedMember() throws Exception {
    now[0] += Duration.ofMinutes(16).toMillis();
    when(admission.isActiveMember("gho")).thenReturn(false);
    run();
    assertThat(session.isInvalid()).isTrue();
  }

  @Test
  void ignoresSessionsWithoutGithubToken() throws Exception {
    session.removeAttribute(GithubOrganizationRecheckFilter.TOKEN_ATTRIBUTE);
    now[0] += Duration.ofHours(2).toMillis();
    run();
    verify(admission, never()).isActiveMember("gho");
    assertThat(session.isInvalid()).isFalse();
  }
}
