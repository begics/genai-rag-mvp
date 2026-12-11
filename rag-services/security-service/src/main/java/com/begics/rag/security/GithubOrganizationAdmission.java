package com.begics.rag.security;

import java.time.Duration;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Admits GitHub-brokered users only while they are active members of the configured GitHub
 * organization. Every failure, including GitHub being unreachable, denies access.
 */
@Component
public class GithubOrganizationAdmission {
  private static final Pattern TOKEN_FORM = Pattern.compile("(?:^|&)access_token=([^&]+)");
  private static final Pattern TOKEN_JSON = Pattern.compile("\"access_token\"\\s*:\\s*\"([^\"]+)\"");

  private final RestClient http;
  private final boolean enabled;
  private final String organization;
  private final String brokerTokenUri;
  private final String githubApiUri;
  private final Duration recheckInterval;
  private final Clock clock;
  private final ConcurrentMap<String, Long> activeMembershipChecks = new ConcurrentHashMap<>();

  @Autowired
  public GithubOrganizationAdmission(
      @Value("${rag.security.github-org.enabled:true}") boolean enabled,
      @Value("${rag.security.github-org.name:begic-ai}") String organization,
      @Value("${rag.security.github-org.broker-token-uri:http://localhost:8180/realms/rag/broker/github/token}")
          String brokerTokenUri,
      @Value("${rag.security.github-org.api-uri:https://api.github.com}") String githubApiUri,
      @Value("${rag.security.github-org.recheck-seconds:900}") long recheckSeconds) {
    this(RestClient.create(), enabled, organization, brokerTokenUri, githubApiUri,
        Duration.ofSeconds(Math.max(1, Math.min(recheckSeconds, 900))), Clock.systemUTC());
  }

  GithubOrganizationAdmission(
      RestClient http, boolean enabled, String organization, String brokerTokenUri,
      String githubApiUri, Duration recheckInterval) {
    this(http, enabled, organization, brokerTokenUri, githubApiUri, recheckInterval, Clock.systemUTC());
  }

  GithubOrganizationAdmission(
      RestClient http, boolean enabled, String organization, String brokerTokenUri,
      String githubApiUri, Duration recheckInterval, Clock clock) {
    this.http = http;
    this.enabled = enabled;
    this.organization = organization;
    this.brokerTokenUri = brokerTokenUri;
    this.githubApiUri = githubApiUri;
    this.recheckInterval = recheckInterval;
    this.clock = clock;
  }

  public boolean enabled() {
    return enabled;
  }

  public Duration recheckInterval() {
    return recheckInterval;
  }

  /** Returns the user's GitHub token when the user is an active organization member. */
  public Optional<String> admit(String keycloakAccessToken) {
    return fetchGithubToken(keycloakAccessToken).filter(this::isActiveMember);
  }

  public boolean isAdmitted(String identity, String keycloakAccessToken) {
    if (!enabled) {
      return true;
    }
    long now = clock.millis();
    Long checkedAt = activeMembershipChecks.get(identity);
    if (checkedAt != null && now - checkedAt < recheckInterval.toMillis()) {
      return true;
    }
    boolean active = admit(keycloakAccessToken).isPresent();
    if (active) {
      activeMembershipChecks.put(identity, now);
      activeMembershipChecks.entrySet().removeIf(
          entry -> now - entry.getValue() >= recheckInterval.toMillis());
    } else {
      activeMembershipChecks.remove(identity);
    }
    return active;
  }

  public boolean isActiveMember(String githubToken) {
    try {
      Map<?, ?> membership = http.get()
          .uri(githubApiUri + "/user/memberships/orgs/{org}", organization)
          .header(HttpHeaders.AUTHORIZATION, "Bearer " + githubToken)
          .accept(MediaType.parseMediaType("application/vnd.github+json"))
          .retrieve()
          .body(Map.class);
      return membership != null && "active".equals(membership.get("state"));
    } catch (RestClientException e) {
      return false;
    }
  }

  private Optional<String> fetchGithubToken(String keycloakAccessToken) {
    try {
      String body = http.get()
          .uri(brokerTokenUri)
          .header(HttpHeaders.AUTHORIZATION, "Bearer " + keycloakAccessToken)
          .retrieve()
          .body(String.class);
      if (body == null) {
        return Optional.empty();
      }
      Matcher form = TOKEN_FORM.matcher(body);
      if (form.find()) {
        return Optional.of(form.group(1));
      }
      Matcher json = TOKEN_JSON.matcher(body);
      return json.find() ? Optional.of(json.group(1)) : Optional.empty();
    } catch (RestClientException e) {
      return Optional.empty();
    }
  }
}
