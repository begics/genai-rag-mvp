package com.begics.rag.api;

import com.begics.rag.quality.QualityEvaluationProperties;
import com.begics.rag.quality.QualityEvaluationService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/internal/quality-evaluations")
public class InternalQualityEvaluationController {
  private static final String TOKEN_HEADER = "X-Quality-Agent-Token";

  private final QualityEvaluationProperties properties;
  private final QualityEvaluationService evaluations;

  public InternalQualityEvaluationController(
      QualityEvaluationProperties properties, QualityEvaluationService evaluations) {
    this.properties = properties;
    this.evaluations = evaluations;
  }

  @PostMapping("/claim")
  public List<QualityEvaluationService.ClaimedEvaluation> claim(
      @RequestHeader(name = TOKEN_HEADER, required = false) String token) {
    authorize(token);
    return evaluations.claimBatch();
  }

  @PostMapping("/{diagnosticId}/complete")
  public void complete(@RequestHeader(name = TOKEN_HEADER, required = false) String token,
      @PathVariable UUID diagnosticId, @RequestBody QualityEvaluationService.EvaluationResult result) {
    authorize(token);
    evaluations.complete(diagnosticId, result);
  }

  @PostMapping("/{diagnosticId}/fail")
  public void fail(@RequestHeader(name = TOKEN_HEADER, required = false) String token,
      @PathVariable UUID diagnosticId) {
    authorize(token);
    evaluations.fail(diagnosticId);
  }

  private void authorize(String providedToken) {
    String expectedToken = properties.internalToken();
    if (expectedToken.isBlank() || providedToken == null
        || !MessageDigest.isEqual(expectedToken.getBytes(StandardCharsets.UTF_8),
            providedToken.getBytes(StandardCharsets.UTF_8))) {
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }
  }
}