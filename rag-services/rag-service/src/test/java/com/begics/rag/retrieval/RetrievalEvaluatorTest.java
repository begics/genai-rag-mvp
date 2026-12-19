package com.begics.rag.retrieval;

import com.begics.rag.model.EvidenceGrade;
import com.begics.rag.model.RetrievalGrader;
import static com.begics.rag.model.EvidenceGrade.IRRELEVANT;
import static com.begics.rag.model.EvidenceGrade.PARTIAL;
import static com.begics.rag.model.EvidenceGrade.RELEVANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.domain.RetrievedChunk;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RetrievalEvaluatorTest {
  private static RetrievedChunk passage(int chunk, double score) {
    return new RetrievedChunk("00000000-0000-0000-0000-000000000001", "a.txt", chunk, "text " + chunk, score);
  }

  private final AtomicInteger graderCalls = new AtomicInteger();

  private RetrievalGrader grader(List<EvidenceGrade> grades, String missing) {
    return (question, passages) -> {
      graderCalls.incrementAndGet();
      return new RetrievalGrader.Grading(grades, missing);
    };
  }

  @Test
  void aTopScoreAtTheUpperThresholdIsCorrectWithoutAModelCallAndLowScoringPassagesAreIrrelevant() {
    var evaluator = new RetrievalEvaluator(grader(List.of(), null), 0.5, 0.05);
    var assessment = evaluator.assess("q", List.of(passage(1, 0.5), passage(2, 0.05), passage(3, 0.049)), true);
    assertThat(assessment.verdict()).isEqualTo(RetrievalAssessment.Verdict.CORRECT);
    assertThat(assessment.grades()).containsExactly(RELEVANT, RELEVANT, IRRELEVANT);
    assertThat(graderCalls).hasValue(0);
  }

  @Test
  void aTopScoreBelowTheLowerThresholdIsIncorrectWithoutAModelCall() {
    var evaluator = new RetrievalEvaluator(grader(List.of(), null), 0.5, 0.05);
    var assessment = evaluator.assess("q", List.of(passage(1, 0.049), passage(2, 0.01)), true);
    assertThat(assessment.verdict()).isEqualTo(RetrievalAssessment.Verdict.INCORRECT);
    assertThat(assessment.grades()).containsExactly(IRRELEVANT, IRRELEVANT);
    assertThat(graderCalls).hasValue(0);
  }

  @Test
  void scoresBetweenTheThresholdsGoToTheGraderOnceForAllPassages() {
    var evaluator = new RetrievalEvaluator(grader(List.of(PARTIAL, IRRELEVANT), "the launch date"), 0.5, 0.05);
    var assessment = evaluator.assess("q", List.of(passage(1, 0.3), passage(2, 0.2)), true);
    assertThat(graderCalls).hasValue(1);
    assertThat(assessment.verdict()).isEqualTo(RetrievalAssessment.Verdict.AMBIGUOUS);
    assertThat(assessment.missing()).isEqualTo("the launch date");
  }

  @Test
  void scoresThatAreNotRelevanceScoresAlwaysGoToTheGrader() {
    var evaluator = new RetrievalEvaluator(grader(List.of(RELEVANT), null), 0.5, 0.05);
    assertThat(evaluator.assess("q", List.of(passage(1, 0.99)), false).verdict())
        .isEqualTo(RetrievalAssessment.Verdict.CORRECT);
    assertThat(graderCalls).hasValue(1);
  }

  @Test
  void withoutAGraderUndecidedEvidenceIsUncheckedAsBeforeTheCheckExisted() {
    var evaluator = new RetrievalEvaluator(null, 0.5, 0.05);
    assertThat(evaluator.usesModel()).isFalse();
    assertThat(evaluator.assess("q", List.of(passage(1, 0.3)), true).verdict())
        .isEqualTo(RetrievalAssessment.Verdict.UNCHECKED);
    assertThat(evaluator.assess("q", List.of(passage(1, 0.9)), false).verdict())
        .isEqualTo(RetrievalAssessment.Verdict.UNCHECKED);
  }

  @Test
  void aFailingOrMiscountingGraderLeavesTheEvidenceUnchecked() {
    RetrievalGrader failing = (question, passages) -> { throw new IllegalStateException("provider down"); };
    assertThat(new RetrievalEvaluator(failing, 0.5, 0.05).assess("q", List.of(passage(1, 0.3)), true).verdict())
        .isEqualTo(RetrievalAssessment.Verdict.UNCHECKED);
    var miscounting = new RetrievalEvaluator(grader(List.of(RELEVANT, RELEVANT), null), 0.5, 0.05);
    assertThat(miscounting.assess("q", List.of(passage(1, 0.3)), true).verdict())
        .isEqualTo(RetrievalAssessment.Verdict.UNCHECKED);
    RetrievalGrader nothing = (question, passages) -> null;
    assertThat(new RetrievalEvaluator(nothing, 0.5, 0.05).assess("q", List.of(passage(1, 0.3)), true).verdict())
        .isEqualTo(RetrievalAssessment.Verdict.UNCHECKED);
  }

  @Test
  void noPassagesAreIncorrectAndTheThresholdsMustBeOrdered() {
    assertThat(new RetrievalEvaluator(null, 0.5, 0.05).assess("q", List.of(), true).verdict())
        .isEqualTo(RetrievalAssessment.Verdict.INCORRECT);
    assertThatThrownBy(() -> new RetrievalEvaluator(null, 0.1, 0.2)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void theVerdictFollowsTheBestGrade() {
    assertThat(RetrievalAssessment.verdictOf(List.of(IRRELEVANT, RELEVANT))).isEqualTo(RetrievalAssessment.Verdict.CORRECT);
    assertThat(RetrievalAssessment.verdictOf(List.of(PARTIAL, IRRELEVANT))).isEqualTo(RetrievalAssessment.Verdict.AMBIGUOUS);
    assertThat(RetrievalAssessment.verdictOf(List.of(IRRELEVANT))).isEqualTo(RetrievalAssessment.Verdict.INCORRECT);
  }
}
