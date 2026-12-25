package com.begics.rag.retrieval;

import java.util.List;

/**
 * What the evidence check decided. {@code firstVerdict} is the verdict of the first search; {@code verdict} the final
 * one (the same when there was no second search). {@code topScore} is the best reranker relevance score of the final
 * passages when the reranker provides one; {@code firstTopScore} that of the first search, which the thresholds act on.
 */
public record RetrievalCorrection(
    RetrievalAssessment.Verdict verdict, RetrievalAssessment.Verdict firstVerdict, boolean searchedAgain,
    List<String> rewrittenQueries, String missing, Double topScore, Double firstTopScore) {
  public RetrievalCorrection {
    rewrittenQueries = rewrittenQueries == null ? List.of() : List.copyOf(rewrittenQueries);
  }

  public RetrievalCorrection(RetrievalAssessment.Verdict verdict, RetrievalAssessment.Verdict firstVerdict,
      boolean searchedAgain, List<String> rewrittenQueries, String missing, Double topScore) {
    this(verdict, firstVerdict, searchedAgain, rewrittenQueries, missing, topScore, topScore);
  }

  /** The second search turned weak evidence into usable evidence. */
  public boolean rescued() {
    return searchedAgain && (verdict == RetrievalAssessment.Verdict.CORRECT
        || verdict == RetrievalAssessment.Verdict.AMBIGUOUS);
  }
}
