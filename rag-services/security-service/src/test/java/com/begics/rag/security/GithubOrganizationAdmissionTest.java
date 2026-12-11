package com.begics.rag.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class GithubOrganizationAdmissionTest {
  private static final String BROKER = "http://kc/broker/github/token";
  private static final String MEMBERSHIP = "http://gh/user/memberships/orgs/acme";

  private MockRestServiceServer server;
  private GithubOrganizationAdmission admission;

  @BeforeEach
  void setUp() {
    RestClient.Builder builder = RestClient.builder();
    server = MockRestServiceServer.bindTo(builder).build();
    admission = new GithubOrganizationAdmission(
        builder.build(), true, "acme", BROKER, "http://gh", Duration.ofMinutes(15));
  }

  @Test
  void admitsActiveMemberWithFormEncodedToken() {
    server.expect(requestTo(BROKER)).andExpect(header("Authorization", "Bearer kc"))
        .andRespond(withSuccess("access_token=gho_abc&scope=read%3Aorg", MediaType.TEXT_PLAIN));
    server.expect(requestTo(MEMBERSHIP)).andExpect(header("Authorization", "Bearer gho_abc"))
        .andRespond(withSuccess("{\"state\":\"active\"}", MediaType.APPLICATION_JSON));

    assertThat(admission.admit("kc")).contains("gho_abc");
    server.verify();
  }

  @Test
  void admitsActiveMemberWithJsonToken() {
    server.expect(requestTo(BROKER))
        .andRespond(withSuccess("{\"access_token\":\"gho_j\"}", MediaType.APPLICATION_JSON));
    server.expect(requestTo(MEMBERSHIP))
        .andRespond(withSuccess("{\"state\":\"active\"}", MediaType.APPLICATION_JSON));

    assertThat(admission.admit("kc")).contains("gho_j");
  }

  @Test
  void cachesPositiveMembershipChecksForTheRecheckWindow() {
    server.expect(requestTo(BROKER))
        .andRespond(withSuccess("access_token=gho_cached", MediaType.TEXT_PLAIN));
    server.expect(requestTo(MEMBERSHIP))
        .andRespond(withSuccess("{\"state\":\"active\"}", MediaType.APPLICATION_JSON));

    assertThat(admission.isAdmitted("issuer|subject", "kc")).isTrue();
    assertThat(admission.isAdmitted("issuer|subject", "kc")).isTrue();
    server.verify();
  }

  @Test
  void deniesPendingMember() {
    server.expect(requestTo(MEMBERSHIP))
        .andRespond(withSuccess("{\"state\":\"pending\"}", MediaType.APPLICATION_JSON));

    assertThat(admission.isActiveMember("t")).isFalse();
  }

  @Test
  void deniesNonMember() {
    server.expect(requestTo(MEMBERSHIP)).andRespond(withStatus(HttpStatus.NOT_FOUND));

    assertThat(admission.isActiveMember("t")).isFalse();
  }

  @Test
  void deniesWhenGithubFails() {
    server.expect(requestTo(MEMBERSHIP)).andRespond(withServerError());

    assertThat(admission.isActiveMember("t")).isFalse();
  }

  @Test
  void deniesWhenBrokerTokenIsUnavailable() {
    server.expect(requestTo(BROKER)).andRespond(withStatus(HttpStatus.FORBIDDEN));

    assertThat(admission.admit("kc")).isEmpty();
  }

  @Test
  void deniesWhenBrokerResponseHasNoToken() {
    server.expect(requestTo(BROKER)).andRespond(withSuccess("nothing", MediaType.TEXT_PLAIN));

    assertThat(admission.admit("kc")).isEmpty();
  }
}
