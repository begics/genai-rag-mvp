package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class PipelineInfoServiceTest {
  private static final String DEFAULT_PLANNER_MODEL = "google/gemma-4-31B-it";

  @Test
  void reportsTheDefaultPlannerAndKeepsTheAnswerModelVisible() {
    var environment = new MockEnvironment()
        .withProperty("rag.provider", "infomaniak")
        .withProperty("rag.infomaniak.chat-model", "google/gemma-4-31B-it");

    var result = new PipelineInfoService(environment).current();

    assertThat(result.chatModel()).isEqualTo("google/gemma-4-31B-it");
    assertThat(result.agentPlanner()).contains(DEFAULT_PLANNER_MODEL);
    assertThat(result.agentPlanner()).contains("configured, not live health-checked");
    assertThat(result.transcriptionService()).isEqualTo("Infomaniak Whisper API");
  }

  @Test
  void namesTheLocalAnswerModelWhileSearchStaysHosted() {
    var environment = new MockEnvironment()
        .withProperty("rag.provider", "infomaniak")
        .withProperty("rag.infomaniak.chat-model", "answer-model")
        .withProperty("rag.infomaniak.embedding-model", "hosted-embedding")
        .withProperty("rag.local-answers.model", "local-model");

    var result = new PipelineInfoService(environment).current();

    assertThat(result.chatModel()).isEqualTo("local-model");
    assertThat(result.chatService()).isEqualTo("Local OpenAI-compatible Chat Completions API");
    assertThat(result.embeddingModel()).isEqualTo("hosted-embedding");
  }

  @Test
  void reportsDeploymentFixedPlannerSeparatelyFromTheAnswerModel() {
    var environment = new MockEnvironment()
        .withProperty("rag.provider", "infomaniak")
        .withProperty("rag.infomaniak.chat-model", "answer-model")
        .withProperty("rag.infomaniak.agent-planner-model", "planner-model");

    var result = new PipelineInfoService(environment).current();

    assertThat(result.chatModel()).isEqualTo("answer-model");
    assertThat(result.agentPlanner()).contains("planner-model");
  }

  @Test
  void reportsAnEmptyPlannerAssignmentAsTheDeploymentDefault() {
    var environment = new MockEnvironment()
        .withProperty("rag.provider", "infomaniak")
        .withProperty("rag.infomaniak.agent-planner-model", "");

    assertThat(new PipelineInfoService(environment).current().agentPlanner())
        .contains(DEFAULT_PLANNER_MODEL);
  }

  @Test
  void doesNotAdvertiseAnUnsupportedProviderAsAnAvailableModelRoute() {
    var environment = new MockEnvironment()
        .withProperty("rag.provider", "ollama")
        .withProperty("rag.ollama.chat-model", "request-selectable-model");

    var result = new PipelineInfoService(environment).current();

    assertThat(result.provider()).isEqualTo("Offline test mode");
    assertThat(result.chatModel()).isEqualTo("canned test response");
    assertThat(result.chatModel()).doesNotContain("request-selectable-model");
  }

  @Test
  void keepsOfflineModeDeterministicAndDoesNotAdvertiseTheInfomaniakPlanner() {
    var environment = new MockEnvironment().withProperty("rag.provider", "offline");

    var result = new PipelineInfoService(environment).current();

    assertThat(result.agentPlanner()).contains("Deterministic local single-query planner");
    assertThat(result.agentPlanner()).doesNotContain(DEFAULT_PLANNER_MODEL);
    assertThat(result.transcriptionService()).isEqualTo("Unavailable in offline mode");
  }

  @Test
  void reportsLocalChatAndEmbeddingModelsSeparatelyFromTheOfflinePlanner() {
    var environment = new MockEnvironment()
        .withProperty("rag.provider", "local")
        .withProperty("rag.local.chat-model", "mlx-chat")
        .withProperty("rag.local.embedding-model", "local-embedder");

    var result = new PipelineInfoService(environment).current();

    assertThat(result.provider()).isEqualTo("Local OpenAI-compatible APIs");
    assertThat(result.chatService()).isEqualTo("Local OpenAI-compatible Chat Completions API");
    assertThat(result.chatModel()).isEqualTo("mlx-chat");
    assertThat(result.embeddingModel()).isEqualTo("local-embedder");
    assertThat(result.agentPlanner()).contains("Deterministic local single-query planner");
    assertThat(result.transcriptionService()).isEqualTo("Unavailable in local model mode");
  }

  @Test
  void keepsTheOfflinePlannerDeterministicEvenWhenLegacyProviderSettingsArePresent() {
    var environment = new MockEnvironment()
        .withProperty("rag.provider", "offline")
        .withProperty("rag.offline-agent-planner.provider", "ollama")
        .withProperty("rag.offline-agent-planner.ollama.model", "legacy-model");

    var result = new PipelineInfoService(environment).current();

    assertThat(result.agentPlanner()).contains("Deterministic local single-query planner");
    assertThat(result.agentPlanner()).doesNotContain("legacy-model");
    assertThat(result.chatContextTokens()).isNull();
    assertThat(result.agentPlannerContextTokens()).isNull();
    assertThat(result.chatModel()).isEqualTo("canned test response");
  }

  @Test
  void groupsComponentsIntoTheThreeRagStages() {
    var environment = new MockEnvironment()
        .withProperty("rag.provider", "infomaniak")
        .withProperty("rag.infomaniak.chat-model", "answer-model");

    var stages = new PipelineInfoService(environment).current().stages();

    assertThat(stages).extracting(s -> s.name())
        .containsExactly("Data preparation", "Retrieval", "Generation");
    assertThat(stages).extracting(s -> s.packageName()).containsExactly(
        "com.begics.rag.preparation", "com.begics.rag.retrieval", "com.begics.rag.generation");
    assertThat(stages.get(2).components()).anyMatch(c -> c.contains("answer-model"));
  }
}
