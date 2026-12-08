package com.begics.rag.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.context.annotation.Import;

@WebMvcTest(controllers = HomeController.class)
@Import(SecurityConfiguration.class)
@Tag("security")
class AuthenticationFlowTest {
  @Autowired
  private MockMvc mvc;

  @MockitoBean GithubOrganizationAdmission githubOrganizationAdmission;

  @MockitoBean(name = "apiJwtDecoder")
  private JwtDecoder apiJwtDecoder;

  @MockitoBean(name = "oidcAccessTokenDecoder")
  private JwtDecoder oidcAccessTokenDecoder;

  @MockitoBean
  private ClientRegistrationRepository registrations;

  @Test
  void signInOnlyStoresAnAllowlistedDestination() throws Exception {
    for (String destination : List.of(
        "assistant", "files", "ops", "mockup-answer-notebook", "mockup-search-library",
        "mockup-evidence-review-desk")) {
      var result = mvc.perform(get("/sign-in").param("returnTo", destination))
          .andExpect(status().is3xxRedirection())
          .andExpect(redirectedUrl("/oauth2/authorization/keycloak"))
          .andReturn();
      assertThat(result.getRequest().getSession(false)
          .getAttribute(SignInReturnPath.SESSION_ATTRIBUTE)).isEqualTo(destination);
    }
    var result = mvc.perform(get("/sign-in").param("returnTo", "https://evil.example/"))
        .andExpect(status().is3xxRedirection())
        .andReturn();
    assertThat(result.getRequest().getSession(false)
        .getAttribute(SignInReturnPath.SESSION_ATTRIBUTE)).isEqualTo("assistant");
  }

  @Test
  void authenticationFailureClearsTheReturnDestination() throws Exception {
    var request = new org.springframework.mock.web.MockHttpServletRequest();
    request.getSession().setAttribute(SignInReturnPath.SESSION_ATTRIBUTE, "files");
    var response = new org.springframework.mock.web.MockHttpServletResponse();

    new ApplicationAuthenticationFailureHandler().onAuthenticationFailure(
        request, response,
        new org.springframework.security.authentication.BadCredentialsException("failed"));

    assertThat(response.getRedirectedUrl()).isEqualTo("/login-failed.html");
    assertThat(request.getSession().getAttribute(SignInReturnPath.SESSION_ATTRIBUTE)).isNull();
  }

  @Test
  void fullAccessLoginUsesOnlyAllowedReturnDestinations() throws Exception {
    var request = new org.springframework.mock.web.MockHttpServletRequest();
    request.getSession().setAttribute(SignInReturnPath.SESSION_ATTRIBUTE, "files");
    var response = new org.springframework.mock.web.MockHttpServletResponse();
    var authentication = new org.springframework.security.authentication.TestingAuthenticationToken(
        "admin", null, "ROLE_FULL_ACCESS");

    new ApplicationAuthenticationSuccessHandler()
        .onAuthenticationSuccess(request, response, authentication);

    assertThat(response.getRedirectedUrl()).isEqualTo("/files");
    assertThat(request.getSession().getAttribute(SignInReturnPath.SESSION_ATTRIBUTE)).isNull();
  }

  @Test
  void fullAccessLoginReturnsToEvidenceReviewDesk() throws Exception {
    var request = new org.springframework.mock.web.MockHttpServletRequest();
    request.getSession().setAttribute(SignInReturnPath.SESSION_ATTRIBUTE, "mockup-evidence-review-desk");
    var response = new org.springframework.mock.web.MockHttpServletResponse();
    var authentication = new org.springframework.security.authentication.TestingAuthenticationToken(
        "admin", null, "ROLE_FULL_ACCESS");

    new ApplicationAuthenticationSuccessHandler()
        .onAuthenticationSuccess(request, response, authentication);

    assertThat(response.getRedirectedUrl()).isEqualTo("/mockups/evidence-review-desk.html");
    assertThat(request.getSession().getAttribute(SignInReturnPath.SESSION_ATTRIBUTE)).isNull();
  }

  @Test
  void limitedLoginAlwaysReturnsToAssistant() throws Exception {
    var request = new org.springframework.mock.web.MockHttpServletRequest();
    request.getSession().setAttribute(SignInReturnPath.SESSION_ATTRIBUTE, "files");
    var response = new org.springframework.mock.web.MockHttpServletResponse();
    var authentication = new org.springframework.security.authentication.TestingAuthenticationToken(
        "github-user", null, "ROLE_USER");

    new ApplicationAuthenticationSuccessHandler()
        .onAuthenticationSuccess(request, response, authentication);

    assertThat(response.getRedirectedUrl()).isEqualTo("/assistant");
  }
}
