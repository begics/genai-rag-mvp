package com.begics.rag.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;

import jakarta.servlet.FilterChain;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RateLimitFilterTest {
  @Test
  void limitsExpensiveQueriesPerClientAndReturnsRetryAfter() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(
        Clock.fixed(Instant.parse("2026-11-25T18:00:00Z"), ZoneOffset.UTC));
    FilterChain chain = mock(FilterChain.class);

    for (int i = 0; i < 30; i++) {
      filter.doFilter(request("/api/query", "192.0.2.1"), new MockHttpServletResponse(), chain);
    }

    MockHttpServletResponse limited = new MockHttpServletResponse();
    filter.doFilter(request("/api/query", "192.0.2.1"), limited, chain);

    assertThat(limited.getStatus()).isEqualTo(429);
    assertThat(limited.getHeader("Retry-After")).isEqualTo("60");
    assertThat(limited.getContentType()).startsWith("application/problem+json");
    assertThat(limited.getContentAsString()).contains("Wait 60 seconds, then try again");
    var body = tools.jackson.databind.json.JsonMapper.builder().build().readTree(limited.getContentAsString());
    assertThat(body.get("status").asInt()).isEqualTo(429);
    assertThat(body.get("code").asString()).isEqualTo("RATE_LIMITED");
    assertThat(body.get("message").asString()).isEqualTo(body.get("detail").asString());
    assertThat(body.get("retryAfterSeconds").asInt()).isEqualTo(60);
    assertThat(body.get("errorId").asString()).isEqualTo(limited.getHeader("X-Error-ID")).isNotBlank();
    verify(chain, times(30)).doFilter(
        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
  }

  @Test
  void limitsBatchUploadsAndExplainsHowToRetry() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(
        Clock.fixed(Instant.parse("2026-11-25T18:00:00Z"), ZoneOffset.UTC));
    FilterChain chain = mock(FilterChain.class);

    for (int i = 0; i < 10; i++) {
      filter.doFilter(request("/api/uploads/batch", "192.0.2.1"), new MockHttpServletResponse(), chain);
    }
    MockHttpServletResponse limited = new MockHttpServletResponse();
    filter.doFilter(request("/api/uploads/batch", "192.0.2.1"), limited, chain);

    assertThat(limited.getStatus()).isEqualTo(429);
    assertThat(limited.getHeader("Retry-After")).isEqualTo("60");
    assertThat(limited.getContentAsString()).contains("Wait 60 seconds, then try again");
    verify(chain, times(10)).doFilter(
        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
  }

  @Test
  void limitsMoreExpensiveAgentRunsToTenPerClientAndMinute() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(
        Clock.fixed(Instant.parse("2026-11-25T18:00:00Z"), ZoneOffset.UTC), 10);
    FilterChain chain = mock(FilterChain.class);

    for (int i = 0; i < 10; i++) {
      filter.doFilter(request("/api/agent/query", "192.0.2.1"),
          new MockHttpServletResponse(), chain);
    }

    MockHttpServletResponse limited = new MockHttpServletResponse();
    filter.doFilter(request("/api/agent/query", "192.0.2.1"), limited, chain);

    assertThat(limited.getStatus()).isEqualTo(429);
    assertThat(limited.getHeader("Retry-After")).isEqualTo("60");
    verify(chain, times(10)).doFilter(
        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
  }

  @Test
  void tracksClientsIndependentlyAndDoesNotLimitReads() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(
        Clock.fixed(Instant.parse("2026-11-25T18:00:00Z"), ZoneOffset.UTC));
    FilterChain chain = mock(FilterChain.class);

    for (int i = 0; i < 30; i++) {
      filter.doFilter(request("/api/query", "192.0.2.1"), new MockHttpServletResponse(), chain);
    }
    MockHttpServletResponse differentClient = new MockHttpServletResponse();
    filter.doFilter(request("/api/query", "192.0.2.2"), differentClient, chain);
    MockHttpServletResponse readRequest = new MockHttpServletResponse();
    filter.doFilter(new MockHttpServletRequest("GET", "/api/indexing-jobs/123"), readRequest, chain);

    assertThat(differentClient.getStatus()).isEqualTo(200);
    assertThat(readRequest.getStatus()).isEqualTo(200);
  }

  @Test
  void keepsIndexingJobReadsAndSubmissionsInSeparateLimitBuckets() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(
        Clock.fixed(Instant.parse("2026-11-25T18:00:00Z"), ZoneOffset.UTC));
    FilterChain chain = mock(FilterChain.class);

    for (int i = 0; i < 20; i++) {
      MockHttpServletRequest read = new MockHttpServletRequest("GET", "/api/indexing-jobs");
      read.setRemoteAddr("192.0.2.1");
      filter.doFilter(read, new MockHttpServletResponse(), chain);
    }

    MockHttpServletResponse submission = new MockHttpServletResponse();
    filter.doFilter(request("/api/indexing-jobs", "192.0.2.1"), submission, chain);

    assertThat(submission.getStatus()).isEqualTo(200);
    verify(chain, times(21)).doFilter(
        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
  }

  @Test
  void enforcesGlobalLimitEvenWhenRequestsUseDifferentPaths() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(
        Clock.fixed(Instant.parse("2026-11-25T18:00:00Z"), ZoneOffset.UTC));
    FilterChain chain = mock(FilterChain.class);

    for (int i = 0; i < 300; i++) {
      filter.doFilter(new MockHttpServletRequest("GET", "/page-" + i),
          new MockHttpServletResponse(), chain);
    }
    MockHttpServletResponse limited = new MockHttpServletResponse();
    filter.doFilter(new MockHttpServletRequest("GET", "/another-page"), limited, chain);

    assertThat(limited.getStatus()).isEqualTo(429);
  }

  /** A full tracking table used to refuse every new client for the rest of the window, which is itself a DoS. */
  @Test
  void aFullTrackingTableAdmitsNewClientsInsteadOfLockingThemOut() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(
        Clock.fixed(Instant.parse("2026-11-25T18:00:00Z"), ZoneOffset.UTC));
    FilterChain chain = mock(FilterChain.class);
    for (int i = 0; i < 10_000; i++) {
      filter.doFilter(request("GET", "/api/limits", "10." + (i / 65536) + "." + (i / 256 % 256) + "." + (i % 256)),
          new MockHttpServletResponse(), chain);
    }

    MockHttpServletResponse newcomer = new MockHttpServletResponse();
    filter.doFilter(request("GET", "/api/limits", "198.51.100.7"), newcomer, chain);

    assertThat(newcomer.getStatus()).isEqualTo(200);
    verify(chain, times(10_001)).doFilter(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
  }

  /** Retrying a refused paid route must not use up the client's budget for everything else. */
  @Test
  void requestsRefusedByARouteLimitDoNotUseTheGlobalBudget() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(
        Clock.fixed(Instant.parse("2026-11-25T18:00:00Z"), ZoneOffset.UTC));
    FilterChain chain = mock(FilterChain.class);
    for (int i = 0; i < 300; i++) {
      filter.doFilter(request("/api/query", "192.0.2.9"), new MockHttpServletResponse(), chain);
    }

    // 30 queries were admitted and 270 refused; 270 more requests elsewhere still fit the 300 budget.
    int admitted = 0;
    for (int i = 0; i < 270; i++) {
      MockHttpServletResponse response = new MockHttpServletResponse();
      filter.doFilter(request("GET", "/api/limits", "192.0.2.9"), response, chain);
      if (response.getStatus() == 200) admitted++;
    }
    assertThat(admitted).isEqualTo(270);
  }

  @Test
  void sharesQuotaBucketAcrossDistinctIndexingJobIds() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(
        Clock.fixed(Instant.parse("2026-11-25T18:00:00Z"), ZoneOffset.UTC));
    FilterChain chain = mock(FilterChain.class);

    for (int i = 0; i < 120; i++) {
      MockHttpServletRequest read = new MockHttpServletRequest(
          "GET", "/api/indexing-jobs/job-" + i);
      read.setRemoteAddr("192.0.2.9");
      filter.doFilter(read, new MockHttpServletResponse(), chain);
    }

    MockHttpServletRequest overflow = new MockHttpServletRequest(
        "GET", "/api/indexing-jobs/job-overflow");
    overflow.setRemoteAddr("192.0.2.9");
    MockHttpServletResponse limited = new MockHttpServletResponse();
    filter.doFilter(overflow, limited, chain);

    assertThat(limited.getStatus()).isEqualTo(429);
    verify(chain, times(120)).doFilter(
        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
  }

  @Test
  void countsStreamedQueriesAgainstTheSameBudgetAsPlainOnes() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(
        Clock.fixed(Instant.parse("2026-11-25T18:00:00Z"), ZoneOffset.UTC), 4);
    FilterChain chain = mock(FilterChain.class);

    for (int i = 0; i < 2; i++) {
      filter.doFilter(request("/api/agent/query", "192.0.2.1"), new MockHttpServletResponse(), chain);
      filter.doFilter(request("/api/agent/query/stream", "192.0.2.1"), new MockHttpServletResponse(), chain);
    }
    MockHttpServletResponse limitedAgent = new MockHttpServletResponse();
    filter.doFilter(request("/api/agent/query/stream", "192.0.2.1"), limitedAgent, chain);

    for (int i = 0; i < 30; i++) {
      filter.doFilter(request("/api/query/stream", "192.0.2.1"), new MockHttpServletResponse(), chain);
    }
    MockHttpServletResponse limitedQuery = new MockHttpServletResponse();
    filter.doFilter(request("/api/query", "192.0.2.1"), limitedQuery, chain);

    assertThat(limitedAgent.getStatus()).isEqualTo(429);
    assertThat(limitedQuery.getStatus()).isEqualTo(429);
    verify(chain, times(34)).doFilter(
        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
  }

  private static MockHttpServletRequest request(String method, String path, String remoteAddress) {
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    request.setRemoteAddr(remoteAddress);
    return request;
  }

  /** Sends requests until the filter refuses one; returns how many were let through. */
  private static int allowedBeforeRefusal(RateLimitFilter filter, String method, java.util.function.IntFunction<String> path)
      throws Exception {
    FilterChain chain = mock(FilterChain.class);
    for (int i = 0; i < 250; i++) {
      MockHttpServletResponse response = new MockHttpServletResponse();
      filter.doFilter(request(method, path.apply(i), "192.0.2.50"), response, chain);
      if (response.getStatus() == 429) return i;
    }
    return 250;
  }

  private static RateLimitFilter freshFilter() {
    return new RateLimitFilter(Clock.fixed(Instant.parse("2026-11-25T18:00:00Z"), ZoneOffset.UTC));
  }

  @Test
  void limitsTheRoutesThatStartPaidWorkToTenPerMinute() throws Exception {
    for (String path : new String[] {"/api/ops/ragas/jobs", "/api/ops/evaluations", "/api/self-improvement/cycle",
        "/api/drafts/verify"}) {
      assertThat(allowedBeforeRefusal(freshFilter(), "POST", i -> path)).as(path).isEqualTo(10);
    }
  }

  @Test
  void limitsRepeatableWritesToThirtyPerMinuteAndSharesTheCancelBucketAcrossJobs() throws Exception {
    assertThat(allowedBeforeRefusal(freshFilter(), "POST", i -> "/api/workspaces")).isEqualTo(30);
    assertThat(allowedBeforeRefusal(freshFilter(), "POST", i -> "/api/feedback")).isEqualTo(30);
    assertThat(allowedBeforeRefusal(freshFilter(), "POST", i -> "/api/query-diagnostics/" + i + "/follow-ups"))
        .isEqualTo(30);
    assertThat(allowedBeforeRefusal(freshFilter(), "DELETE", i -> "/api/uploads")).isEqualTo(30);
    assertThat(allowedBeforeRefusal(freshFilter(), "POST", i -> "/api/indexing-jobs/job-" + i + "/cancel"))
        .isEqualTo(30);
  }

  @Test
  void limitsPaperImportsLikeUploadsToTenPerMinute() throws Exception {
    assertThat(allowedBeforeRefusal(freshFilter(), "POST", i -> "/api/uploads/arxiv")).isEqualTo(10);
    assertThat(allowedBeforeRefusal(freshFilter(), "POST", i -> "/api/uploads/doi")).isEqualTo(10);
    assertThat(allowedBeforeRefusal(freshFilter(), "POST", i -> "/api/catalog/search/stream")).isEqualTo(10);
  }

  @Test
  void readsOfTheSameRoutesAreNotLimitedByTheWriteLimits() throws Exception {
    assertThat(allowedBeforeRefusal(freshFilter(), "GET", i -> "/api/workspaces")).isEqualTo(250);
    assertThat(allowedBeforeRefusal(freshFilter(), "GET", i -> "/api/ops/evaluations")).isEqualTo(250);
  }

  @Test
  void signedInPeopleBehindOneAddressEachGetTheirOwnLimit() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(
        Clock.fixed(Instant.parse("2026-11-25T18:00:00Z"), ZoneOffset.UTC), 30, 0);
    FilterChain chain = mock(FilterChain.class);
    try {
      signIn("alice", "ROLE_USER");
      for (int i = 0; i < 30; i++) {
        filter.doFilter(request("/api/query", "127.0.0.1"), new MockHttpServletResponse(), chain);
      }
      MockHttpServletResponse aliceLimited = new MockHttpServletResponse();
      filter.doFilter(request("/api/query", "127.0.0.1"), aliceLimited, chain);
      assertThat(aliceLimited.getStatus()).isEqualTo(429);

      signIn("bob", "ROLE_USER");
      MockHttpServletResponse bob = new MockHttpServletResponse();
      filter.doFilter(request("/api/query", "127.0.0.1"), bob, chain);
      assertThat(bob.getStatus()).isEqualTo(200);

      // Anonymous requests from the same address are still counted by address.
      org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
          new org.springframework.security.authentication.AnonymousAuthenticationToken(
              "key", "anonymousUser", org.springframework.security.core.authority.AuthorityUtils
                  .createAuthorityList("ROLE_ANONYMOUS")));
      MockHttpServletResponse anonymous = new MockHttpServletResponse();
      filter.doFilter(request("/api/query", "127.0.0.1"), anonymous, chain);
      assertThat(anonymous.getStatus()).isEqualTo(200);
    } finally {
      org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }
  }

  @Test
  void capsQuestionsPerPersonAndDayButNotForFullAccess() throws Exception {
    MutableClock clock = new MutableClock(Instant.parse("2026-11-25T08:00:00Z"));
    RateLimitFilter filter = new RateLimitFilter(clock, 30, 4);
    FilterChain chain = mock(FilterChain.class);
    try {
      signIn("member", "ROLE_USER");
      for (String path : new String[] {"/api/query", "/api/agent/query/stream", "/api/mcp", "/api/search"}) {
        MockHttpServletResponse allowed = new MockHttpServletResponse();
        filter.doFilter(request(path, "192.0.2.1"), allowed, chain);
        assertThat(allowed.getStatus()).isEqualTo(200);
      }
      clock.advance(java.time.Duration.ofHours(2));
      MockHttpServletResponse capped = new MockHttpServletResponse();
      filter.doFilter(request("/api/query/stream", "192.0.2.1"), capped, chain);
      assertThat(capped.getStatus()).isEqualTo(429);
      assertThat(capped.getContentAsString()).contains("DAILY_LIMIT").contains("4 questions a day");
      // Seconds until the next UTC day.
      assertThat(capped.getHeader("Retry-After")).isEqualTo(Long.toString(14 * 3600));
      // Other routes are not capped.
      MockHttpServletResponse upload = new MockHttpServletResponse();
      filter.doFilter(request("/api/feedback", "192.0.2.1"), upload, chain);
      assertThat(upload.getStatus()).isEqualTo(200);

      signIn("admin", "ROLE_USER", "ROLE_FULL_ACCESS");
      for (int i = 0; i < 5; i++) {
        MockHttpServletResponse admin = new MockHttpServletResponse();
        filter.doFilter(request("/api/query", "192.0.2.1"), admin, chain);
        assertThat(admin.getStatus()).isEqualTo(200);
      }

      clock.advance(java.time.Duration.ofHours(14));
      signIn("member", "ROLE_USER");
      MockHttpServletResponse nextDay = new MockHttpServletResponse();
      filter.doFilter(request("/api/query", "192.0.2.1"), nextDay, chain);
      assertThat(nextDay.getStatus()).isEqualTo(200);
    } finally {
      org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }
  }

  private static void signIn(String subject, String... authorities) {
    org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
        org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
            subject, null, org.springframework.security.core.authority.AuthorityUtils
                .createAuthorityList(authorities)));
  }

  private static final class MutableClock extends Clock {
    private Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    void advance(java.time.Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public java.time.ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(java.time.ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  private static MockHttpServletRequest request(String path, String remoteAddress) {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
    request.setRemoteAddr(remoteAddress);
    return request;
  }

  @Test
  void limitsMcpCallsPerMinute() throws Exception {
    assertThat(allowedBeforeRefusal(freshFilter(), "POST", i -> "/api/mcp")).isEqualTo(30);
  }

  @Test
  void rejectsLimitsThatMakeNoSense() {
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> new RateLimitFilter(Clock.systemUTC(), 0))
        .isInstanceOf(IllegalArgumentException.class);
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> new RateLimitFilter(Clock.systemUTC(), 30, -1))
        .isInstanceOf(IllegalArgumentException.class);
  }

  /** With the table full, new clients still get in, and clients already counted keep their limit. */
  @Test
  void aFullTableAdmitsNewClientsAndKeepsLimitingKnownOnes() throws Exception {
    RateLimitFilter filter = new RateLimitFilter(
        Clock.fixed(Instant.parse("2026-11-25T18:00:00Z"), ZoneOffset.UTC));
    FilterChain chain = (request, response) -> { };
    for (int i = 0; i < 300; i++) {
      filter.doFilter(request("/", "192.0.2.1"), new MockHttpServletResponse(), chain);
    }
    for (int i = 0; i < 10_000; i++) {
      filter.doFilter(request("/", "10.0." + i / 250 + "." + i % 250), new MockHttpServletResponse(), chain);
    }
    for (int i = 0; i < 301; i++) {
      MockHttpServletResponse late = new MockHttpServletResponse();
      filter.doFilter(request("/", "198.51.100.7"), late, chain);
      assertThat(late.getStatus()).isEqualTo(200);
    }
    MockHttpServletResponse known = new MockHttpServletResponse();
    filter.doFilter(request("/", "192.0.2.1"), known, chain);
    assertThat(known.getStatus()).isEqualTo(429);
  }
}
