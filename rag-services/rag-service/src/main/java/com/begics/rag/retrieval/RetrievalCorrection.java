package com.begics.rag.retrieval;

import java.util.List;

/**
 * What the evidence check decided. {@code firstVerdict} is the verdict of the first search; {@code verdict} the final
 * one (the same when there was no second search). {@code topScore} is the best reranker relevance score of the final
 * passages when the reranker provides one.
 */
public record RetrievalCorrection(
    RetrievalAssessment.Verdict verdict, RetrievalAssessment.Verdict firstVerdict, boolean searchedAgain,
    List<String> rewrittenQueries, String missing, Double topScore) {
  public RetrievalCorrection {
    rewrittenQueries = rewrittenQueries == null ? List.of() : List.copyOf(rewrittenQueries);
  }

  /** The second search turned weak evidence into usable evidence. */
  public boolean rescued() {
    return searchedAgain && (verdict == RetrievalAssessment.Verdict.CORRECT
        || verdict == RetrievalAssessment.Verdict.AMBIGUOUS);
  }
}
