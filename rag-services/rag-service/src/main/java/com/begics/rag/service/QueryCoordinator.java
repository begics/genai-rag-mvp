package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.retrieval.AnswerPreset;
import com.begics.rag.retrieval.DifficultyRouter;
import com.begics.rag.store.DocumentStore;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class QueryCoordinator {
  private static final int MAX_PLAN_STEPS = 5;

  private final RagService rag;
  private final AgentService agent;
  private final TraceOperations tracing;
  private final FollowUpResolver followUps;
  private final DifficultyRouter router;

  public QueryCoordinator(RagService rag, AgentService agent, OpenTelemetry openTelemetry) {
    this(rag, agent, openTelemetry, null, DifficultyRouter.disabled());
  }

  public QueryCoordinator(RagService rag, AgentService agent, OpenTelemetry openTelemetry, FollowUpResolver followUps) {
    this(rag, agent, openTelemetry, followUps, DifficultyRouter.disabled());
  }

  @org.springframework.beans.factory.annotation.Autowired
  public QueryCoordinator(RagService rag, AgentService agent, OpenTelemetry openTelemetry, FollowUpResolver followUps,
      ObjectProvider<DifficultyRouter> router) {
    this(rag, agent, openTelemetry, followUps, router == null ? DifficultyRouter.disabled()
        : router.getIfAvailable(DifficultyRouter::disabled));
  }

  public QueryCoordinator(RagService rag, AgentService agent, OpenTelemetry openTelemetry, FollowUpResolver followUps,
      DifficultyRouter router) {
    this.rag = rag;
    this.agent = agent;
    this.tracing = new TraceOperations(openTelemetry);
    this.followUps = followUps;
    this.router = router == null ? DifficultyRouter.disabled() : router;
  }

  /** Answers a question; a follow-up with earlier turns is first rewritten into a standalone question. */
  public ApiModels.QueryResponse answer(QueryCommand command) {
    String standalone = standalone(command.question(), command.history());
    QueryCommand resolved = command.standalone(standalone);
    if (!resolved.presetExplicit()) {
      DifficultyRouter.RoutingResult routed = router.resolve(standalone);
      resolved = resolved.withPreset(routed.preset());
    }
    ApiModels.QueryResponse response = withPreset(rag.answer(resolved), resolved.preset());
    return withStandalone(response, command.question(), standalone);
  }

  /** Records the preset the question ran with, so a client (and the ablation) can see what the router chose. */
  private static ApiModels.QueryResponse withPreset(ApiModels.QueryResponse response, AnswerPreset preset) {
    if (response == null || preset == null) return response;
    ApiModels.ExecutionMetadata metadata = response.executionMetadata() == null
        ? new ApiModels.ExecutionMetadata(null, null, null, null, null, null, null).withPreset(preset.name())
        : response.executionMetadata().withPreset(preset.name());
    return new ApiModels.QueryResponse(response.answer(), response.sources(), metadata);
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
    boolean explicitPreset = !DifficultyRouter.isAutoOrBlank(request.preset());
    AnswerPreset preset = explicitPreset ? QueryCommand.preset(request.preset()) : AnswerPreset.BALANCED;
    String question = standalone(request.question(), request.history());
    if (!explicitPreset) {
      DifficultyRouter.RoutingResult routed = router.resolve(question);
      preset = routed.preset();
      agentSpan.setAttribute("rag.router.source", routed.source());
      agentSpan.setAttribute("rag.router.preset", preset.name());
      if (routed.decision() != null) {
        agentSpan.setAttribute("rag.router.classifier", routed.decision().classifier());
        agentSpan.setAttribute("rag.router.confidence", routed.decision().confidence());
      }
    } else {
      agentSpan.setAttribute("rag.router.source", "explicit");
      agentSpan.setAttribute("rag.router.preset", preset.name());
    }
    List<ApiModels.AgentStepResponse> steps = new ArrayList<>();
    List<String> queries;
    String plannerModelId = null;
    // Planning belongs to Deep. When the caller asked for "auto" and the router chose less, one search with the
    // question itself is enough, and the planner call is saved. A request without a preset still plans, as before.
    boolean planned = explicitPreset || preset == AnswerPreset.DEEP || !DifficultyRouter.isAuto(request.preset());
    agentSpan.setAttribute("agent.planned", planned);
    if (planned) {
      long planningStarted = System.nanoTime();
      AgentService.PlanningResult plan = agent.plan(question, workspaceId);
      queries = plan.searchQueries();
      plannerModelId = plan.plannerModelId();
      agentSpan.setAttribute("agent.planner_document_count", plan.documentCount());
      addStep(steps, progress, step("planner", "completed", "Plan the task",
          "Selected " + queries.size() + (queries.size() == 1
              ? " workspace search query." : " workspace search queries."), planningStarted));
    } else {
      queries = List.of(question);
      addStep(steps, progress, new ApiModels.AgentStepResponse("router", "completed", "Choose the depth",
          "Chose " + preset.name().charAt(0) + preset.name().substring(1).toLowerCase(java.util.Locale.ROOT)
              + ": one focused search, without planning.", 0));
    }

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
        question.equals(request.question()) ? null : question,
        answerMetadata == null ? null : answerMetadata.groundingRetry(),
        preset.name());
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
