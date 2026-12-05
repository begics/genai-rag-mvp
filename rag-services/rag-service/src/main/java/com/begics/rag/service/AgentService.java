package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.contract.FileWorkflowDocumentComparison;
import com.begics.rag.model.AgentPlanner;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.observability.QueryDiagnosticContext;
import com.begics.rag.store.DocumentStore;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AgentService {
  private static final int MAX_SEARCH_QUERIES = 3;
  private static final int MAX_WORKSPACE_DOCUMENTS_FOR_PLANNING = 100;
  private static final int MAX_PLAN_STEPS = 6;

  private final AgentPlanner planner;
  private final DocumentStore documents;
  private final RagService rag;
  private final FileWorkflowDocumentComparison comparison;
  private final TraceOperations tracing;

  @Autowired
  public AgentService(
      AgentPlanner planner, DocumentStore documents, RagService rag, FileWorkflowDocumentComparison comparison,
      OpenTelemetry openTelemetry) {
    this.planner = planner;
    this.documents = documents;
    this.rag = rag;
    this.comparison = comparison;
    this.tracing = new TraceOperations(openTelemetry);
  }

  public AgentService(
      AgentPlanner planner, DocumentStore documents, RagService rag, FileWorkflowDocumentComparison comparison) {
    this(planner, documents, rag, comparison, OpenTelemetry.noop());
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
    rag.validateQuestion(request.question());
    rag.validateModel(request.chatModel());
    AgentPlanner selectedPlanner;
    try {
      selectedPlanner = request.plannerModel() == null || request.plannerModel().isBlank()
          ? planner : planner.select(request.plannerModel());
    } catch (IllegalArgumentException exception) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Planner model is not enabled");
    }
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
        return selectedPlanner.plan(request.question(), plannerDocuments);
      }));
    } catch (AgentPlanner.PlannerUnavailableException exception) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
          "Agent planner is unavailable", exception);
    } catch (AgentPlanner.InvalidPlanException exception) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
          "Agent planner returned invalid structured output", exception);
    }
    long plannerDurationMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - plannerCallStarted);
    String plannerModelId = modelId(selectedPlanner.modelId());
    QueryDiagnosticContext.plannerCompleted(plannerModelId, plannerDurationMs);
    List<String> queries = validatePlan(plan, indexedDocuments, plannerDocuments);
    List<ApiModels.AgentStepResponse> steps = new ArrayList<>() {
      @Override
      public boolean add(ApiModels.AgentStepResponse step) {
        progress.step(step);
        return super.add(step);
      }
    };
    steps.add(step("planner", "completed", "Plan the task",
        "Selected " + queries.size() + (queries.size() == 1 ? " workspace search query" : " workspace search queries")
            + " and checked whether a document comparison is needed.",
        planningStarted));

    ApiModels.DocumentCompareResponse compareResult =
        executeComparison(plan, indexedDocuments, workspaceId, steps);
    long searchStarted = System.nanoTime();
    QueryExecutionResult result = tracing.span("agent.evidence_and_answer", span -> {
      span.setAttribute("agent.search_query_count", queries.size());
      return rag.queryWithSearchQueries(
          request.question(), queries, workspaceId,
          new DocumentStore.DocumentFilter(request.source(), request.documentType()),
          request.assistantMode(), progress, request.chatModel());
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
        compareResult, MAX_PLAN_STEPS, executionMetadata);
  }

  private static String modelId(String value) {
    return value == null || value.isBlank() ? null : value;
  }

  private ApiModels.DocumentCompareResponse executeComparison(
      AgentPlanner.AgentPlan plan, List<DocumentStore.IndexedDocument> indexedDocuments,
      UUID workspaceId, List<ApiModels.AgentStepResponse> steps) {
    if (plan.firstDocumentId() == null && plan.secondDocumentId() == null) {
      steps.add(new ApiModels.AgentStepResponse(
          "document-compare", "not-needed", "Compare documents",
          "Not selected for this question.", 0));
      return null;
    }
    long started = System.nanoTime();
    Map<String, DocumentStore.IndexedDocument> byId = indexedDocuments.stream()
        .collect(Collectors.toMap(DocumentStore.IndexedDocument::id, Function.identity(), (first, ignored) -> first));
    DocumentStore.IndexedDocument first = byId.get(plan.firstDocumentId());
    DocumentStore.IndexedDocument second = byId.get(plan.secondDocumentId());
    if (first == null || second == null || first.id().equals(second.id())
        || !isComparable(first.source()) || !isComparable(second.source())) {
      steps.add(step("document-compare", "skipped", "Compare documents",
          "Skipped because the plan did not identify two different indexed text, Markdown, CSV, or PDF files in this workspace.",
          started));
      return null;
    }
    ApiModels.DocumentCompareResponse result;
    try {
      result = tracing.span("agent.document_compare", span -> {
        span.setAttribute("agent.compare.document_count", 2);
        return comparison.compare(
            new ApiModels.DocumentCompareRequest(first.source(), second.source()), workspaceId);
      });
    } catch (ResponseStatusException exception) {
      if (exception.getStatusCode().value() != HttpStatus.NOT_FOUND.value()) {
        throw exception;
      }
      // Documents indexed from text have no stored original to compare; the answer still uses search.
      steps.add(step("document-compare", "skipped", "Compare documents",
          "Skipped because the original file of a selected document is not stored.", started));
      return null;
    }
    String rationale = plan.comparisonRationale() == null ? "" : plan.comparisonRationale().strip();
    if (rationale.length() > 240) rationale = rationale.substring(0, 240);
    steps.add(step("document-compare", "completed", "Compare documents",
        rationale.isBlank()
            ? "Compared exact paragraphs in the two workspace documents."
            : rationale + " Exact paragraph comparison was used.",
        started));
    return result;
  }

  private static List<String> validatePlan(
      AgentPlanner.AgentPlan plan, List<DocumentStore.IndexedDocument> indexedDocuments,
      List<AgentPlanner.AgentDocument> plannerDocuments) {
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
    validateComparison(plan, indexedDocuments, plannerDocuments);
    return List.copyOf(unique);
  }

  private static void validateComparison(
      AgentPlanner.AgentPlan plan, List<DocumentStore.IndexedDocument> indexedDocuments,
      List<AgentPlanner.AgentDocument> plannerDocuments) {
    if (plan.firstDocumentId() == null && plan.secondDocumentId() == null) {
      return;
    }
    if (plan.firstDocumentId() == null || plan.secondDocumentId() == null
        || plan.firstDocumentId().equals(plan.secondDocumentId())) {
      throw invalidComparisonPlan();
    }
    Map<String, DocumentStore.IndexedDocument> byId = indexedDocuments.stream()
        .collect(Collectors.toMap(DocumentStore.IndexedDocument::id, Function.identity(), (first, ignored) -> first));
    Set<String> plannerDocumentIds = plannerDocuments.stream()
        .map(AgentPlanner.AgentDocument::id)
        .collect(Collectors.toSet());
    DocumentStore.IndexedDocument first = byId.get(plan.firstDocumentId());
    DocumentStore.IndexedDocument second = byId.get(plan.secondDocumentId());
    if (!plannerDocumentIds.contains(plan.firstDocumentId())
        || !plannerDocumentIds.contains(plan.secondDocumentId())
        || first == null || second == null || first.chunks() <= 0 || second.chunks() <= 0
        || !isComparable(first.source()) || !isComparable(second.source())) {
      throw invalidComparisonPlan();
    }
  }

  private static ResponseStatusException invalidComparisonPlan() {
    return new ResponseStatusException(HttpStatus.BAD_GATEWAY,
        "Agent planner returned invalid workspace document IDs for comparison");
  }

  private static boolean isComparable(String source) {
    String lower = source.toLowerCase(java.util.Locale.ROOT);
    return lower.endsWith(".txt") || lower.endsWith(".md")
        || lower.endsWith(".csv") || lower.endsWith(".pdf");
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
