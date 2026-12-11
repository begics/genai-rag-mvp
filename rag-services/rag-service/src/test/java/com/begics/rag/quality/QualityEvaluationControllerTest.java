package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.begics.rag.api.InternalQualityEvaluationController;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class QualityEvaluationControllerTest {
  private static final String TOKEN = "local-test-quality-token";
  private final QualityEvaluationProperties properties = new QualityEvaluationProperties(
      true, UUID.randomUUID().toString(), 1, 10, 100, TOKEN);
  private final QualityEvaluationService evaluations = mock(QualityEvaluationService.class);
  private final InternalQualityEvaluationController controller =
      new InternalQualityEvaluationController(properties, evaluations);

  @Test
  void rejectsMissingOrIncorrectInternalTokens() {
    assertThatThrownBy(() -> controller.claim(null))
        .isInstanceOf(ResponseStatusException.class)
        .extracting(failure -> ((ResponseStatusException) failure).getStatusCode())
        .isEqualTo(HttpStatus.UNAUTHORIZED);
    assertThatThrownBy(() -> controller.claim("wrong-token"))
        .isInstanceOf(ResponseStatusException.class);
  }

  @Test
  void allowsTheConfiguredTokenToClaimEvaluations() {
    controller.claim(TOKEN);

    verify(evaluations).claimBatch();
  }
}