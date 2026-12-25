package com.begics.rag.retrieval;

import com.begics.rag.model.EvidenceGrade;
import com.begics.rag.model.QueryRewriter;
import com.begics.rag.model.RetrievalGrader;
import static com.begics.rag.model.EvidenceGrade.IRRELEVANT;
import static com.begics.rag.model.EvidenceGrade.PARTIAL;
import static com.begics.rag.model.EvidenceGrade.RELEVANT;
import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.model.Reranker;
import com.begics.rag.store.NoopImprovementStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CorrectiveRetrieverTest {
  private static final UUID WORKSPACE = UUID.fromString("00000000-0000-0000-0000-0000000000aa");

  private static RetrievedChunk passage(int chunk) {
    return new RetrievedChunk("00000000-0000-0000-0000-000000000001", "a.txt", chunk, "text " + chunk, 0.0);
  }

  private final List<RetrievalRequest> searches = new ArrayList<>();
  private final Deque<List<RetrievedChunk>> searchResults = new ArrayDeque<>();
  private final Deque<RetrievalGrader.Grading> gradings = new ArrayDeque<>();
  private final List<List<String>> rewriteCalls = new ArrayList<>();
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  private final Retriever search = request -> {
    searches.add(request);
    return new RetrievalResult(searchResults.removeFirst(), 10, 3L, 2L);
  };
  private final RetrievalGrader grader = (question, passages) -> gradings.removeFirst();
  private final Reranker reranker = (query, candidates, limit) -> candidates.stream().limit(limit).toList();

  private CorrectiveRetriever retriever(QueryRewriter rewriter, int maxRounds) {
    return new CorrectiveRetriever(search, new RetrievalEvaluator(grader, 0.5, 0.05), rewriter, reranker,
        new NoopImprovementStore(), maxRounds, OpenTelemetry.noop(), meters);
  }

  private QueryRewriter rewriter(List<String> queries) {
    return (question, previous, missing) -> {
      rewriteCalls.add(List.of(question, String.join("|", previous), String.valueOf(missing)));
      return queries;
    };
  }

  private static RetrievalRequest request() {
    return new RetrievalRequest("When is the launch?", List.of("When is the launch?"), WORKSPACE, null);
  }

  @Test
  void correctEvidenceDropsIrrelevantPassagesAndIsNotSearchedAgain() {
    searchResults.add(List.of(passage(1), passage(2), passage(3)));
    gradings.add(new RetrievalGrader.Grading(List.of(RELEVANT, IRRELEVANT, PARTIAL), null));
    RetrievalResult result = retriever(rewriter(List.of("launch date")), 1).retrieve(request());
    assertThat(result.chunks()).extracting(RetrievedChunk::chunk).containsExactly(1, 3);
    assertThat(result.correction().verdict()).isEqualTo(RetrievalAssessment.Verdict.CORRECT);
    assertThat(result.correction().searchedAgain()).isFalse();
    assertThat(searches).hasSize(1);
    assertThat(rewriteCalls).isEmpty();
    assertThat(meters.counter("rag.crag.assessment", "verdict", "correct").count()).isEqualTo(1.0);
  }

  @Test
  void incorrectEvidenceIsRewrittenAndSearchedOnceMoreWithADoubledCandidatePool() {
    searchResults.add(List.of(passage(1)));
    searchResults.add(List.of(passage(7), passage(1)));
    gradings.add(new RetrievalGrader.Grading(List.of(IRRELEVANT), "the launch date"));
    gradings.add(new RetrievalGrader.Grading(List.of(IRRELEVANT, RELEVANT), null));
    RetrievalResult result = retriever(rewriter(List.of("launch schedule", "When is the launch?")), 1)
        .retrieve(request());
    assertThat(rewriteCalls).containsExactly(List.of("When is the launch?", "When is the launch?", "the launch date"));
    assertThat(searches).hasSize(2);
    assertThat(searches.get(1).searchQueries()).containsExactly("launch schedule");
    assertThat(searches.get(1).candidateResults()).isEqualTo(40);
    // First-round passages come first, duplicates merge, then the irrelevant one is dropped.
    assertThat(result.chunks()).extracting(RetrievedChunk::chunk).containsExactly(7);
    assertThat(result.correction().firstVerdict()).isEqualTo(RetrievalAssessment.Verdict.INCORRECT);
    assertThat(result.correction().verdict()).isEqualTo(RetrievalAssessment.Verdict.CORRECT);
    assertThat(result.correction().searchedAgain()).isTrue();
    assertThat(result.correction().rewrittenQueries()).containsExactly("launch schedule");
    assertThat(result.correction().rescued()).isTrue();
    assertThat(result.searchDurationMs()).isEqualTo(6L);
    assertThat(meters.counter("rag.crag.corrections").count()).isEqualTo(1.0);
    assertThat(meters.counter("rag.crag.rescued").count()).isEqualTo(1.0);
  }

  @Test
  void severalRewrittenQueriesShareTheWiderPoolInsteadOfEachDoublingIt() {
    searchResults.add(List.of(passage(1)));
    searchResults.add(List.of(passage(2)));
    gradings.add(new RetrievalGrader.Grading(List.of(IRRELEVANT), "the launch date"));
    gradings.add(new RetrievalGrader.Grading(List.of(IRRELEVANT, RELEVANT), null));
    retriever(rewriter(List.of("launch schedule", "launch calendar", "release day")), 1).retrieve(request());
    assertThat(searches.get(1).searchQueries()).hasSize(3);
    // Three queries of 20 candidates each are reranked, not three of 40 (120 passages in one call).
    assertThat(searches.get(1).candidateResults()).isEqualTo(20);
  }

  @Test
  void scoredRoundsAreMergedByTheirScoresWithoutAnotherRerank() {
    List<Integer> rerankCalls = new ArrayList<>();
    Reranker scoring = new Reranker() {
      @Override
      public List<RetrievedChunk> rerank(String query, List<RetrievedChunk> candidates, int limit) {
        rerankCalls.add(candidates.size());
        return candidates;
      }

      @Override
      public boolean scoresRelevance() {
        return true;
      }
    };
    searchResults.add(List.of(scored(1, 0.2), scored(2, 0.1)));
    searchResults.add(List.of(scored(8, 0.45), scored(1, 0.2), scored(9, 0.3)));
    gradings.add(new RetrievalGrader.Grading(List.of(IRRELEVANT, IRRELEVANT), "the launch date"));
    gradings.add(new RetrievalGrader.Grading(List.of(RELEVANT, PARTIAL, IRRELEVANT, IRRELEVANT), null));
    RetrievalResult result = new CorrectiveRetriever(search, new RetrievalEvaluator(grader, 0.5, 0.05),
        rewriter(List.of("launch schedule")), scoring, new NoopImprovementStore(), 1, OpenTelemetry.noop(), meters)
        .retrieve(request());
    assertThat(rerankCalls).isEmpty();
    assertThat(result.chunks()).extracting(RetrievedChunk::chunk).containsExactly(8, 9);
    assertThat(result.correction().topScore()).isEqualTo(0.45);
    // The thresholds act on the first search, so its best score is reported too.
    assertThat(result.correction().firstTopScore()).isEqualTo(0.2);
  }

  private static RetrievedChunk scored(int chunk, double score) {
    return new RetrievedChunk("00000000-0000-0000-0000-000000000001", "a.txt", chunk, "text " + chunk, score);
  }

  @Test
  void evidenceStillUnusableAfterTheSecondSearchComesBackEmptyWithWhatWasMissing() {
    searchResults.add(List.of(passage(1)));
    searchResults.add(List.of(passage(2)));
    gradings.add(new RetrievalGrader.Grading(List.of(IRRELEVANT), "the 1988 convention city"));
    gradings.add(new RetrievalGrader.Grading(List.of(IRRELEVANT, IRRELEVANT), null));
    RetrievalResult result = retriever(rewriter(List.of("1988 convention")), 1).retrieve(request());
    assertThat(result.chunks()).isEmpty();
    assertThat(result.correction().verdict()).isEqualTo(RetrievalAssessment.Verdict.INCORRECT);
    assertThat(result.correction().missing()).isEqualTo("the 1988 convention city");
    assertThat(result.correction().rescued()).isFalse();
    assertThat(meters.counter("rag.crag.rescued").count()).isZero();
  }

  @Test
  void ambiguousEvidenceAfterTheSecondSearchKeepsThePartialPassages() {
    searchResults.add(List.of(passage(1)));
    searchResults.add(List.of(passage(2)));
    gradings.add(new RetrievalGrader.Grading(List.of(PARTIAL), "the year"));
    gradings.add(new RetrievalGrader.Grading(List.of(PARTIAL, IRRELEVANT), "the year"));
    RetrievalResult result = retriever(rewriter(List.of("launch year")), 1).retrieve(request());
    assertThat(result.chunks()).extracting(RetrievedChunk::chunk).containsExactly(1);
    assertThat(result.correction().verdict()).isEqualTo(RetrievalAssessment.Verdict.AMBIGUOUS);
    assertThat(result.correction().rescued()).isTrue();
  }

  @Test
  void withoutARewriteWeakEvidenceIsNotSearchedAgain() {
    searchResults.add(List.of(passage(1)));
    gradings.add(new RetrievalGrader.Grading(List.of(IRRELEVANT), null));
    assertThat(retriever(null, 1).retrieve(request()).chunks()).isEmpty();
    assertThat(searches).hasSize(1);

    searchResults.add(List.of(passage(1)));
    gradings.add(new RetrievalGrader.Grading(List.of(PARTIAL), null));
    RetrievalResult noRounds = retriever(rewriter(List.of("other")), 0).retrieve(request());
    assertThat(noRounds.chunks()).hasSize(1);
    assertThat(rewriteCalls).isEmpty();

    searchResults.add(List.of(passage(1)));
    gradings.add(new RetrievalGrader.Grading(List.of(IRRELEVANT), null));
    QueryRewriter failing = (question, previous, missing) -> { throw new IllegalStateException("down"); };
    assertThat(retriever(failing, 1).retrieve(request()).correction().searchedAgain()).isFalse();

    searchResults.add(List.of(passage(1)));
    gradings.add(new RetrievalGrader.Grading(List.of(IRRELEVANT), null));
    RetrievalResult onlyRepeats = retriever(rewriter(List.of(" when is the LAUNCH? ", "null")), 1).retrieve(request());
    assertThat(onlyRepeats.correction().searchedAgain()).isFalse();
    assertThat(searches).hasSize(4);
  }

  @Test
  void aFastAnswerDoesNotSearchAgain() {
    searchResults.add(List.of(passage(1)));
    gradings.add(new RetrievalGrader.Grading(List.of(EvidenceGrade.IRRELEVANT), "the date"));
    RetrievalResult result = retriever(rewriter(List.of("launch schedule")), 1).retrieve(
        new RetrievalRequest("When is the launch?", List.of("When is the launch?"), WORKSPACE, null, null, AnswerPreset.FAST));
    assertThat(result.correction().searchedAgain()).isFalse();
    assertThat(result.chunks()).isEmpty();
    assertThat(rewriteCalls).isEmpty();
    assertThat(searches).hasSize(1);
  }

  @Test
  void uncheckedEvidenceIsPassedThroughUnchanged() {
    searchResults.add(List.of(passage(1), passage(2)));
    gradings.add(new RetrievalGrader.Grading(List.of(RELEVANT), null)); // wrong count: unchecked
    RetrievalResult result = retriever(rewriter(List.of("x")), 1).retrieve(request());
    assertThat(result.chunks()).hasSize(2);
    assertThat(result.correction().verdict()).isEqualTo(RetrievalAssessment.Verdict.UNCHECKED);
    assertThat(result.correction().topScore()).isNull();
  }
}
