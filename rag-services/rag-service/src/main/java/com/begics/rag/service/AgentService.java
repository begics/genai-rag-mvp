package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.model.AgentPlanner;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.observability.QueryDiagnosticContext;
import com.begics.rag.store.DocumentStore;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AgentService {
  private static final int MAX_SEARCH_QUERIES = 3;
  private static final int MAX_WORKSPACE_DOCUMENTS_FOR_PLANNING = 100;
  private static final int MAX_PLAN_STEPS = 5;

  private final AgentPlanner planner;
  private final DocumentStore documents;
  private final QueryCoordinator coordinator;
  private final TraceOperations tracing;

  @Autowired
  public AgentService(
      AgentPlanner planner, DocumentStore documents, QueryCoordinator coordinator,
      OpenTelemetry openTelemetry) {
    this.planner = planner;
    this.documents = documents;
    this.coordinator = coordinator;
    this.tracing = new TraceOperations(openTelemetry);
  }

  public AgentService(
      AgentPlanner planner, DocumentStore documents, RagService rag) {
    this(planner, documents, new QueryCoordinator(rag), OpenTelemetry.noop());
  }

  public AgentService(
      AgentPlanner planner, DocumentStore documents, QueryCoordinator coordinator) {
    this(planner, documents, coordinator, OpenTelemetry.noop());
  }

  public ApiModels.AgentQueryResponse query(ApiModels.AgentQueryRequest request, UUID workspaceId) {
    return query(request, workspaceId, AnswerProgress.NONE);
  }

  public ApiModels.AgentQueryResponse query(
      ApiModels.AgentQueryRequest request, UUID workspaceId, AnswerProgress progress) {
    return tracing.span("agent.query", span -> executeQuery(request, workspaceId, span, progress));
  }

  private ApiModels.AgentQueryResponse executeQuery(
      ApiModels.AgentQueryRequest request, UUID workspaceId, Span agentSpan, AnswerProgress progress) {
    coordinator.validateQuestion(request.question());
    long planningStarted = System.nanoTime();
    List<DocumentStore.IndexedDocument> indexedDocuments = tracing.span(
        "agent.list_workspace_documents",
        ignored -> documents.listIndexedDocumentsForPlanning(workspaceId, MAX_WORKSPACE_DOCUMENTS_FOR_PLANNING));
    List<AgentPlanner.AgentDocument> plannerDocuments = indexedDocuments.stream()
        .filter(document -> document.chunks() > 0)
        .limit(MAX_WORKSPACE_DOCUMENTS_FOR_PLANNING)
        .map(document -> new AgentPlanner.AgentDocument(
            document.id(), filename(document.source()), extension(document.source())))
        .toList();
    agentSpan.setAttribute("agent.planner_document_count", plannerDocuments.size());
    AgentPlanner.AgentPlan plan;
    long plannerCallStarted = System.nanoTime();
    try {
      plan = QueryDiagnosticContext.stage("plan", () -> tracing.span("agent.plan", span -> {
        span.setAttribute("agent.planner_document_count", plannerDocuments.size());
        return planner.plan(request.question(), plannerDocuments);
      }));
    } catch (AgentPlanner.PlannerUnavailableException exception) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
          "Agent planner is unavailable", exception);
    } catch (AgentPlanner.InvalidPlanException exception) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
          "Agent planner returned invalid structured output", exception);
    }
    long plannerDurationMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - plannerCallStarted);
    String plannerModelId = modelId(planner.modelId());
    QueryDiagnosticContext.plannerCompleted(plannerModelId, plannerDurationMs);
    List<String> queries = validatePlan(plan);
    List<ApiModels.AgentStepResponse> steps = new ArrayList<>() {
      @Override
      public boolean add(ApiModels.AgentStepResponse step) {
        progress.step(step);
        return super.add(step);
      }
    };
    steps.add(step("planner", "completed", "Plan the task",
        "Selected " + queries.size() + (queries.size() == 1 ? " workspace search query." : " workspace search queries."),
        planningStarted));

    long searchStarted = System.nanoTime();
    QueryExecutionResult result = tracing.span("agent.evidence_and_answer", span -> {
      span.setAttribute("agent.search_query_count", queries.size());
      return coordinator.execute(new QueryCommand(request.question(), queries, workspaceId,
          new DocumentStore.DocumentFilter(request.source(), request.documentType()),
          request.assistantMode(), progress, null));
    });
    for (String query : queries) {
      steps.add(new ApiModels.AgentStepResponse(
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
    steps.add(step("evidence-and-answer", "completed", "Retrieve, rank evidence, and answer", detail, searchStarted));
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
        answerMetadata == null ? null : answerMetadata.traceId());
    return new ApiModels.AgentQueryResponse(answer.answer(), answer.sources(), List.copyOf(steps),
        MAX_PLAN_STEPS, executionMetadata);
  }

  private static String modelId(String value) {
    return value == null || value.isBlank() ? null : value;
  }

  private static List<String> validatePlan(AgentPlanner.AgentPlan plan) {
    if (plan == null || plan.searchQueries() == null || plan.searchQueries().isEmpty()
        || plan.searchQueries().size() > MAX_SEARCH_QUERIES) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Agent planner returned an invalid search plan");
    }
    LinkedHashSet<String> unique = new LinkedHashSet<>();
    for (String query : plan.searchQueries()) {
      if (!AgentPlanner.isUsableSearchQuery(query)) {
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Agent planner returned an invalid search query");
      }
      unique.add(query.strip());
    }
    if (unique.isEmpty()) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Agent planner returned an empty search plan");
    }
    return List.copyOf(unique);
  }

  private static String filename(String source) {
    return source.substring(source.lastIndexOf('/') + 1);
  }

  private static String extension(String source) {
    int dot = source.lastIndexOf('.');
    return dot < 0 ? "" : source.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
  }

  private static ApiModels.AgentStepResponse step(
      String tool, String status, String title, String detail, long startedNanos) {
    return new ApiModels.AgentStepResponse(
        tool, status, title, detail, Math.max(0, (System.nanoTime() - startedNanos) / 1_000_000));
  }
}
