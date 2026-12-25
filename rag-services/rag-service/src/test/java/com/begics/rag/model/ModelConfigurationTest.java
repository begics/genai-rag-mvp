package com.begics.rag.model;

import com.begics.rag.generation.GroundingVerifier;
import com.begics.rag.generation.ChatModel;
import com.begics.rag.observability.ProviderUsageRecorder;
import static org.assertj.core.api.Assertions.assertThat;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;

class ModelConfigurationTest {
  private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
      .withUserConfiguration(
          DeterministicModels.class, InfomaniakAiModels.class, LocalOpenAiModels.class,
          InfomaniakSpeechTranscription.class, InfomaniakGroundingVerifier.class,
          OfflineAgentPlannerConfiguration.class, DisabledSpeechTranscription.class,
          DisabledDocumentRiskScreening.class)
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
  void configuresLocalChatAndEmbeddingsWithoutRegisteringOfflineModels() {
    contextRunner.withPropertyValues(localWith()).run(context -> {
      assertThat(context).hasNotFailed();
      assertThat(context).hasSingleBean(EmbeddingModel.class);
      assertThat(context).hasSingleBean(ChatModel.class);
      assertThat(context).hasSingleBean(StructuredChatModel.class);
      assertThat(context).hasSingleBean(GroundingVerifier.class);
      assertThat(context).hasSingleBean(AgentPlanner.class);
      assertThat(context).hasSingleBean(Reranker.class);
      assertThat(context).hasSingleBean(com.begics.rag.domain.SpeechTranscription.class);
      assertThat(context).hasSingleBean(DocumentRiskScreening.class);
      assertThat(context.getBean(EmbeddingModel.class).modelId()).isEqualTo("local-embed");
      assertThat(context.getBean(ChatModel.class).modelId()).isEqualTo("local-chat");
      assertThat(context.getBean(AgentPlanner.class).modelId()).isEqualTo("offline-deterministic");
    });
  }

  @Test
  void retainsCaseInsensitiveProviderSelection() {
    contextRunner.withPropertyValues("rag.provider=OFFLINE").run(context -> {
      assertThat(context).hasNotFailed();
      assertThat(context).hasSingleBean(Reranker.class);
      assertThat(context).hasSingleBean(AgentPlanner.class);
      assertThat(context).hasSingleBean(com.begics.rag.domain.SpeechTranscription.class);
      assertThat(context).hasSingleBean(DocumentRiskScreening.class);
    });
    contextRunner.withPropertyValues(infomaniakWith("rag.provider=INFOMANIAK")).run(context -> {
      assertThat(context).hasNotFailed();
      assertThat(context).hasSingleBean(GroundingVerifier.class);
    });
    contextRunner.withPropertyValues(localWith("rag.provider=LOCAL")).run(context -> {
      assertThat(context).hasNotFailed();
      assertThat(context).hasSingleBean(GroundingVerifier.class);
      assertThat(context).hasSingleBean(Reranker.class);
    });
  }

  @Test
  void requiresBothLocalEndpointsAndModelIdsWhenLocalProviderIsSelected() {
    contextRunner.withPropertyValues("rag.provider=local").run(context -> {
      assertThat(context).hasFailed();
      assertThat(context.getStartupFailure()).hasRootCauseMessage(
          "RAG_LOCAL_CHAT_BASE_URL is required when RAG_PROVIDER=local");
    });
  }

  @Test
  void rejectsNonLoopbackLocalModelEndpoints() {
    contextRunner.withPropertyValues(localWith(
        "rag.local.chat-base-url=https://api.example.com/v1")).run(context -> {
          assertThat(context).hasFailed();
          assertThat(context.getStartupFailure()).hasStackTraceContaining(
              "RAG_LOCAL_CHAT_BASE_URL must be an HTTP(S) loopback base URL without credentials or query");
        });
  }

  @Test
  void offlineEmbeddingDimensionMatchesTheConfiguredPgvectorDimension() {
    contextRunner.withPropertyValues("rag.provider=offline", "rag.embedding-dimensions=768").run(context ->
        assertThat(context.getBean(EmbeddingModel.class).embed("test")).hasSize(768));
  }

  @Test
  void doesNotRegisterProductionModelsForAnUnsupportedProvider() {
    contextRunner.withPropertyValues("rag.provider=ollama").run(context -> {
      assertThat(context).doesNotHaveBean(EmbeddingModel.class);
      assertThat(context).doesNotHaveBean(ChatModel.class);
      assertThat(context).doesNotHaveBean(AgentPlanner.class);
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
          assertThat(context).hasSingleBean(InfomaniakSpeechTranscription.class);
          assertThat(context.getBean(ProviderCallLimiter.class).maxConcurrentCalls()).isEqualTo(20);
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
          assertThat(properties.timeouts()).isEqualTo(new InfomaniakAiModels.CallTimeouts(
              Duration.ofSeconds(10), Duration.ofSeconds(10), Duration.ofSeconds(30)));
          var embeddingOptions = InfomaniakAiModels.embeddingOptions(properties);
          assertThat(embeddingOptions.getBaseUrl())
              .isEqualTo("https://api.infomaniak.com/2/ai/12345/openai/v1");
          assertThat(embeddingOptions.getApiKey()).isEqualTo("test-key");
          assertThat(embeddingOptions.getModel()).isEqualTo("test-embedding");
          assertThat(embeddingOptions.getDimensions()).isNull();
          assertThat(embeddingOptions.getTimeout()).isEqualTo(Duration.ofSeconds(10));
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
  void requestsConfiguredDimensionsForQwen() {
    var properties = new InfomaniakAiModels.InfomaniakAiProperties(
        1, "test-key", "chat", "planner", "Qwen/Qwen3-Embedding-8B", "reranker", 800, 512);

    assertThat(InfomaniakAiModels.embeddingOptions(properties).getDimensions()).isEqualTo(800);
  }

  @Test
  void applicationConfigurationDefaultsProviderConcurrencyToTwentyAndAllowsOverride() throws Exception {
    var environment = new MockEnvironment();
    for (var source : new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))) {
      environment.getPropertySources().addLast(source);
    }
    assertThat(environment.getProperty("rag.provider-limits.max-concurrent-calls", Integer.class)).isEqualTo(20);
    assertThat(environment.getProperty("rag.provider")).isEqualTo("infomaniak");
    environment.setProperty("RAG_PROVIDER_MAX_CONCURRENT_CALLS", "7");
    assertThat(environment.getProperty("rag.provider-limits.max-concurrent-calls", Integer.class)).isEqualTo(7);
    environment.setProperty("RAG_PROVIDER", "local");
    assertThat(environment.getProperty("rag.provider")).isEqualTo("local");
  }

  @Test
  void keepsInfomaniakModelsFixedToTheirDeploymentAssignments() {
    contextRunner.withPropertyValues(infomaniakWith()).run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context).doesNotHaveBean(LocalOpenAiModels.LocalOpenAiProperties.class);
          StructuredChatModel chat = context.getBean(StructuredChatModel.class);
          assertThat(chat.modelId()).isEqualTo("test-chat");
          assertThat(context.getBean(AgentPlanner.class).modelId()).isEqualTo("google/gemma-4-31B-it");
        });
  }

  @Test
  void localAnswersReplaceOnlyTheChatModel() {
    contextRunner.withPropertyValues(infomaniakWith(
        "rag.local-answers.base-url=http://host.docker.internal:8090/v1",
        "rag.local-answers.model=local-answers")).run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context.getBean(StructuredChatModel.class).modelId()).isEqualTo("local-answers");
          assertThat(context.getBean(EmbeddingModel.class).modelId()).isEqualTo("test-embedding");
          assertThat(context.getBean(Reranker.class)).isInstanceOf(InfomaniakReranker.class);
          assertThat(context.getBean(AgentPlanner.class).modelId()).isEqualTo("google/gemma-4-31B-it");
        });
  }

  @Test
  void localAnswersNeedBothSettingsALocalAddressAndAValidTimeout() {
    rejectsLocalAnswers("Set both RAG_LOCAL_ANSWERS_BASE_URL and RAG_LOCAL_ANSWERS_MODEL, or neither",
        "rag.local-answers.base-url=http://127.0.0.1:8090/v1");
    rejectsLocalAnswers("Set both RAG_LOCAL_ANSWERS_BASE_URL and RAG_LOCAL_ANSWERS_MODEL, or neither",
        "rag.local-answers.model=local-answers");
    rejectsLocalAnswers("RAG_LOCAL_ANSWERS_BASE_URL must be an HTTP(S) loopback or host.docker.internal base URL",
        "rag.local-answers.base-url=https://api.example.com/v1", "rag.local-answers.model=local-answers");
    rejectsLocalAnswers("RAG_LOCAL_ANSWERS_REQUEST_TIMEOUT_MS must be between 1 and 300000",
        "rag.local-answers.base-url=http://127.0.0.1:8090/v1", "rag.local-answers.model=local-answers",
        "rag.local-answers.request-timeout-ms=300001");
  }

  private void rejectsLocalAnswers(String message, String... settings) {
    contextRunner.withPropertyValues(infomaniakWith(settings)).run(context -> {
      assertThat(context).hasFailed();
      assertThat(context.getStartupFailure()).hasStackTraceContaining(message);
    });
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

  private static String[] localWith(String... extra) {
    var values = new java.util.ArrayList<>(java.util.List.of(
        "rag.provider=local",
        "rag.local.chat-base-url=http://127.0.0.1:8080/v1",
        "rag.local.chat-model=local-chat",
        "rag.local.embedding-base-url=http://127.0.0.1:8081/v1",
        "rag.local.embedding-model=local-embed"));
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
        "rag.infomaniak.rerank-timeout-ms=4000",
        "rag.infomaniak.read-timeout-ms=20000",
        "rag.infomaniak.max-retries=0",
        "rag.provider-limits.max-concurrent-calls=2").run(context -> {
          assertThat(context).hasNotFailed();
          var properties = context.getBean(InfomaniakAiModels.InfomaniakAiProperties.class);
          assertThat(properties.requestTimeout()).isEqualTo(Duration.ofSeconds(25));
          assertThat(properties.connectTimeout()).isEqualTo(Duration.ofSeconds(3));
          assertThat(properties.readTimeout()).isEqualTo(Duration.ofSeconds(20));
          assertThat(properties.maxRetries()).isZero();
          // A limit above the request timeout is lowered to it.
          assertThat(properties.timeouts()).isEqualTo(new InfomaniakAiModels.CallTimeouts(
              Duration.ofSeconds(10), Duration.ofSeconds(4), Duration.ofSeconds(25)));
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
  void givesScreeningRoomForItsFindingsSchemaWithoutLoweringAHigherLimit() {
    var shared = new InfomaniakAiModels.InfomaniakAiProperties(
        12345, "test-key", "test-chat", "test-planner", "embedding", "reranker", 768, 512);
    var generous = new InfomaniakAiModels.InfomaniakAiProperties(
        12345, "test-key", "test-chat", "test-planner", "embedding", "reranker", 768, 4096);

    var screening = InfomaniakAiModels.screeningProperties(shared.withTimeouts(
        new InfomaniakAiModels.CallTimeouts(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(3))));

    assertThat(screening.maxCompletionTokens()).isEqualTo(2048);
    assertThat(screening.requestTimeout()).isEqualTo(shared.requestTimeout());
    assertThat(screening.timeouts()).isEqualTo(new InfomaniakAiModels.CallTimeouts(
        Duration.ofSeconds(1), Duration.ofSeconds(2), shared.requestTimeout()));
    assertThat(InfomaniakAiModels.structuredOutputOptions(screening, "planner", "{}").getMaxCompletionTokens())
        .isEqualTo(2048);
    assertThat(InfomaniakAiModels.screeningProperties(generous).maxCompletionTokens()).isEqualTo(4096);
  }

  @Test
  void recognisesAnAnswerCutOffByTheTokenLimit() {
    assertThat(InfomaniakAiModels.cutOff(response("length"))).isTrue();
    assertThat(InfomaniakAiModels.cutOff(response("LENGTH"))).isTrue();
    assertThat(InfomaniakAiModels.cutOff(response("stop"))).isFalse();
    assertThat(InfomaniakAiModels.cutOff(response(null))).isFalse();
    assertThat(InfomaniakAiModels.cutOff(new org.springframework.ai.chat.model.ChatResponse(List.of()))).isFalse();
  }

  private static org.springframework.ai.chat.model.ChatResponse response(String finishReason) {
    var metadata = org.springframework.ai.chat.metadata.ChatGenerationMetadata.builder()
        .finishReason(finishReason).build();
    return new org.springframework.ai.chat.model.ChatResponse(List.of(
        new org.springframework.ai.chat.model.Generation(
            new org.springframework.ai.chat.messages.AssistantMessage("{}"), metadata)));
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
