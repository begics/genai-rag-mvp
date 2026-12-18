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

  public QueryCoordinator(RagService rag, AgentService agent, OpenTelemetry openTelemetry) {
    this.rag = rag;
    this.agent = agent;
    this.tracing = new TraceOperations(openTelemetry);
  }

  public ApiModels.QueryResponse answer(QueryCommand command) {
    return rag.answer(command);
  }

  public ApiModels.AgentQueryResponse agentQuery(
      ApiModels.AgentQueryRequest request, UUID workspaceId, AnswerProgress progress) {
    AnswerProgress updates = progress == null ? AnswerProgress.NONE : progress;
    return tracing.span("agent.query", span -> executeAgent(request, workspaceId, updates, span));
  }

  private ApiModels.AgentQueryResponse executeAgent(
      ApiModels.AgentQueryRequest request, UUID workspaceId, AnswerProgress progress, Span agentSpan) {
    rag.validateQuestion(request.question());
    long planningStarted = System.nanoTime();
    AgentService.PlanningResult plan = agent.plan(request.question(), workspaceId);
    List<String> queries = plan.searchQueries();
    String plannerModelId = plan.plannerModelId();
    agentSpan.setAttribute("agent.planner_document_count", plan.documentCount());

    List<ApiModels.AgentStepResponse> steps = new ArrayList<>();
    addStep(steps, progress, step("planner", "completed", "Plan the task",
        "Selected " + queries.size() + (queries.size() == 1
            ? " workspace search query." : " workspace search queries."), planningStarted));

    long searchStarted = System.nanoTime();
    QueryCommand command = new QueryCommand(request.question(), queries, workspaceId,
        new DocumentStore.DocumentFilter(request.source(), request.documentType()),
        request.assistantMode(), progress, null);
    QueryExecutionResult result = tracing.span("agent.evidence_and_answer", span -> {
      span.setAttribute("agent.search_query_count", queries.size());
      return rag.execute(command);
    });
    for (String query : queries) {
      addStep(steps, progress, new ApiModels.AgentStepResponse(
          "workspace-search", "completed", "Search workspace knowledge",
          "Planned query: " + query + ". Executed in the bounded combined search run.", 0));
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
        answerMetadata == null ? null : answerMetadata.grounding());
    return new ApiModels.AgentQueryResponse(answer.answer(), answer.sources(), List.copyOf(steps),
        MAX_PLAN_STEPS, executionMetadata);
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
