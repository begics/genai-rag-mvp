package com.begics.rag.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

class ApiAudienceValidatorTest {
  private final ApiAudienceValidator validator = new ApiAudienceValidator("rag-api");

  @Test
  void acceptsTokensIssuedForThisApiAlongsideOtherAudiences() {
    var result = validator.validate(jwt(List.of("rag-api", "other-client")));

    assertThat(result.hasErrors()).isFalse();
  }

  @Test
  void rejectsTokensWithoutTheApiAudience() {
    var result = validator.validate(jwt(List.of("rag-assistant")));

    assertThat(result.hasErrors()).isTrue();
    assertThat(result.getErrors()).extracting(error -> error.getDescription())
        .containsExactly("The access token is not intended for this API.");
  }

  @Test
  void rejectsTokensWithNoAudience() {
    var result = validator.validate(jwt(List.of()));

    assertThat(result.hasErrors()).isTrue();
  }

  private static Jwt jwt(List<String> audience) {
    Instant now = Instant.now();
    return Jwt.withTokenValue("token")
        .header("alg", "none")
        .subject("user")
        .issuedAt(now)
        .expiresAt(now.plusSeconds(60))
        .audience(audience)
        .build();
  }
}
