package com.begics.rag.quality;

import com.begics.rag.service.QueryExecutionResult;
import java.util.Locale;

final class GoldenAssertionEvaluator {
  private GoldenAssertionEvaluator() {}

  static boolean passed(EvaluationDatasetCatalog.Question question, QueryExecutionResult result) {
    return switch (result.outcome()) {
      case NO_EVIDENCE -> question.negative();
      case UNGROUNDED -> false;
      case ANSWERED, CACHED -> {
        String answer = result.response().answer().toLowerCase(Locale.ROOT);
        yield !question.negative() && !question.required().isEmpty()
            && question.required().stream().allMatch(term ->
                !term.isBlank() && answer.contains(term.toLowerCase(Locale.ROOT)));
      }
    };
  }
}
