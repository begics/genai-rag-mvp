package com.begics.rag.security;

import jakarta.servlet.http.HttpServletRequest;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;

@Configuration
@EnableWebSecurity
public class SecurityConfiguration {
  // The UI ships no inline scripts or styles, so same-origin assets are the only allowed sources.
  private static final String CONTENT_SECURITY_POLICY =
      "default-src 'self'; base-uri 'self'; object-src 'none'; frame-ancestors 'none'; "
          + "form-action 'self'; script-src 'self'; "
          + "style-src 'self'; "
          + "img-src 'self' data:; connect-src 'self'";

  @Bean
  SecurityFilterChain securityFilterChain(
      HttpSecurity http, JwtDecoder apiJwtDecoder)
      throws Exception {
    CookieCsrfTokenRepository csrfTokenRepository = CookieCsrfTokenRepository.withHttpOnlyFalse();
    csrfTokenRepository.setCookieCustomizer(cookie -> cookie.path("/").sameSite("Strict"));
    CsrfTokenRequestAttributeHandler csrfRequestHandler = new CsrfTokenRequestAttributeHandler();
    return http
        .csrf(csrf -> csrf
            .csrfTokenRepository(csrfTokenRepository)
            .csrfTokenRequestHandler(csrfRequestHandler)
            .ignoringRequestMatchers(SecurityConfiguration::isBearerRequest,
                SecurityConfiguration::isQualityAgentRequest))
        .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
        .authorizeHttpRequests(authorize -> authorize
            .requestMatchers("/actuator/health", "/actuator/health/**")
            .permitAll()
            .requestMatchers("/internal/quality-evaluations/**")
            .permitAll()
            .requestMatchers(HttpMethod.GET, "/api/me", "/api/pipeline-info", "/api/csrf", "/api/limits",
                "/api/workspaces", "/api/documents", "/api/storage", "/api/indexing-jobs",
                "/api/indexing-jobs/*", "/api/documents/*/content", "/api/query-diagnostics/*",
                "/api/feedback/summary").authenticated()
            .requestMatchers(HttpMethod.POST, "/api/workspaces", "/api/uploads", "/api/uploads/batch",
                "/api/indexing-jobs/s3", "/api/indexing-jobs/*/approve",
                "/api/indexing-jobs/*/reject",
                "/api/query", "/api/query/stream", "/api/agent/query", "/api/agent/query/stream",
                "/api/feedback").authenticated()
            .requestMatchers(HttpMethod.DELETE, "/api/uploads").authenticated()
            .requestMatchers("/api/**").hasRole("FULL_ACCESS")
            .anyRequest().authenticated())
        .exceptionHandling(exceptions -> exceptions.defaultAuthenticationEntryPointFor(
            new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
            request -> request.getServletPath().startsWith("/api/")))
        .headers(headers -> headers
            .contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY))
            .frameOptions(frame -> frame.deny())
            .contentTypeOptions(Customizer.withDefaults())
            .referrerPolicy(referrer -> referrer.policy(
                ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
            .permissionsPolicy(permissions -> permissions.policy(
                "camera=(), microphone=(), geolocation=()")))
        .oauth2ResourceServer(resource -> resource.jwt(jwt ->
            jwt.decoder(apiJwtDecoder).jwtAuthenticationConverter(jwtAuthenticationConverter())))
        .addFilterAfter(new UsageContextFilter(), AnonymousAuthenticationFilter.class)
        .addFilterAfter(new BudgetUserFilter(), AnonymousAuthenticationFilter.class)
        .addFilterAfter(new ListEtagFilter(), AnonymousAuthenticationFilter.class)
        .build();
  }

  @Bean
  JwtDecoder apiJwtDecoder(
      @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String jwkSetUri,
      @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuer,
      @Value("${rag.security.api-audience:rag-api}") String audience) {
    NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
    decoder.setJwtValidator(new org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator<>(
        JwtValidators.createDefaultWithIssuer(issuer), new ApiAudienceValidator(audience)));
    return decoder;
  }

  private static JwtAuthenticationConverter jwtAuthenticationConverter() {
    JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();
    JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(jwt -> {
      Set<GrantedAuthority> authorities = new HashSet<>(scopes.convert(jwt));
      addRealmRoles(authorities, jwt.getClaims().get("realm_access"));
      addFullAccess(authorities, jwt.getClaims());
      authorities.add(new SimpleGrantedAuthority("ROLE_USER"));
      return authorities;
    });
    return converter;
  }

  static void addFullAccess(Set<GrantedAuthority> authorities, Map<String, Object> claims) {
    AccessAuthorityMapper.addFullAccess(authorities, claims);
  }

  static void addRealmRoles(Set<GrantedAuthority> authorities, Object realmAccess) {
    AccessAuthorityMapper.addRealmRoles(authorities, realmAccess);
  }

  private static boolean isBearerRequest(HttpServletRequest request) {
    String authorization = request.getHeader("Authorization");
    return authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7);
  }

  private static boolean isQualityAgentRequest(HttpServletRequest request) {
    return request.getServletPath().startsWith("/internal/quality-evaluations/");
  }
}
