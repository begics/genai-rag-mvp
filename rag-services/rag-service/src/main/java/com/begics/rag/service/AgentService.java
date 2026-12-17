package com.begics.rag.service;

import com.begics.rag.model.AgentPlanner;
import com.begics.rag.observability.TraceOperations;
import com.begics.rag.observability.QueryDiagnosticContext;
import com.begics.rag.store.DocumentStore;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import java.time.Duration;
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

  private final AgentPlanner planner;
  private final DocumentStore documents;
  private final TraceOperations tracing;
  private final MeterRegistry meters;

  @Autowired
  public AgentService(
      AgentPlanner planner, DocumentStore documents, OpenTelemetry openTelemetry, MeterRegistry meters) {
    this.planner = planner;
    this.documents = documents;
    this.tracing = new TraceOperations(openTelemetry);
    this.meters = meters;
  }

  public AgentService(
      AgentPlanner planner, DocumentStore documents, OpenTelemetry openTelemetry) {
    this(planner, documents, openTelemetry, new SimpleMeterRegistry());
  }

  public AgentService(
      AgentPlanner planner, DocumentStore documents) {
    this(planner, documents, OpenTelemetry.noop());
  }

  public PlanningResult plan(String question, UUID workspaceId) {
    return tracing.span("agent.plan_request", ignored -> createPlan(question, workspaceId));
  }

  private PlanningResult createPlan(String question, UUID workspaceId) {
    List<DocumentStore.IndexedDocument> indexedDocuments = tracing.span(
        "agent.list_workspace_documents",
        ignored -> documents.listIndexedDocumentsForPlanning(workspaceId, MAX_WORKSPACE_DOCUMENTS_FOR_PLANNING));
    List<AgentPlanner.AgentDocument> plannerDocuments = indexedDocuments.stream()
        .filter(document -> document.chunks() > 0)
        .limit(MAX_WORKSPACE_DOCUMENTS_FOR_PLANNING)
        .map(document -> new AgentPlanner.AgentDocument(
            document.id(), filename(document.source()), extension(document.source())))
        .toList();
    AgentPlanner.AgentPlan plan;
    long plannerCallStarted = System.nanoTime();
    try {
      plan = QueryDiagnosticContext.stage("plan", () -> tracing.span("agent.plan", span -> {
        span.setAttribute("agent.planner_document_count", plannerDocuments.size());
        return planner.plan(question, plannerDocuments);
      }));
    } catch (AgentPlanner.PlannerUnavailableException exception) {
      recordPlanStage(plannerCallStarted);
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
          "Agent planner is unavailable", exception);
    } catch (AgentPlanner.InvalidPlanException exception) {
      recordPlanStage(plannerCallStarted);
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
          "Agent planner returned invalid structured output", exception);
    }
    recordPlanStage(plannerCallStarted);
    long plannerDurationMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - plannerCallStarted);
    String plannerModelId = modelId(planner.modelId());
    QueryDiagnosticContext.plannerCompleted(plannerModelId, plannerDurationMs);
    return new PlanningResult(validatePlan(plan), plannerModelId, plannerDocuments.size());
  }

  private void recordPlanStage(long startedNanos) {
    Timer.builder("rag.query.stage.duration")
        .description("Duration of one RAG query stage")
        .tag("stage", "plan")
        .publishPercentileHistogram()
        .register(meters)
        .record(Duration.ofNanos(System.nanoTime() - startedNanos));
  }

  public record PlanningResult(List<String> searchQueries, String plannerModelId, int documentCount) {
    public PlanningResult {
      searchQueries = List.copyOf(searchQueries);
    }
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
}
