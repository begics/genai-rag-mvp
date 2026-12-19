package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.store.DocumentStore;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class QueryCoordinator {
  private static final int MAX_PLAN_STEPS = 5;

  private final RagService rag;
  private final AgentService agent;
  private final TraceOperations tracing;
  private final FollowUpResolver followUps;

  public QueryCoordinator(RagService rag, AgentService agent, OpenTelemetry openTelemetry) {
    this(rag, agent, openTelemetry, null);
  }

  @org.springframework.beans.factory.annotation.Autowired
  public QueryCoordinator(RagService rag, AgentService agent, OpenTelemetry openTelemetry, FollowUpResolver followUps) {
    this.rag = rag;
    this.agent = agent;
    this.tracing = new TraceOperations(openTelemetry);
    this.followUps = followUps;
  }

  /** Answers a question; a follow-up with earlier turns is first rewritten into a standalone question. */
  public ApiModels.QueryResponse answer(QueryCommand command) {
    String standalone = standalone(command.question(), command.history());
    ApiModels.QueryResponse response = rag.answer(command.standalone(standalone));
    return withStandalone(response, command.question(), standalone);
  }

  private String standalone(String question, java.util.List<ApiModels.ConversationTurn> history) {
    if (followUps == null || history == null || history.isEmpty()) return question;
    rag.validateQuestion(question);
    return followUps.resolve(question, history);
  }

  private static ApiModels.QueryResponse withStandalone(ApiModels.QueryResponse response, String asked, String standalone) {
    if (standalone.equals(asked)) return response;
    ApiModels.ExecutionMetadata metadata = response.executionMetadata() == null
        ? new ApiModels.ExecutionMetadata(null, null, null, null, null, null, null, null, standalone)
        : response.executionMetadata().withStandaloneQuestion(standalone);
    return new ApiModels.QueryResponse(response.answer(), response.sources(), metadata);
  }

  public ApiModels.AgentQueryResponse agentQuery(
      ApiModels.AgentQueryRequest request, UUID workspaceId, AnswerProgress progress) {
    return agentQuery(request, workspaceId, progress, false);
  }

  /** {@code mayImportPapers}: the caller may import papers, so paper suggestions may be offered. */
  public ApiModels.AgentQueryResponse agentQuery(
      ApiModels.AgentQueryRequest request, UUID workspaceId, AnswerProgress progress, boolean mayImportPapers) {
    AnswerProgress updates = progress == null ? AnswerProgress.NONE : progress;
    return tracing.span("agent.query", span -> executeAgent(request, workspaceId, updates, mayImportPapers, span));
  }

  private ApiModels.AgentQueryResponse executeAgent(
      ApiModels.AgentQueryRequest request, UUID workspaceId, AnswerProgress progress, boolean mayImportPapers,
      Span agentSpan) {
    rag.validateQuestion(request.question());
    com.begics.rag.retrieval.AnswerPreset preset = QueryCommand.preset(request.preset());
    String question = standalone(request.question(), request.history());
    long planningStarted = System.nanoTime();
    AgentService.PlanningResult plan = agent.plan(question, workspaceId);
    List<String> queries = plan.searchQueries();
    String plannerModelId = plan.plannerModelId();
    agentSpan.setAttribute("agent.planner_document_count", plan.documentCount());

    List<ApiModels.AgentStepResponse> steps = new ArrayList<>();
    addStep(steps, progress, step("planner", "completed", "Plan the task",
        "Selected " + queries.size() + (queries.size() == 1
            ? " workspace search query." : " workspace search queries."), planningStarted));

    long searchStarted = System.nanoTime();
    QueryCommand command = new QueryCommand(question, queries, workspaceId,
        new DocumentStore.DocumentFilter(request.source(), request.documentType(), request.sources()),
        request.assistantMode(), progress, null, mayImportPapers, java.util.List.of(),
        Boolean.TRUE.equals(request.noCache()), preset);
    QueryExecutionResult result = tracing.span("agent.evidence_and_answer", span -> {
      span.setAttribute("agent.search_query_count", queries.size());
      return rag.execute(command);
    });
    for (String query : queries) {
      addStep(steps, progress, new ApiModels.AgentStepResponse(
          "workspace-search", "completed", "Search workspace knowledge",
          "Planned query: " + query + ". Executed in the bounded combined search run.", 0));
    }
    ApiModels.RetrievalCheck check = result.response().executionMetadata() == null
        ? null : result.response().executionMetadata().retrieval();
    if (check != null && !"UNCHECKED".equals(check.verdict())) {
      addStep(steps, progress, new ApiModels.AgentStepResponse("evidence-check", "completed", "Check evidence",
          evidenceDetail(check.firstVerdict()), 0));
      if (check.searchedAgain()) {
        addStep(steps, progress, new ApiModels.AgentStepResponse("workspace-search", "completed", "Search again",
            "Search again with: " + String.join("; ", check.rewrittenQueries()) + ". "
                + evidenceDetail(check.verdict()), 0));
      }
    }
    String detail = switch (result.outcome()) {
      case NO_EVIDENCE ->
          "Executed all planned searches; no supporting passages were found, so the assistant abstained.";
      case UNGROUNDED ->
          "Executed all planned searches and reranked passages; grounding verification did not confirm support, so the assistant abstained.";
      case ANSWERED, CACHED ->
          "Executed all planned searches, merged and reranked passages, then generated an answer with source references.";
    };
    addStep(steps, progress, step("evidence-and-answer", "completed", "Retrieve, rank evidence, and answer",
        detail, searchStarted));
    agentSpan.setAttribute("agent.outcome", result.outcome() == QueryExecutionResult.Outcome.CACHED
        ? QueryExecutionResult.Outcome.ANSWERED.label() : result.outcome().label());
    ApiModels.QueryResponse answer = result.response();
    agentSpan.setAttribute("agent.source_count", answer.sources().size());
    ApiModels.ExecutionMetadata answerMetadata = answer.executionMetadata();
    ApiModels.ExecutionMetadata executionMetadata = new ApiModels.ExecutionMetadata(
        answerMetadata == null ? null : answerMetadata.answerModelId(),
        plannerModelId,
        answerMetadata == null ? null : answerMetadata.groundingModelId(),
        answerMetadata == null ? null : answerMetadata.answerCacheHit(),
        answerMetadata == null ? null : answerMetadata.diagnosticId(),
        answerMetadata == null ? null : answerMetadata.traceId(),
        answerMetadata == null ? null : answerMetadata.grounding(),
        answerMetadata == null ? null : answerMetadata.retrieval(),
        question.equals(request.question()) ? null : question);
    return new ApiModels.AgentQueryResponse(answer.answer(), answer.sources(), List.copyOf(steps),
        MAX_PLAN_STEPS, executionMetadata);
  }

  private static String evidenceDetail(String verdict) {
    return switch (verdict == null ? "" : verdict) {
      case "CORRECT" -> "The passages found fit the question.";
      case "AMBIGUOUS" -> "The passages found are on the topic but only partly answer the question.";
      case "INCORRECT" -> "The passages found do not answer the question.";
      default -> "The passages could not be checked.";
    };
  }

  private static void addStep(
      List<ApiModels.AgentStepResponse> steps, AnswerProgress progress, ApiModels.AgentStepResponse step) {
    steps.add(step);
    progress.step(step);
  }

  private static ApiModels.AgentStepResponse step(
      String tool, String status, String title, String detail, long startedNanos) {
    return new ApiModels.AgentStepResponse(
        tool, status, title, detail, Math.max(0, (System.nanoTime() - startedNanos) / 1_000_000));
  }
}
