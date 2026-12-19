package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.model.QuestionRewriter;
import com.begics.rag.observability.TraceOperations;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Resolves a follow-up question with the chat's earlier turns into a standalone question for search and answer.
 * Without earlier turns, without a rewriter, or when the rewrite fails, the question is used as asked.
 */
@Component
public class FollowUpResolver {
  private static final Logger log = LoggerFactory.getLogger(FollowUpResolver.class);
  private static final int ANSWER_CONTEXT = 600;

  private final QuestionRewriter rewriter;
  private final TraceOperations tracing;
  private final Counter rewritten;
  private final Counter failed;

  @org.springframework.beans.factory.annotation.Autowired
  public FollowUpResolver(ObjectProvider<QuestionRewriter> rewriter, OpenTelemetry openTelemetry, MeterRegistry meters) {
    this(rewriter.getIfAvailable(), openTelemetry, meters);
  }

  FollowUpResolver(QuestionRewriter rewriter, OpenTelemetry openTelemetry, MeterRegistry meters) {
    this.rewriter = rewriter;
    this.tracing = new TraceOperations(openTelemetry);
    this.rewritten = Counter.builder("rag.followup.rewrites").tag("outcome", "rewritten")
        .description("Follow-up questions resolved with earlier turns").register(meters);
    this.failed = Counter.builder("rag.followup.rewrites").tag("outcome", "failed")
        .description("Follow-up questions resolved with earlier turns").register(meters);
  }

  /** The standalone question, or the question as asked. */
  public String resolve(String question, List<ApiModels.ConversationTurn> history) {
    if (rewriter == null || history == null || history.isEmpty()) return question;
    List<QuestionRewriter.Turn> turns = history.stream()
        .map(turn -> new QuestionRewriter.Turn(turn.question(), shorten(turn.answer())))
        .toList();
    try {
      String standalone = tracing.span("rag.followup.rewrite", span -> rewriter.standalone(question, turns));
      rewritten.increment();
      return standalone;
    } catch (RuntimeException failure) {
      failed.increment();
      log.warn("Follow-up rewrite failed; searching the question as asked: {}", failure.getClass().getSimpleName());
      return question;
    }
  }

  private static String shorten(String answer) {
    if (answer == null) return "";
    return answer.length() <= ANSWER_CONTEXT ? answer : answer.substring(0, ANSWER_CONTEXT) + "…";
  }
}
