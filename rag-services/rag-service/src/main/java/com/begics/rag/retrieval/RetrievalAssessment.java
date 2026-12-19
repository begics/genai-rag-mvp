package com.begics.rag.retrieval;

import com.begics.rag.model.EvidenceGrade;
import java.util.List;

/**
 * How well the retrieved passages fit the question, judged before an answer is written. {@code grades} has one entry
 * per passage in order (empty when unchecked); {@code missing} is model-written text describing what the evidence
 * lacks, or null.
 */
public record RetrievalAssessment(Verdict verdict, List<EvidenceGrade> grades, String missing) {
  public enum Verdict { CORRECT, AMBIGUOUS, INCORRECT, UNCHECKED }

  public RetrievalAssessment {
    grades = grades == null ? List.of() : List.copyOf(grades);
  }

  public static RetrievalAssessment unchecked() {
    return new RetrievalAssessment(Verdict.UNCHECKED, List.of(), null);
  }

  /** At least one relevant passage is enough; only partial ones are ambiguous; none usable is incorrect. */
  public static Verdict verdictOf(List<EvidenceGrade> grades) {
    if (grades.contains(EvidenceGrade.RELEVANT)) return Verdict.CORRECT;
    if (grades.contains(EvidenceGrade.PARTIAL)) return Verdict.AMBIGUOUS;
    return Verdict.INCORRECT;
  }
}
