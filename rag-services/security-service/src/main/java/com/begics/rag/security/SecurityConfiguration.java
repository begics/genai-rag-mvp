package com.begics.rag.security;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;

@Configuration
@EnableWebSecurity
public class SecurityConfiguration {
  /** The paths a script calls: they get a JSON problem, where a page visit is redirected to sign in. */
  private static final RequestMatcher API_PATHS = new OrRequestMatcher(
      PathPatternRequestMatcher.pathPattern("/api/**"),
      PathPatternRequestMatcher.pathPattern("/security/csrf"),
      PathPatternRequestMatcher.pathPattern("/security/me"),
      PathPatternRequestMatcher.pathPattern("/security/page-access"));

  @Bean
  @Order(1)
  SecurityFilterChain bearerSecurityFilterChain(
      HttpSecurity http,
      RateLimitFilter rateLimitFilter,
      GithubOrganizationAdmission githubAdmission,
      @Qualifier("apiJwtDecoder") JwtDecoder apiJwtDecoder) throws Exception {
    return http
        .securityMatcher(request -> MixedCredentialFilter.hasBearerAuthorization(
            request.getHeader("Authorization")))
        .csrf(csrf -> csrf.disable())
        .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(this::authorizeApiRequests)
        .oauth2ResourceServer(resource -> resource
            .authenticationEntryPoint(ApiProblemResponses.BEARER_AUTHENTICATION_REQUIRED)
            .accessDeniedHandler(ApiProblemResponses.BEARER_ACCESS_DENIED)
            .jwt(jwt -> jwt.decoder(apiJwtDecoder).jwtAuthenticationConverter(jwtAuthenticationConverter())))
        .addFilterBefore(new MixedCredentialFilter(), UsernamePasswordAuthenticationFilter.class)
        // Counted after the token is checked, so every account has its own limits; invalid tokens never get here.
        .addFilterAfter(rateLimitFilter, BearerTokenAuthenticationFilter.class)
        .addFilterAfter(
            new GithubOrganizationBearerFilter(githubAdmission), BearerTokenAuthenticationFilter.class)
        .build();
  }

  @Bean
  @Order(2)
  SecurityFilterChain browserSecurityFilterChain(
      HttpSecurity http,
      RateLimitFilter rateLimitFilter,
      ClientRegistrationRepository registrations,
      @Qualifier("oidcAccessTokenDecoder") JwtDecoder oidcAccessTokenDecoder,
      GithubOrganizationAdmission githubAdmission,
      @Value("${server.servlet.session.cookie.secure:true}") boolean secureCookies)
      throws Exception {
    CookieCsrfTokenRepository csrfTokenRepository = CookieCsrfTokenRepository.withHttpOnlyFalse();
    csrfTokenRepository.setCookieCustomizer(cookie -> cookie
        .path("/")
        .sameSite("Strict")
        .secure(secureCookies));
    var authorizationRequestResolver =
        new DefaultOAuth2AuthorizationRequestResolver(
            registrations, "/oauth2/authorization");
    authorizationRequestResolver.setAuthorizationRequestCustomizer(
        OAuth2AuthorizationRequestCustomizers.withPkce());
    var logoutSuccessHandler = new OidcClientInitiatedLogoutSuccessHandler(registrations);
    logoutSuccessHandler.setPostLogoutRedirectUri("{baseUrl}/");
    logoutSuccessHandler.setRedirectStrategy((request, response, url) -> {
      if ("application/json".equals(request.getHeader("Accept"))) {
        response.setHeader("X-Logout-Location", url);
        response.setStatus(HttpStatus.NO_CONTENT.value());
      } else {
        new org.springframework.security.web.DefaultRedirectStrategy()
            .sendRedirect(request, response, url);
      }
    });
    return http
        .securityMatcher(request -> !MixedCredentialFilter.hasBearerAuthorization(
            request.getHeader("Authorization")))
        .csrf(csrf -> csrf
            .csrfTokenRepository(csrfTokenRepository)
            .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
        .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
        .authorizeHttpRequests(authorize -> {
          authorize
              .requestMatchers(
                  "/sign-in",
                  "/files/sign-in",
                  "/actuator/health",
                  "/actuator/health/**",
                  "/oauth2/**",
                  "/login/**")
              .permitAll();
          authorizeApiRequests(authorize);
        })
        .exceptionHandling(exceptions -> exceptions
            .defaultAuthenticationEntryPointFor(ApiProblemResponses.AUTHENTICATION_REQUIRED,
                API_PATHS)
            .defaultAccessDeniedHandlerFor(ApiProblemResponses.ACCESS_DENIED,
                API_PATHS))
        .headers(headers -> headers
            .frameOptions(frame -> frame.deny())
            .contentTypeOptions(Customizer.withDefaults()))
        .oauth2Login(oauth2 -> oauth2
            .authorizationEndpoint(endpoint ->
                endpoint.authorizationRequestResolver(authorizationRequestResolver))
            .userInfoEndpoint(userInfo ->
                userInfo.oidcUserService(oidcUserService(oidcAccessTokenDecoder, githubAdmission)))
            .successHandler(new ApplicationAuthenticationSuccessHandler())
            .failureHandler(new ApplicationAuthenticationFailureHandler()))
        .oauth2Client(Customizer.withDefaults())
        .logout(logout -> logout
            .logoutSuccessHandler(logoutSuccessHandler)
            .invalidateHttpSession(true)
            .clearAuthentication(true))
        .addFilterBefore(rateLimitFilter, UsernamePasswordAuthenticationFilter.class)
        .addFilterBefore(
            new GithubOrganizationRecheckFilter(githubAdmission, java.time.Clock.systemUTC()),
            UsernamePasswordAuthenticationFilter.class)
        .build();
  }

  private void authorizeApiRequests(
      org.springframework.security.config.annotation.web.configurers.AuthorizeHttpRequestsConfigurer<
          HttpSecurity>.AuthorizationManagerRequestMatcherRegistry authorize) {
    authorize
        .requestMatchers(HttpMethod.GET, ApiAccessPolicy.authenticatedGet())
        .authenticated()
        .requestMatchers(HttpMethod.GET, "/security/csrf", "/security/me")
        .authenticated()
        .requestMatchers(HttpMethod.POST, ApiAccessPolicy.authenticatedPost())
        .authenticated()
        .requestMatchers(HttpMethod.PUT, ApiAccessPolicy.authenticatedPut())
        .authenticated()
        .requestMatchers(HttpMethod.DELETE, ApiAccessPolicy.authenticatedDelete())
        .authenticated()
        .requestMatchers("/security/page-access").hasRole("FULL_ACCESS")
        .requestMatchers("/api/**").hasRole("FULL_ACCESS")
        .anyRequest().authenticated();
  }

  @Bean("oidcAccessTokenDecoder")
  JwtDecoder oidcAccessTokenDecoder(
      @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String jwkSetUri,
      @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuer) {
    NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
    decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
    return decoder;
  }

  @Bean("apiJwtDecoder")
  JwtDecoder apiJwtDecoder(
      @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String jwkSetUri,
      @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuer,
      @Value("${rag.security.api-audience:rag-api}") String audience) {
    NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
    decoder.setJwtValidator(new org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator<>(
        JwtValidators.createDefaultWithIssuer(issuer), new ApiAudienceValidator(audience)));
    return decoder;
  }

  @Bean
  ClientRegistrationRepository clientRegistrationRepository(
      @Value("${spring.security.oauth2.client.registration.keycloak.client-id}") String clientId,
      @Value("${spring.security.oauth2.client.provider.keycloak.issuer-uri}") String issuer,
      @Value("${spring.security.oauth2.client.provider.keycloak.authorization-uri}") String authorizationUri,
      @Value("${spring.security.oauth2.client.provider.keycloak.token-uri}") String tokenUri,
      @Value("${spring.security.oauth2.client.provider.keycloak.user-info-uri}") String userInfoUri,
      @Value("${spring.security.oauth2.client.provider.keycloak.jwk-set-uri}") String jwkSetUri,
      @Value("${spring.security.oauth2.client.provider.keycloak.end-session-uri}") String endSessionUri) {
    ClientRegistration registration = ClientRegistration.withRegistrationId("keycloak")
        .clientId(clientId)
        .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
        .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
        .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
        .scope("openid", "profile", "email")
        .authorizationUri(authorizationUri)
        .tokenUri(tokenUri)
        .userInfoUri(userInfoUri)
        .userNameAttributeName("sub")
        .jwkSetUri(jwkSetUri)
        .issuerUri(issuer)
        .providerConfigurationMetadata(Map.of(
            "issuer", issuer,
            "end_session_endpoint", endSessionUri))
        .clientName("keycloak")
        .build();
    return new InMemoryClientRegistrationRepository(registration);
  }

  @Bean
  RateLimitFilter rateLimitFilter(org.springframework.core.env.Environment environment) {
    int agentQueryLimit = environment.getProperty(
        "rag.rate-limits.agent-query-per-minute", Integer.class, 30);
    // Questions a day for accounts without full access; 0 turns the cap off.
    int dailyQuestions = environment.getProperty(
        "rag.rate-limits.daily-questions-per-user", Integer.class, 200);
    return new RateLimitFilter(java.time.Clock.systemUTC(), agentQueryLimit, dailyQuestions);
  }

  @Bean
  FilterRegistrationBean<Filter> rateLimitFilterRegistration(RateLimitFilter rateLimitFilter) {
    FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(rateLimitFilter);
    registration.setEnabled(false);
    return registration;
  }

  private static OidcUserService oidcUserService(
      JwtDecoder jwtDecoder, GithubOrganizationAdmission githubAdmission) {
    return new OidcUserService() {
      @Override
      public OidcUser loadUser(
          org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest userRequest) {
        OidcUser user = super.loadUser(userRequest);
        Set<GrantedAuthority> authorities = new HashSet<>(user.getAuthorities());
        AccessAuthorityMapper.addRealmRoles(
            authorities, userRequest.getIdToken().getClaim("realm_access"));
        AccessAuthorityMapper.addRealmRoles(authorities, user.getClaim("realm_access"));
        Jwt accessToken = jwtDecoder.decode(userRequest.getAccessToken().getTokenValue());
        AccessAuthorityMapper.addRealmRoles(
            authorities, accessToken.getClaims().get("realm_access"));
        AccessAuthorityMapper.addFullAccess(authorities, accessToken.getClaims());
        requireGithubOrganization(githubAdmission, accessToken, userRequest);
        authorities.add(new SimpleGrantedAuthority("ROLE_USER"));
        return new DefaultOidcUser(authorities, user.getIdToken(), user.getUserInfo(), "sub");
      }
    };
  }

  private static void requireGithubOrganization(
      GithubOrganizationAdmission admission,
      Jwt accessToken,
      org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest userRequest) {
    if (!admission.enabled()
        || !"broker".equals(accessToken.getClaims().get("rag_authentication_origin"))) {
      return;
    }
    String githubToken = admission.admit(userRequest.getAccessToken().getTokenValue())
        .orElseThrow(() -> new org.springframework.security.oauth2.core.OAuth2AuthenticationException(
            new org.springframework.security.oauth2.core.OAuth2Error("github_org_membership_required")));
    var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
    if (attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet) {
      var session = servlet.getRequest().getSession(true);
      session.setAttribute(GithubOrganizationRecheckFilter.TOKEN_ATTRIBUTE, githubToken);
      session.setAttribute(
          GithubOrganizationRecheckFilter.CHECKED_AT_ATTRIBUTE, System.currentTimeMillis());
    }
  }

  private static JwtAuthenticationConverter jwtAuthenticationConverter() {
    JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();
    JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(jwt -> {
      Set<GrantedAuthority> authorities = new HashSet<>(scopes.convert(jwt));
      AccessAuthorityMapper.addRealmRoles(
          authorities, jwt.getClaims().get("realm_access"));
      AccessAuthorityMapper.addFullAccess(authorities, jwt.getClaims());
      authorities.add(new SimpleGrantedAuthority("ROLE_USER"));
      return authorities;
    });
    return converter;
  }
}
