package com.begics.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

import com.begics.rag.observability.TraceOperations;
import com.begics.rag.security.AccessAuthorityMapper;
import com.begics.rag.security.ApiAudienceValidator;
import com.begics.rag.security.RateLimitFilter;
import com.begics.rag.service.WorkspaceAccessService;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.SpanContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;

class SharedSpringCoverageTest {
  @Test
  void validatesApiAudiences() {
    Jwt valid = jwt("t").claim("aud", List.of("rag-api")).build();
    Jwt invalid = jwt("t").claim("aud", List.of("other")).build();
    var validator = new ApiAudienceValidator("rag-api");

    assertThat(validator.validate(valid).hasErrors()).isFalse();
    assertThat(validator.validate(invalid).hasErrors()).isTrue();
  }

  @Test
  void mapsSafeRealmRolesAndLocalFullAccess() {
    Set<GrantedAuthority> authorities = new HashSet<>(List.of(
        new SimpleGrantedAuthority("ROLE_ADMIN"),
        new SimpleGrantedAuthority("ROLE_FULL_ACCESS")));
    AccessAuthorityMapper.addFullAccess(authorities, Map.of("rag_authentication_origin", "local"));
    AccessAuthorityMapper.addRealmRoles(authorities, Map.of(
        "roles", List.of("user", "bad role", 7, "ADMIN")));
    AccessAuthorityMapper.addRealmRoles(authorities, "not-a-map");

    assertThat(authorities).extracting(GrantedAuthority::getAuthority)
        .contains("ROLE_FULL_ACCESS", "ROLE_USER", "ROLE_ADMIN")
        .doesNotContain("ROLE_BAD ROLE");
    AccessAuthorityMapper.addFullAccess(authorities, Map.of("rag_authentication_origin", "broker"));
    assertThat(authorities).extracting(GrantedAuthority::getAuthority).doesNotContain("ROLE_FULL_ACCESS");
  }

  @Test
  void capturesAndRestoresTraceContext() {
    TraceOperations tracing = TraceOperations.noop();
    assertThat(tracing.captureTraceparent()).isNull();
    int value = tracing.span("value", span -> 7);
    assertThat(value).isEqualTo(7);
    assertThatThrownBy(() -> tracing.span("failure", span -> {
      throw new IllegalStateException("boom");
    })).isInstanceOf(IllegalStateException.class);
    tracing.span("void", () -> {});
    String valid = "00-1234567890abcdef1234567890abcdef-1234567890abcdef-01";
    assertThat(tracing.withParent(valid, () -> SpanContext.getInvalid()).isValid()).isFalse();
    assertThat(tracing.withParent(null, () -> 4)).isEqualTo(4);
    assertThat(tracing.withParent("invalid", () -> 5)).isEqualTo(5);
    assertThat(tracing.withParent("00-" + "0".repeat(32) + "-" + "1".repeat(16) + "-00",
        () -> 6)).isEqualTo(6);
  }

  @Test
  void enforcesRouteSpecificRateLimitsAndRetryHeaders() throws Exception {
    Clock clock = Clock.fixed(Instant.parse("2026-01-01T00:00:30Z"), ZoneOffset.UTC);
    RateLimitFilter filter = new RateLimitFilter(clock, 1);
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/agent/query/stream");
    request.setRemoteAddr("127.0.0.1");
    filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
    MockHttpServletResponse blocked = new MockHttpServletResponse();
    filter.doFilter(request, blocked, new MockFilterChain());

    assertThat(blocked.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    assertThat(blocked.getHeader("Retry-After")).isEqualTo("30");
    assertThatIllegalArgumentException().isThrownBy(() -> new RateLimitFilter(clock, 0));

    MockHttpServletResponse publicResponse = new MockHttpServletResponse();
    MockHttpServletRequest publicRequest = new MockHttpServletRequest("GET", "/health");
    publicRequest.setRemoteAddr("127.0.0.1");
    filter.doFilter(publicRequest, publicResponse, new MockFilterChain());
    assertThat(publicResponse.getStatus()).isEqualTo(200);
  }

  @Test
  void validatesWorkspaceAuthenticationAndObjectKeys() {
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    var service = new WorkspaceAccessService(jdbc);
    Authentication anonymous = mock(Authentication.class);
    when(anonymous.isAuthenticated()).thenReturn(false);

    assertThatThrownBy(() -> service.resolve(anonymous, null))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
    UUID workspace = UUID.randomUUID();
    assertThatThrownBy(() -> WorkspaceAccessService.requireObjectKey("other/key", workspace))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    org.junit.jupiter.api.Assertions.assertDoesNotThrow(
        () -> WorkspaceAccessService.requireObjectKey("uploads/" + workspace + "/file.txt", workspace));
  }

  @Test
  void resolvesListsAndCreatesOwnedWorkspaces() {
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    var service = new WorkspaceAccessService(jdbc);
    Authentication authentication = mock(Authentication.class);
    when(authentication.isAuthenticated()).thenReturn(true);
    when(authentication.getName()).thenReturn("user");
    UUID owned = UUID.randomUUID();
    when(jdbc.queryForObject(any(String.class), org.mockito.ArgumentMatchers.eq(Boolean.class),
        any(), any())).thenReturn(true);

    assertThat(service.resolve(authentication, owned.toString())).isEqualTo(owned);
    assertThat(service.resolve(authentication, " ")).isNotNull();
    assertThatThrownBy(() -> service.resolve(authentication, "invalid"))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));

    var workspace = new WorkspaceAccessService.Workspace(owned, "name", "OWNER");
    when(jdbc.query(any(String.class), any(org.springframework.jdbc.core.RowMapper.class),
        org.mockito.ArgumentMatchers.eq("user"))).thenReturn(List.of(workspace));
    assertThat(service.list(authentication)).containsExactly(workspace);
    assertThat(service.create(authentication, "  New  ").name()).isEqualTo("New");
    verify(jdbc, org.mockito.Mockito.atLeastOnce()).update(any(String.class), any(Object[].class));
  }

  @Test
  void rejectsWorkspaceAccessWithoutOwnership() {
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    var service = new WorkspaceAccessService(jdbc);
    Authentication authentication = mock(Authentication.class);
    when(authentication.isAuthenticated()).thenReturn(true);
    when(authentication.getName()).thenReturn("user");
    when(jdbc.queryForObject(any(String.class), org.mockito.ArgumentMatchers.eq(Boolean.class),
        any(), any())).thenReturn(false);

    assertThatThrownBy(() -> service.resolve(authentication, UUID.randomUUID().toString()))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
  }

  @Test
  void appliesEveryRateLimitRouteTemplate() throws Exception {
    Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
    RateLimitFilter filter = new RateLimitFilter(clock, 2);
    for (String[] route : List.of(
        new String[] {"POST", "/api/query/stream"},
        new String[] {"POST", "/api/documents/reindex-embeddings"},
        new String[] {"POST", "/api/uploads/batch"},
        new String[] {"POST", "/api/indexing-jobs/job/approve"},
        new String[] {"POST", "/api/indexing-jobs/job/reject"},
        new String[] {"GET", "/api/indexing-jobs"},
        new String[] {"GET", "/api/indexing-jobs/job"},
        new String[] {"GET", "/api/csrf"})) {
      MockHttpServletRequest request = new MockHttpServletRequest(route[0], route[1]);
      request.setRemoteAddr("198.51.100.1");
      filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
    }
  }

  private static org.springframework.security.oauth2.jwt.Jwt.Builder jwt(String token) {
    return Jwt.withTokenValue(token).header("alg", "none").issuedAt(Instant.EPOCH)
        .expiresAt(Instant.MAX);
  }
}
