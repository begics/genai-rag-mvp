package com.begics.rag.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The gateway sits behind Traefik and Nginx. Traefik replaces X-Forwarded-For with the client's address and Nginx
 * appends its own peer, so the first X-Forwarded-For entry is the client. Headers that both pass through unchanged
 * (the standard Forwarded header and X-Forwarded-Ssl) come from the client and must not decide the client address
 * the rate limits count by, nor the scheme and host of the URLs the gateway builds.
 */
@SpringBootTest(properties = {
    "server.servlet.session.cookie.secure=false",
    "spring.security.oauth2.client.registration.keycloak.client-id=test-client",
    "spring.security.oauth2.client.provider.keycloak.authorization-uri=http://localhost/authorize",
    "spring.security.oauth2.client.provider.keycloak.token-uri=http://localhost/token",
    "spring.security.oauth2.client.provider.keycloak.user-info-uri=http://localhost/userinfo",
    "spring.security.oauth2.client.provider.keycloak.jwk-set-uri=http://localhost/jwks",
    "spring.security.oauth2.client.provider.keycloak.issuer-uri=http://localhost/realms/rag",
    "spring.security.oauth2.client.provider.keycloak.end-session-uri=http://localhost/logout"
})
@AutoConfigureMockMvc
@Tag("security")
class ForwardedClientAddressTest {
  private static final int CSRF_LIMIT = 60;

  @Autowired private MockMvc mvc;
  @MockitoBean GithubOrganizationAdmission githubOrganizationAdmission;
  @MockitoBean(name = "apiJwtDecoder") private JwtDecoder apiJwtDecoder;

  @TestConfiguration
  static class FixedWindow {
    // A fixed clock keeps every request of a test in one rate-limit window.
    @Bean
    @Primary
    RateLimitFilter fixedWindowRateLimitFilter() {
      return new RateLimitFilter(Clock.fixed(Instant.parse("2026-12-18T12:00:30Z"), ZoneOffset.UTC), 30);
    }
  }

  /** As the request arrives from Nginx: Traefik's single client entry, then Traefik's own address. */
  private static MockHttpServletRequestBuilder fromProxy(String path, String client) {
    return get(path).with(request -> {
      request.setRemoteAddr("172.18.0.9");
      return request;
    }).header("X-Forwarded-For", client + ", 172.18.0.2");
  }

  /** Sends requests until one is refused with 429 and returns how many got through. */
  private int allowedBeforeRefusal(IntFunction<MockHttpServletRequestBuilder> request) throws Exception {
    for (int i = 0; i < CSRF_LIMIT + 5; i++) {
      if (mvc.perform(request.apply(i)).andReturn().getResponse().getStatus() == 429) {
        return i;
      }
    }
    return CSRF_LIMIT + 5;
  }

  @Test
  void eachForwardedClientHasItsOwnBudget() throws Exception {
    assertThat(allowedBeforeRefusal(i -> fromProxy("/api/csrf", "203.0.113.10"))).isEqualTo(CSRF_LIMIT);
    assertThat(mvc.perform(fromProxy("/api/csrf", "203.0.113.11")).andReturn().getResponse().getStatus())
        .isNotEqualTo(429);
  }

  @Test
  void eachSignedInAccountBehindOneAddressHasItsOwnBudget() throws Exception {
    token("first-agent");
    token("second-agent");
    int allowed = 0;
    while (allowed <= CSRF_LIMIT && relayedStatus("first-agent") != 429) allowed++;
    assertThat(allowed).isEqualTo(CSRF_LIMIT);
    assertThat(relayedStatus("second-agent")).isNotEqualTo(429);
  }

  /** Admitted bearer requests are relayed to a backend this test does not run; that failure counts as admitted. */
  private int relayedStatus(String token) throws Exception {
    try {
      return mvc.perform(fromProxy("/api/csrf", "203.0.113.40").header("Authorization", "Bearer " + token))
          .andReturn().getResponse().getStatus();
    } catch (jakarta.servlet.ServletException relayFailed) {
      return 502;
    }
  }

  private void token(String value) {
    Instant now = Instant.now();
    org.mockito.Mockito.when(apiJwtDecoder.decode(value)).thenReturn(
        org.springframework.security.oauth2.jwt.Jwt.withTokenValue(value)
            .header("alg", "none")
            .issuer("http://localhost/realms/rag")
            .claim("sub", value + "-subject")
            .claim("aud", java.util.List.of("rag-api"))
            .claim("realm_access", java.util.Map.of("roles", java.util.List.of("USER")))
            .claim("rag_authentication_origin", "local")
            .issuedAt(now)
            .expiresAt(now.plusSeconds(60))
            .build());
  }

  @Test
  void aForgedForwardedHeaderDoesNotGiveTheClientAFreshBudget() throws Exception {
    assertThat(allowedBeforeRefusal(i -> fromProxy("/api/csrf", "203.0.113.20")
        .header("Forwarded", "for=198.51.100." + (i % 250)))).isEqualTo(CSRF_LIMIT);
  }

  @Test
  void theLoginRedirectKeepsTheProxysSchemeAndHostWhateverTheClientSends() throws Exception {
    var location = mvc.perform(fromProxy("/oauth2/authorization/keycloak", "203.0.113.30")
            .header("X-Forwarded-Host", "app.localhost:4443")
            .header("X-Forwarded-Proto", "https")
            .header("Forwarded", "for=198.51.100.1;host=evil.example;proto=http")
            .header("X-Forwarded-Ssl", "off"))
        .andReturn().getResponse().getHeader("Location");

    String redirectUri = UriComponentsBuilder.fromUriString(location).build().getQueryParams()
        .getFirst("redirect_uri");
    assertThat(java.net.URLDecoder.decode(redirectUri, java.nio.charset.StandardCharsets.UTF_8))
        .isEqualTo("https://app.localhost:4443/login/oauth2/code/keycloak");
  }
}
