package com.begics.rag.retrieval;

import com.begics.rag.model.EvidenceGrade;
import com.begics.rag.model.RetrievalGrader;
import com.begics.rag.domain.RetrievedChunk;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Two-tier check of retrieved evidence. Reranker relevance scores decide the clear cases without a model call; only
 * results between the thresholds, or results without trustworthy scores, go to the grader. Without a grader, or when
 * it fails, the result is {@code UNCHECKED} and the pipeline behaves as it did before the check existed.
 */
public final class RetrievalEvaluator {
  private static final Logger log = LoggerFactory.getLogger(RetrievalEvaluator.class);

  private final RetrievalGrader grader;
  private final double upper;
  private final double lower;

  /**
   * @param grader the model tier, or null for scores only
   * @param upper a top score at or above this is correct without a model call
   * @param lower a top score below this is incorrect without a model call; passages below it are irrelevant
   */
  public RetrievalEvaluator(RetrievalGrader grader, double upper, double lower) {
    if (!(lower <= upper)) throw new IllegalArgumentException("lower must not exceed upper");
    this.grader = grader;
    this.upper = upper;
    this.lower = lower;
  }

  public boolean usesModel() {
    return grader != null;
  }

  public String graderModelId() {
    return grader == null ? "" : grader.modelId();
  }

  public RetrievalAssessment assess(String question, List<RetrievedChunk> passages, boolean scoresAreRelevance) {
    if (passages.isEmpty()) {
      return new RetrievalAssessment(RetrievalAssessment.Verdict.INCORRECT, List.of(), null);
    }
    if (scoresAreRelevance) {
      double top = passages.stream().mapToDouble(RetrievedChunk::score).max().orElse(Double.NEGATIVE_INFINITY);
      if (top >= upper) {
        List<EvidenceGrade> grades = new ArrayList<>(passages.size());
        for (RetrievedChunk passage : passages) {
          grades.add(passage.score() >= lower ? EvidenceGrade.RELEVANT : EvidenceGrade.IRRELEVANT);
        }
        return new RetrievalAssessment(RetrievalAssessment.Verdict.CORRECT, grades, null);
      }
      if (top < lower) {
        return new RetrievalAssessment(RetrievalAssessment.Verdict.INCORRECT,
            passages.stream().map(passage -> EvidenceGrade.IRRELEVANT).toList(), null);
      }
    }
    if (grader == null) {
      return RetrievalAssessment.unchecked();
    }
    try {
      RetrievalGrader.Grading grading = grader.grade(question, passages);
      if (grading == null || grading.grades().size() != passages.size()) {
        log.warn("Retrieval grader returned {} grades for {} passages; evidence left unchecked",
            grading == null ? "no" : grading.grades().size(), passages.size());
        return RetrievalAssessment.unchecked();
      }
      return new RetrievalAssessment(RetrievalAssessment.verdictOf(grading.grades()), grading.grades(),
          grading.missing());
    } catch (RuntimeException failure) {
      log.warn("Retrieval grader failed; evidence left unchecked: {}", failure.getClass().getSimpleName());
      return RetrievalAssessment.unchecked();
    }
  }
}
