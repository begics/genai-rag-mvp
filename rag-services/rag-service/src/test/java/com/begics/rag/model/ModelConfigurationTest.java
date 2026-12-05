package com.begics.rag.model;

import com.begics.rag.generation.GroundingVerifier;
import com.begics.rag.generation.ChatModel;
import com.begics.rag.observability.ProviderUsageRecorder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

class ModelConfigurationTest {
  private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
      .withUserConfiguration(
          DeterministicModels.class, InfomaniakAiModels.class, InfomaniakSpeechTranscription.class,
          InfomaniakGroundingVerifier.class, OfflineAgentPlannerConfiguration.class,
          OllamaAiModels.class)
      .withBean(ProviderUsageRecorder.class, () -> org.mockito.Mockito.mock(ProviderUsageRecorder.class))
      .withBean(tools.jackson.databind.ObjectMapper.class, () -> JsonMapper.builder().build());

  @Test
  void usesOfflineModelsByDefault() {
    contextRunner.withPropertyValues("rag.provider=offline").run(context -> {
      assertThat(context).hasSingleBean(EmbeddingModel.class);
      assertThat(context).hasSingleBean(ChatModel.class);
      assertThat(context).doesNotHaveBean(StructuredChatModel.class);
      assertThat(context).hasSingleBean(Reranker.class);
      assertThat(context).hasSingleBean(AgentPlanner.class);
      assertThat(context).hasSingleBean(GroundingVerifier.class);
    });
  }

  @Test
  void offlineEmbeddingDimensionMatchesTheConfiguredPgvectorDimension() {
    contextRunner.withPropertyValues("rag.provider=offline", "rag.embedding-dimensions=768").run(context ->
        assertThat(context.getBean(EmbeddingModel.class).embed("test")).hasSize(768));
  }

  @Test
  void selectsOllamaOnlyWhenExplicitlyConfiguredAndKeepsOtherOfflineModels() {
    contextRunner
        .withBean(RestClient.Builder.class, RestClient::builder)
        .withPropertyValues(
            "rag.provider=offline",
            "rag.offline-agent-planner.provider=ollama",
            "rag.offline-agent-planner.ollama.base-url=http://localhost:11434",
            "rag.offline-agent-planner.ollama.model=gemma4:test")
        .run(context -> {
          assertThat(context).hasNotFailed();
          AgentPlanner planner = context.getBean(AgentPlanner.class);
          assertThat(planner.modelId()).isEqualTo("gemma4:test");
          assertThat(planner.select("gemma4:test").modelId()).isEqualTo("gemma4:test");
          assertThat(context.getBean(EmbeddingModel.class)).isNotNull();
          assertThat(context.getBean(ChatModel.class)).isNotNull();
          assertThat(context).doesNotHaveBean(StructuredChatModel.class);
          assertThat(context.getBean(Reranker.class)).isNotNull();
        });
  }

  @Test
  void selectsOllamaForLocalRagModelsWithoutInfomaniakConfiguration() {
    contextRunner
        .withPropertyValues(
            "rag.provider=ollama",
            "rag.ollama.rerank-provider=ollama",
            "rag.ollama.base-url=http://localhost:11434",
            "rag.ollama.chat-model=gemma4:test",
            "rag.ollama.embedding-model=embeddinggemma-2:test",
            "rag.ollama.rerank-model=reranker:test",
            "rag.ollama.embedding-dimensions=768")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context).hasSingleBean(EmbeddingModel.class);
          assertThat(context).hasSingleBean(ChatModel.class);
          assertThat(context).hasSingleBean(StructuredChatModel.class);
          assertThat(context).hasSingleBean(Reranker.class);
          assertThat(context.getBean(Reranker.class)).isInstanceOf(OllamaReranker.class);
          assertThat(context).hasSingleBean(AgentPlanner.class);
          assertThat(context).hasSingleBean(GroundingVerifier.class);
          assertThat(context).hasSingleBean(DocumentRiskScreening.class);
          assertThat(context).hasSingleBean(InvoiceExtractor.class);
          assertThat(context).hasSingleBean(com.begics.rag.domain.SpeechTranscription.class);
          assertThat(context.getBean(EmbeddingModel.class).modelId())
              .isEqualTo("ollama:embeddinggemma-2:test:768");
        });
  }

  @Test
  void plansWithTheChatModelUnlessALargerPlannerModelIsConfigured() {
    var environment = new org.springframework.mock.env.MockEnvironment()
        .withProperty("rag.ollama.chat-model", "gemma4:small");

    assertThat(OllamaAiModels.plannerModel(environment)).isEqualTo("gemma4:small");
    environment.setProperty("rag.ollama.planner-model", " ");
    assertThat(OllamaAiModels.plannerModel(environment)).isEqualTo("gemma4:small");
    environment.setProperty("rag.ollama.planner-model", "gemma4:large");
    assertThat(OllamaAiModels.plannerModel(environment)).isEqualTo("gemma4:large");
  }

  @Test
  void selectsMlxWhisperOnlyWhenExplicitlyEnabledForOllama() {
    contextRunner
        .withBean(RestClient.Builder.class, RestClient::builder)
        .withPropertyValues(
            "rag.provider=ollama",
            "rag.ollama.transcription.provider=mlx-whisper",
            "rag.ollama.transcription.base-url=http://host.docker.internal:18766",
            "rag.ollama.transcription.api-token=test-local-token")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context).hasSingleBean(com.begics.rag.domain.SpeechTranscription.class);
          assertThat(context.getBean(com.begics.rag.domain.SpeechTranscription.class).available()).isTrue();
        });
  }

  @Test
  void rejectsRemoteMlxWhisperEndpoints() {
    contextRunner
        .withBean(RestClient.Builder.class, RestClient::builder)
        .withPropertyValues(
            "rag.provider=ollama",
            "rag.ollama.transcription.provider=mlx-whisper",
            "rag.ollama.transcription.base-url=https://whisper.example.com",
            "rag.ollama.transcription.api-token=test-local-token")
        .run(context -> assertThat(context).hasFailed().getFailure()
            .hasMessageContaining("RAG_MLX_WHISPER_BASE_URL"));
  }

  @Test
  void selectsHuggingFaceLlamaCppRerankerAlongsideLocalOllamaModels() {
    contextRunner
        .withBean(RestClient.Builder.class, RestClient::builder)
        .withPropertyValues(
            "rag.provider=ollama",
            "rag.ollama.rerank-provider=llamacpp",
            "rag.ollama.base-url=http://localhost:11434",
            "rag.llamacpp.rerank-base-url=http://localhost:8081",
            "rag.ollama.embedding-dimensions=768")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context).hasSingleBean(Reranker.class);
          assertThat(context.getBean(Reranker.class)).isInstanceOf(LlamaCppReranker.class);
          assertThat(context.getBean(Reranker.class)).isNotInstanceOf(InfomaniakReranker.class);
          assertThat(context).hasSingleBean(EmbeddingModel.class);
          assertThat(context).hasSingleBean(ChatModel.class);
        });
  }

  @Test
  void ignoresLegacyVisionSettingsAfterSwitchingToDocling() {
    contextRunner.withPropertyValues(
        "rag.document-vision.provider=vllm",
        "rag.document-vision.base-url=http://user:password@localhost:8000",
        "rag.document-vision.model=Qwen/Qwen-VL")
        .run(context -> assertThat(context).hasNotFailed());
  }

  @Test
  void rejectsOllamaContextLimitsOutsideTheSupportedRangeAtStartup() {
    contextRunner
        .withPropertyValues(
            "rag.provider=ollama",
            "rag.ollama.context-tokens=512")
        .run(context -> assertThat(context).hasFailed().getFailure()
            .hasMessageContaining("RAG_OLLAMA_CONTEXT_TOKENS must be between 1024 and 131072"));
  }

  @Test
  void usesInfomaniakOnlyForRerankingWithLocalOllamaChatAndEmbeddings() {
    contextRunner
        .withPropertyValues(
            "rag.provider=ollama",
            "rag.ollama.rerank-provider=infomaniak",
            "rag.infomaniak.product-id=12345",
            "rag.infomaniak.api-key=test-key",
            "rag.infomaniak.rerank-model=Qwen/Qwen3-Reranker-0.6B",
            "rag.ollama.embedding-dimensions=768")
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context).hasSingleBean(EmbeddingModel.class);
          assertThat(context).hasSingleBean(ChatModel.class);
          assertThat(context).hasSingleBean(Reranker.class);
          assertThat(context.getBean(Reranker.class)).isInstanceOf(InfomaniakReranker.class);
          assertThat(context.getBean(EmbeddingModel.class).modelId()).contains("embeddinggemma:300m");
        });
  }

  @Test
  void requiresInfomaniakCredentialsWhenSelectedForOllamaReranking() {
    contextRunner.withPropertyValues(
        "rag.provider=ollama",
        "rag.ollama.rerank-provider=infomaniak").run(context ->
        assertThat(context).hasFailed().getFailure()
            .hasMessageContaining("INFOMANIAK_AI_PRODUCT_ID must be a positive integer"));
  }

  @Test
  void rejectsInvalidOllamaBaseUrlsAtStartup() {
    contextRunner
        .withBean(RestClient.Builder.class, RestClient::builder)
        .withPropertyValues(
            "rag.provider=offline",
            "rag.offline-agent-planner.provider=ollama",
            "rag.offline-agent-planner.ollama.base-url=http://localhost:11434?invalid=true")
        .run(context -> assertThat(context).hasFailed().getFailure()
            .hasMessageContaining("BASE_URL must be an HTTP(S) URL"));
  }

  @Test
  void exposesOnlyTheProviderAndRoleSpecificModelAllowLists() {
    contextRunner.withPropertyValues(
        "rag.provider=infomaniak",
        "rag.infomaniak.product-id=12345",
        "rag.infomaniak.api-key=test-key",
        "rag.infomaniak.chat-model=test-chat",
        "rag.infomaniak.chat-models=test-alternative",
        "rag.infomaniak.planner-models=test-planner",
        "rag.infomaniak.embedding-model=test-embedding",
        "rag.infomaniak.rerank-model=test-reranker",
        "rag.embedding-dimensions=768").run(context -> {
          assertThat(context).hasNotFailed();
          var chat = context.getBean(ChatModel.class);
          var planner = context.getBean(AgentPlanner.class);
          assertThat(chat.availableModels()).containsExactly("test-chat", "test-alternative");
          assertThat(planner.availableModels()).containsExactly("google/gemma-4-31B-it", "test-planner");
          assertThat(chat.select("test-alternative")).isNotNull();
          assertThat(planner.select("test-planner").modelId()).isEqualTo("test-planner");
          org.assertj.core.api.Assertions.assertThatThrownBy(() -> chat.select("test-embedding"))
              .isInstanceOf(IllegalArgumentException.class);
        });
  }

  @Test
  void configuresInfomaniakModelsWithoutMakingProviderCalls() {
    contextRunner.withPropertyValues(
        "rag.provider=infomaniak",
        "rag.infomaniak.product-id=12345",
        "rag.infomaniak.api-key=test-key",
        "rag.infomaniak.chat-model=test-chat",
        "rag.infomaniak.embedding-model=test-embedding",
        "rag.infomaniak.rerank-model=test-reranker",
        "rag.embedding-dimensions=768").run(context -> {
          assertThat(context).hasSingleBean(EmbeddingModel.class);
          assertThat(context).hasSingleBean(ChatModel.class);
          assertThat(context).hasSingleBean(StructuredChatModel.class);
          assertThat(context).hasSingleBean(Reranker.class);
          assertThat(context).hasSingleBean(AgentPlanner.class);
          assertThat(context).hasSingleBean(GroundingVerifier.class);
          assertThat(context).hasSingleBean(InvoiceExtractor.class);
          assertThat(context).hasSingleBean(InfomaniakSpeechTranscription.class);
          InfomaniakAiModels.InfomaniakAiProperties properties =
              context.getBean(InfomaniakAiModels.InfomaniakAiProperties.class);
          var chatOptions = InfomaniakAiModels.chatOptions(properties);
          assertThat(chatOptions.getBaseUrl())
              .isEqualTo("https://api.infomaniak.com/2/ai/12345/openai/v1");
          assertThat(chatOptions.getApiKey()).isEqualTo("test-key");
          assertThat(chatOptions.getModel()).isEqualTo("test-chat");
          assertThat(chatOptions.getMaxCompletionTokens()).isEqualTo(512);
          assertThat(chatOptions.getTimeout()).isEqualTo(Duration.ofSeconds(60));
          assertThat(chatOptions.getMaxRetries()).isEqualTo(1);
          var embeddingOptions = InfomaniakAiModels.embeddingOptions(properties);
          assertThat(embeddingOptions.getBaseUrl())
              .isEqualTo("https://api.infomaniak.com/2/ai/12345/openai/v1");
          assertThat(embeddingOptions.getApiKey()).isEqualTo("test-key");
          assertThat(embeddingOptions.getModel()).isEqualTo("test-embedding");
          assertThat(embeddingOptions.getDimensions()).isNull();
          assertThat(embeddingOptions.getTimeout()).isEqualTo(Duration.ofSeconds(60));
          assertThat(embeddingOptions.getMaxRetries()).isEqualTo(1);
          assertThat(properties.rerankModel()).isEqualTo("test-reranker");
          assertThat(properties.rerankUrl())
              .isEqualTo("https://api.infomaniak.com/2/ai/12345/cohere/v2/rerank");
          assertThat(properties.agentPlannerModel())
              .isEqualTo("google/gemma-4-31B-it");
          assertThat(InfomaniakAiModels.chatOptions(properties).getModel()).isEqualTo("test-chat");
          assertThat(InfomaniakAiModels.chatOptions(properties, properties.agentPlannerModel()).getModel())
              .isEqualTo("google/gemma-4-31B-it");
          assertThat(InfomaniakAiModels.validateEmbeddingDimensions(new float[768], 768)).hasSize(768);
        });
  }

  @Test
  void makesAConfiguredExternalAnswerModelTheDefaultAndKeepsInfomaniakSelectable() {
    contextRunner.withPropertyValues(infomaniakWith(
        "rag.infomaniak.chat-models=other-chat",
        "rag.external-answer.base-url=https://models.example.test/openai/v1",
        "rag.external-answer.api-key=external-key",
        "rag.external-answer.model=strong-model")).run(context -> {
          assertThat(context).hasNotFailed();
          StructuredChatModel chat = context.getBean(StructuredChatModel.class);
          assertThat(chat.modelId()).isEqualTo("external/strong-model");
          assertThat(chat.availableModels()).containsExactly("external/strong-model", "test-chat", "other-chat");
          assertThat(chat.select("test-chat").modelId()).isEqualTo("test-chat");
          var options = InfomaniakAiModels.externalChatOptions(
              context.getBean(InfomaniakAiModels.InfomaniakAiProperties.class), "strong-model");
          assertThat(options.getModel()).isEqualTo("strong-model");
          assertThat(options.getApiKey()).isNull();
          assertThat(options.getBaseUrl()).isNull();
        });
  }

  @Test
  void keepsInfomaniakAnswersWhenNoExternalModelIsConfigured() {
    contextRunner.withPropertyValues(infomaniakWith()).run(context ->
        assertThat(context.getBean(StructuredChatModel.class).availableModels()).containsExactly("test-chat"));
  }

  @Test
  void rejectsPartialOrInsecureExternalAnswerConfiguration() {
    contextRunner.withPropertyValues(infomaniakWith("rag.external-answer.model=strong-model"))
        .run(context -> assertThat(context).hasFailed().getFailure()
            .hasStackTraceContaining("RAG_EXTERNAL_ANSWER_BASE_URL, RAG_EXTERNAL_ANSWER_API_KEY"));
    contextRunner.withPropertyValues(infomaniakWith(
        "rag.external-answer.base-url=http://models.example.test/v1",
        "rag.external-answer.api-key=external-key",
        "rag.external-answer.model=strong-model"))
        .run(context -> assertThat(context).hasFailed().getFailure()
            .hasStackTraceContaining("must be an https URL"));
  }

  private static String[] infomaniakWith(String... extra) {
    var values = new java.util.ArrayList<>(java.util.List.of(
        "rag.provider=infomaniak",
        "rag.infomaniak.product-id=12345",
        "rag.infomaniak.api-key=test-key",
        "rag.infomaniak.chat-model=test-chat",
        "rag.infomaniak.embedding-model=test-embedding",
        "rag.infomaniak.rerank-model=test-reranker"));
    values.addAll(java.util.List.of(extra));
    return values.toArray(String[]::new);
  }

  @Test
  void configuresProviderTimeoutsRetriesAndConcurrencyLimit() {
    contextRunner.withPropertyValues(
        "rag.provider=infomaniak",
        "rag.infomaniak.product-id=12345",
        "rag.infomaniak.api-key=test-key",
        "rag.infomaniak.chat-model=test-chat",
        "rag.infomaniak.embedding-model=test-embedding",
        "rag.infomaniak.rerank-model=test-reranker",
        "rag.infomaniak.request-timeout-ms=25000",
        "rag.infomaniak.connect-timeout-ms=3000",
        "rag.infomaniak.read-timeout-ms=20000",
        "rag.infomaniak.max-retries=0",
        "rag.provider-limits.max-concurrent-calls=2").run(context -> {
          assertThat(context).hasNotFailed();
          var properties = context.getBean(InfomaniakAiModels.InfomaniakAiProperties.class);
          assertThat(properties.requestTimeout()).isEqualTo(Duration.ofSeconds(25));
          assertThat(properties.connectTimeout()).isEqualTo(Duration.ofSeconds(3));
          assertThat(properties.readTimeout()).isEqualTo(Duration.ofSeconds(20));
          assertThat(properties.maxRetries()).isZero();
          assertThat(InfomaniakAiModels.chatOptions(properties).getTimeout()).isEqualTo(Duration.ofSeconds(25));
          assertThat(context.getBean(ProviderCallLimiter.class).maxConcurrentCalls()).isEqualTo(2);
      });
  }

  @Test
  void allowsThePlannerModelToBeOverriddenIndependently() {
    contextRunner.withPropertyValues(
        "rag.provider=infomaniak",
        "rag.infomaniak.product-id=12345",
        "rag.infomaniak.api-key=test-key",
        "rag.infomaniak.chat-model=test-answer-model",
        "rag.infomaniak.agent-planner-model=test-small-planner",
        "rag.infomaniak.embedding-model=test-embedding",
        "rag.infomaniak.rerank-model=test-reranker",
        "rag.embedding-dimensions=768").run(context -> {
          assertThat(context).hasNotFailed();
          InfomaniakAiModels.InfomaniakAiProperties properties =
              context.getBean(InfomaniakAiModels.InfomaniakAiProperties.class);
          assertThat(properties.chatModel()).isEqualTo("test-answer-model");
          assertThat(properties.agentPlannerModel()).isEqualTo("test-small-planner");
          assertThat(InfomaniakAiModels.chatOptions(properties).getModel()).isEqualTo("test-answer-model");
          assertThat(InfomaniakAiModels.chatOptions(properties, properties.agentPlannerModel()).getModel())
              .isEqualTo("test-small-planner");
        });
  }

  @Test
  void keepsTheConfiguredModelWhenUsingStructuredOutputOptions() {
    var properties = new InfomaniakAiModels.InfomaniakAiProperties(
        12345, "test-key", "test-chat", "test-planner", "embedding", "reranker", 768, 256);
    var options = InfomaniakAiModels.structuredOutputOptions(
        properties, "test-small-planner", "{\"type\":\"object\"}");

    assertThat(options.getModel()).isEqualTo("test-small-planner");
    assertThat(options.getMaxCompletionTokens()).isEqualTo(256);
    assertThat(options.getOutputSchema()).isEqualTo("{\"type\":\"object\"}");
  }

  @Test
  void rejectsAnEmbeddingDimensionThatDoesNotMatchTheConfiguredVectorSchema() {
    assertThatIllegalStateException()
        .isThrownBy(() -> InfomaniakAiModels.validateEmbeddingDimensions(new float[1024], 768))
        .withMessageContaining("RAG_EMBEDDING_DIMENSIONS is 768");
  }

  @Test
  void requiresInfomaniakConfigurationWhenItsProviderIsSelected() {
    contextRunner.withPropertyValues("rag.provider=infomaniak").run(context ->
        assertThat(context).hasFailed().getFailure()
            .hasMessageContaining("INFOMANIAK_AI_PRODUCT_ID must be configured"));
  }

  @Test
  void rejectsEmbeddingDimensionsBeyondThePgvectorHalfvecHnswLimit() {
    contextRunner.withPropertyValues(
        "rag.provider=infomaniak",
        "rag.infomaniak.product-id=12345",
        "rag.infomaniak.api-key=test-key",
        "rag.infomaniak.chat-model=test-chat",
        "rag.infomaniak.embedding-model=test-embedding",
        "rag.infomaniak.rerank-model=test-reranker",
        "rag.embedding-dimensions=4001").run(context ->
        assertThat(context).hasFailed().getFailure()
            .hasMessageContaining("RAG_EMBEDDING_DIMENSIONS must be between 1 and 4000"));
  }

  @Test
  void rejectsAnInvalidCompletionTokenCeiling() {
    contextRunner.withPropertyValues(
        "rag.provider=infomaniak",
        "rag.infomaniak.product-id=12345",
        "rag.infomaniak.api-key=test-key",
        "rag.infomaniak.chat-model=test-chat",
        "rag.infomaniak.embedding-model=test-embedding",
        "rag.infomaniak.rerank-model=test-reranker",
        "rag.embedding-dimensions=768",
        "rag.guardrails.max-completion-tokens=0").run(context ->
        assertThat(context).hasFailed().getFailure()
            .hasMessageContaining("RAG_GUARDRAILS_MAX_COMPLETION_TOKENS"));
  }
}
