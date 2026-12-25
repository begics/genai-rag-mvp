package com.begics.rag.service;

import com.begics.rag.contract.ApiModels.PipelineInfoResponse;
import com.begics.rag.contract.ApiModels.PipelineStage;
import java.util.List;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

@Service
public class PipelineInfoService {
  private static final String DEFAULT_AGENT_PLANNER_MODEL =
      "google/gemma-4-31B-it";

  private final Environment environment;

  public PipelineInfoService(Environment environment) {
    this.environment = environment;
  }

  public PipelineInfoResponse current() {
    PipelineInfoResponse base = providerSettings();
    return new PipelineInfoResponse(
        base.provider(), base.embeddingService(), base.embeddingModel(),
        base.embeddingDimensions(), base.rerankService(), base.rerankModel(),
        base.chatService(), base.chatModel(), base.agentPlanner(), base.agentTools(),
        base.maxAgentSearches(), base.chatContextTokens(), base.agentPlannerContextTokens(),
        base.transcriptionService(), stages(base, enrichmentLabel()));
  }

  private static List<PipelineStage> stages(PipelineInfoResponse info, String enrichmentLabel) {
    return List.of(
        new PipelineStage("Data preparation", "com.begics.rag.preparation", List.of(
            "Load: S3 object storage + Docling extraction",
            "Split: heading-aware overlapping text chunks",
            enrichmentLabel,
            "Embed: " + info.embeddingModel(),
            "Store: PostgreSQL pgvector + full-text index")),
        new PipelineStage("Retrieval", "com.begics.rag.retrieval", List.of(
            "Query embedding: " + info.embeddingModel(),
            "Hybrid search with workspace metadata filter",
            "Rerank: " + info.rerankModel())),
        new PipelineStage("Generation", "com.begics.rag.generation", List.of(
            "Context assembly from ranked passages",
            "LLM: " + info.chatModel(),
            "Grounding check and source citations")));
  }

  private PipelineInfoResponse providerSettings() {
    String provider = environment.getProperty("rag.provider", "offline");
    if ("local".equalsIgnoreCase(provider)) {
      return new PipelineInfoResponse(
          "Local OpenAI-compatible APIs",
          "Local OpenAI-compatible Embeddings API",
          environment.getProperty("rag.local.embedding-model", "Not configured"),
          environment.getProperty("rag.embedding-dimensions", Integer.class, 800),
          "No external reranker call",
          "pass-through",
          "Local OpenAI-compatible Chat Completions API",
          environment.getProperty("rag.local.chat-model", "Not configured"),
          "Deterministic local single-query planner · no provider calls",
          "Workspace hybrid search",
          3,
          null,
          null,
          transcriptionService(provider),
          List.of());
    }
    if ("infomaniak".equalsIgnoreCase(provider)) {
      String localAnswerModel = environment.getProperty("rag.local-answers.model", "").strip();
      return new PipelineInfoResponse(
          "Infomaniak AI",
          "OpenAI-compatible Embeddings API",
          environment.getProperty("rag.infomaniak.embedding-model", "Not configured"),
          environment.getProperty("rag.embedding-dimensions", Integer.class, 800),
          "Cohere-compatible Rerank API",
          environment.getProperty("rag.infomaniak.rerank-model", "Not configured"),
          localAnswerModel.isEmpty()
              ? "OpenAI-compatible Chat Completions API" : "Local OpenAI-compatible Chat Completions API",
          localAnswerModel.isEmpty()
              ? environment.getProperty("rag.infomaniak.chat-model", "Not configured") : localAnswerModel,
          "Infomaniak structured-output planner · "
              + agentPlannerModel()
              + " · configured, not live health-checked",
          "Workspace hybrid search",
          3,
          null,
          null,
          transcriptionService(provider),
          List.of());
    }
    return new PipelineInfoResponse(
        "Offline test mode",
        "Deterministic local embedding implementation",
        "hash-based test embeddings",
        environment.getProperty("rag.embedding-dimensions", Integer.class, 800),
        "No external reranker call",
        "pass-through",
        "No external chat LLM call",
        "canned test response",
        "Deterministic local single-query planner · no provider calls",
        "Workspace hybrid search",
        3,
        null,
        null,
        transcriptionService(provider),
        List.of());
  }

  private String transcriptionService(String provider) {
    if ("infomaniak".equalsIgnoreCase(provider)) {
      return "Infomaniak Whisper API";
    }
    if ("local".equalsIgnoreCase(provider)) {
      return "Unavailable in local model mode";
    }
    return "Unavailable in offline mode";
  }

  private String agentPlannerModel() {
    String configured = environment.getProperty("rag.infomaniak.agent-planner-model");
    return configured == null || configured.isBlank() ? DEFAULT_AGENT_PLANNER_MODEL : configured;
  }

  private String enrichmentLabel() {
    boolean enabled = environment.getProperty("rag.enrichment.enabled", Boolean.class, false);
    if (!enabled) return "Context enrichment: disabled";
    int maxChunks = environment.getProperty("rag.enrichment.max-chunks", Integer.class, 100);
    int contextChunks = environment.getProperty("rag.enrichment.context-chunks", Integer.class, 1);
    int passes = environment.getProperty("rag.enrichment.passes", Integer.class, 2);
    return "Context enrichment: " + passes + "-pass verified Q/A · "
        + maxChunks + " chunks · " + contextChunks + " adjacent chunk(s)";
  }
}
