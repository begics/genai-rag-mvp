package com.begics.rag.retrieval;

import com.begics.rag.model.EvidenceGrade;
import com.begics.rag.model.QueryRewriter;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.model.Reranker;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.store.ImprovementStore;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Corrective retrieval: checks the retrieved evidence before an answer is written, drops irrelevant passages, and,
 * when the evidence does not fit, rewrites the search and searches the workspace once more with a wider candidate
 * pool. Evidence that is still unusable comes back empty, so the question ends as "no evidence" instead of being
 * answered from passages that do not fit. Any failure of the check or the rewrite keeps the first result.
 */
public final class CorrectiveRetriever implements Retriever {
  private static final Logger log = LoggerFactory.getLogger(CorrectiveRetriever.class);
  private static final int MAX_REWRITTEN_QUERIES = 3;

  private final Retriever delegate;
  private final RetrievalEvaluator evaluator;
  private final QueryRewriter rewriter;
  private final Reranker reranker;
  private final ImprovementStore improvementStore;
  private final int maxRounds;
  private final TraceOperations tracing;
  private final EnumMap<RetrievalAssessment.Verdict, Counter> assessments =
      new EnumMap<>(RetrievalAssessment.Verdict.class);
  private final Counter corrections;
  private final Counter rescued;

  /**
   * @param rewriter null when no model can rewrite searches (then weak evidence is not searched again)
   * @param maxRounds second searches allowed per question (0 or 1)
   */
  public CorrectiveRetriever(
      Retriever delegate, RetrievalEvaluator evaluator, QueryRewriter rewriter, Reranker reranker,
      ImprovementStore improvementStore, int maxRounds, OpenTelemetry openTelemetry, MeterRegistry meters) {
    if (maxRounds < 0 || maxRounds > 1) throw new IllegalArgumentException("maxRounds must be 0 or 1");
    this.delegate = delegate;
    this.evaluator = evaluator;
    this.rewriter = rewriter;
    this.reranker = reranker;
    this.improvementStore = improvementStore;
    this.maxRounds = maxRounds;
    this.tracing = new TraceOperations(openTelemetry);
    for (RetrievalAssessment.Verdict verdict : RetrievalAssessment.Verdict.values()) {
      assessments.put(verdict, Counter.builder("rag.crag.assessment")
          .description("Evidence checks before generation by final verdict")
          .tag("verdict", verdict.name().toLowerCase(Locale.ROOT)).register(meters));
    }
    this.corrections = Counter.builder("rag.crag.corrections")
        .description("Questions searched a second time because the first evidence did not fit").register(meters);
    this.rescued = Counter.builder("rag.crag.rescued")
        .description("Second searches that found usable evidence").register(meters);
  }

  @Override
  public RetrievalResult retrieve(RetrievalRequest request) {
    RetrievalResult first = delegate.retrieve(request);
    boolean scored = reranker.scoresRelevance();
    // The thresholds act on the first search's best score; it is reported even after a second search replaces it.
    Double firstTop = topScore(first.chunks());
    RetrievalAssessment firstAssessment = tracing.span("rag.crag.assess", span -> {
      RetrievalAssessment assessment = evaluator.assess(request.question(), first.chunks(), scored);
      span.setAttribute("rag.crag.verdict", assessment.verdict().name());
      span.setAttribute("rag.crag.round", 1);
      return assessment;
    });
    RetrievalAssessment.Verdict firstVerdict = firstAssessment.verdict();
    if (firstVerdict == RetrievalAssessment.Verdict.UNCHECKED || firstVerdict == RetrievalAssessment.Verdict.CORRECT) {
      return finish(first, first.chunks(), firstAssessment, firstVerdict, List.of(), false, firstTop);
    }
    // Fast answers skip the second search; weak evidence then ends as it would without one.
    List<String> rewritten = maxRounds == 0 || !request.preset().secondSearch()
        ? List.of() : rewrite(request, firstAssessment.missing());
    if (rewritten.isEmpty()) {
      return finish(first, first.chunks(), firstAssessment, firstVerdict, List.of(), false, firstTop);
    }
    corrections.increment();
    int candidatePool = secondPool(
        improvementStore.retrievalConfig(request.workspaceId()).candidateResults(), rewritten.size());
    RetrievalResult second = delegate.retrieve(new RetrievalRequest(
        request.question(), rewritten, request.workspaceId(), request.filter(), candidatePool, request.preset()));
    int maxResults = request.preset().passages() == null
        ? improvementStore.retrievalConfig(request.workspaceId()).maxResults() : request.preset().passages();
    List<RetrievedChunk> merged = merge(request.question(), first.chunks(), second.chunks(), maxResults);
    RetrievalAssessment finalAssessment = tracing.span("rag.crag.assess", span -> {
      RetrievalAssessment assessment = evaluator.assess(request.question(), merged, scored);
      span.setAttribute("rag.crag.verdict", assessment.verdict().name());
      span.setAttribute("rag.crag.round", 2);
      return assessment;
    });
    RetrievalResult combined = new RetrievalResult(merged, first.uniqueCandidateCount() + second.uniqueCandidateCount(),
        sum(first.searchDurationMs(), second.searchDurationMs()), sum(first.rerankDurationMs(), second.rerankDurationMs()));
    // A failed second check keeps the second search's passages, as before the check existed.
    String missing = finalAssessment.missing() != null ? finalAssessment.missing() : firstAssessment.missing();
    return finish(combined, merged, finalAssessment, firstVerdict, rewritten, true, missing, firstTop);
  }

  private List<String> rewrite(RetrievalRequest request, String missing) {
    if (rewriter == null) return List.of();
    try {
      List<String> proposed = tracing.span("rag.crag.rewrite",
          span -> rewriter.rewrite(request.question(), request.searchQueries(), missing));
      if (proposed == null) return List.of();
      Set<String> previous = request.searchQueries().stream()
          .map(query -> query.strip().toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
      LinkedHashMap<String, String> unique = new LinkedHashMap<>();
      for (String query : proposed) {
        if (!com.begics.rag.model.AgentPlanner.isUsableSearchQuery(query)) continue;
        String key = query.strip().toLowerCase(Locale.ROOT);
        if (!previous.contains(key)) unique.putIfAbsent(key, query.strip());
      }
      return unique.values().stream().limit(MAX_REWRITTEN_QUERIES).toList();
    } catch (RuntimeException failure) {
      log.warn("Query rewrite failed; keeping the first search: {}", failure.getClass().getSimpleName());
      return List.of();
    }
  }

  /**
   * Candidates per rewritten query: together about twice the workspace's pool, and never less than the pool. Each
   * query used to get twice the pool, so three rewrites sent up to 120 passages to the reranker in one call.
   */
  static int secondPool(int workspacePool, int queries) {
    int shared = (2 * workspacePool + queries - 1) / Math.max(1, queries);
    return Math.min(com.begics.rag.domain.RetrievalConfig.MAX_CANDIDATE_RESULTS, Math.max(workspacePool, shared));
  }

  /**
   * First-round passages first, then new ones, cut to the workspace's result limit. Both rounds were reranked against
   * the same question, so relevance scores are compared directly; only unscored passages are reranked together.
   */
  private List<RetrievedChunk> merge(String question, List<RetrievedChunk> first, List<RetrievedChunk> second,
                                     int maxResults) {
    LinkedHashMap<String, RetrievedChunk> unique = new LinkedHashMap<>();
    for (RetrievedChunk chunk : first) unique.putIfAbsent(chunk.documentId() + ":" + chunk.chunk(), chunk);
    for (RetrievedChunk chunk : second) unique.putIfAbsent(chunk.documentId() + ":" + chunk.chunk(), chunk);
    List<RetrievedChunk> candidates = List.copyOf(unique.values());
    if (candidates.size() <= 1) return candidates;
    if (reranker.scoresRelevance()) {
      return candidates.stream()
          .sorted(java.util.Comparator.comparingDouble(RetrievedChunk::score).reversed())
          .limit(maxResults).toList();
    }
    return reranker.rerank(question, candidates, maxResults);
  }

  private RetrievalResult finish(RetrievalResult result, List<RetrievedChunk> passages, RetrievalAssessment assessment,
                                 RetrievalAssessment.Verdict firstVerdict, List<String> rewritten, boolean searchedAgain,
                                 Double firstTop) {
    return finish(result, passages, assessment, firstVerdict, rewritten, searchedAgain, assessment.missing(), firstTop);
  }

  private RetrievalResult finish(RetrievalResult result, List<RetrievedChunk> passages, RetrievalAssessment assessment,
                                 RetrievalAssessment.Verdict firstVerdict, List<String> rewritten,
                                 boolean searchedAgain, String missing, Double firstTop) {
    List<RetrievedChunk> kept = keep(passages, assessment);
    RetrievalCorrection correction = new RetrievalCorrection(assessment.verdict(), firstVerdict, searchedAgain,
        rewritten, missing, topScore(kept.isEmpty() ? passages : kept), firstTop);
    assessments.get(assessment.verdict()).increment();
    if (correction.rescued()) rescued.increment();
    return new RetrievalResult(kept, result.uniqueCandidateCount(), result.searchDurationMs(),
        result.rerankDurationMs(), correction);
  }

  /** Correct or ambiguous evidence keeps every passage not graded irrelevant; incorrect evidence keeps none. */
  private static List<RetrievedChunk> keep(List<RetrievedChunk> passages, RetrievalAssessment assessment) {
    return switch (assessment.verdict()) {
      case UNCHECKED -> passages;
      case INCORRECT -> List.of();
      case CORRECT, AMBIGUOUS -> {
        List<RetrievedChunk> kept = new ArrayList<>(passages.size());
        for (int i = 0; i < passages.size(); i++) {
          if (assessment.grades().get(i) != EvidenceGrade.IRRELEVANT) kept.add(passages.get(i));
        }
        yield kept;
      }
    };
  }

  private Double topScore(List<RetrievedChunk> passages) {
    if (!reranker.scoresRelevance() || passages.isEmpty()) return null;
    return passages.stream().mapToDouble(RetrievedChunk::score).max().getAsDouble();
  }

  private static Long sum(Long a, Long b) {
    if (a == null) return b;
    if (b == null) return a;
    return a + b;
  }
}
