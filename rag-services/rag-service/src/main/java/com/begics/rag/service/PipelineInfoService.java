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
        base.transcriptionService(), stages(base));
  }

  private static List<PipelineStage> stages(PipelineInfoResponse info) {
    return List.of(
        new PipelineStage("Data preparation", "com.begics.rag.preparation", List.of(
            "Load: S3 object storage + Docling extraction",
            "Split: overlapping text chunks",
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
    if ("infomaniak".equalsIgnoreCase(provider)) {
      return new PipelineInfoResponse(
          "Infomaniak AI",
          "OpenAI-compatible Embeddings API",
          environment.getProperty("rag.infomaniak.embedding-model", "Not configured"),
          environment.getProperty("rag.embedding-dimensions", Integer.class, 3584),
          "Cohere-compatible Rerank API",
          environment.getProperty("rag.infomaniak.rerank-model", "Not configured"),
          "OpenAI-compatible Chat Completions API",
          environment.getProperty("rag.infomaniak.chat-model", "Not configured"),
          "Infomaniak structured-output planner · "
              + agentPlannerModel()
              + " · configured, not live health-checked",
          "Workspace hybrid search; indexed text/Markdown/CSV/PDF paragraph comparison",
          3,
          null,
          null,
          transcriptionService(provider),
          List.of());
    }
    return new PipelineInfoResponse(
        "Offline demo mode",
        "Deterministic local embedding implementation",
        "hash-based demo embeddings",
        environment.getProperty("rag.embedding-dimensions", Integer.class, 3584),
        "No external reranker call",
        "pass-through",
        "No external chat LLM call",
        "canned demo response",
        "Deterministic local single-query planner · no provider calls",
        "Workspace hybrid search; indexed text/Markdown/CSV/PDF paragraph comparison",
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
    return "Unavailable in offline mode";
  }

  private String agentPlannerModel() {
    String configured = environment.getProperty("rag.infomaniak.agent-planner-model");
    return configured == null || configured.isBlank() ? DEFAULT_AGENT_PLANNER_MODEL : configured;
  }
}
