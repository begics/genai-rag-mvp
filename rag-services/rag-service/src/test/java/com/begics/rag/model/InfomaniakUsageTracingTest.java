package com.begics.rag.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.observability.ProviderUsageRecorder;
import com.begics.rag.observability.TraceOperations;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class InfomaniakUsageTracingTest {
  private static final AttributeKey<String> STATUS = AttributeKey.stringKey("rag.provider.usage.status");
  private static final AttributeKey<Long> INPUT = AttributeKey.longKey("gen_ai.usage.input_tokens");
  private static final AttributeKey<Long> OUTPUT = AttributeKey.longKey("gen_ai.usage.output_tokens");
  private final InMemorySpanExporter exporter = InMemorySpanExporter.create();
  private final SdkTracerProvider provider = SdkTracerProvider.builder()
      .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
  private final TraceOperations tracing = new TraceOperations(OpenTelemetrySdk.builder()
      .setTracerProvider(provider).build());

  @AfterEach
  void close() {
    provider.close();
  }

  @Test
  void keepsMissingUsageUnknownAndDoesNotInventZeroTokens() {
    tracing.span("test", span -> {
      InfomaniakUsageTracing.begin(span, "chat", "model");
      InfomaniakUsageTracing.chat(span, new EmptyUsage());
      InfomaniakUsageTracing.input(span, -1);
      return null;
    });

    var attributes = exporter.getFinishedSpanItems().getFirst().getAttributes();
    assertThat(attributes.get(STATUS)).isEqualTo("unknown");
    assertThat(attributes.get(INPUT)).isNull();
    assertThat(attributes.get(OUTPUT)).isNull();
  }

  @Test
  void recordsReportedChatUsageWithoutContents() {
    tracing.span("test", span -> {
      InfomaniakUsageTracing.begin(span, "chat", "model");
      InfomaniakUsageTracing.chat(span, new DefaultUsage(11, 7, 18));
      InfomaniakUsageTracing.chat(span, new EmptyUsage());
      return null;
    });

    var span = exporter.getFinishedSpanItems().getFirst();
    assertThat(span.getAttributes().get(STATUS)).isEqualTo("reported");
    assertThat(span.getAttributes().get(INPUT)).isEqualTo(11L);
    assertThat(span.getAttributes().get(OUTPUT)).isEqualTo(7L);
    assertThat(span.getEvents()).isEmpty();
  }

  @Test
  void recordsInfomaniakRerankUsage() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo("https://provider.test/rerank"))
        .andRespond(withSuccess("""
            {"results":[{"index":0,"relevance_score":0.9}],"usage":{"total_tokens":123}}
            """, MediaType.APPLICATION_JSON));
    var reranker = new InfomaniakReranker(builder, "https://provider.test/rerank", "test-secret", "model",
        new ProviderTextRedactor(), new ProviderCallLimiter(new SimpleMeterRegistry(), 2), tracing,
        org.mockito.Mockito.mock(ProviderUsageRecorder.class));

    reranker.rerank("private question",
        List.of(new RetrievedChunk("d", "source", 0, "private text", 0.1)), 1);

    server.verify();
    assertThat(reranker.scoresRelevance()).isTrue();
    assertThat(((com.begics.rag.model.Reranker) (query, candidates, limit) -> candidates).scoresRelevance()).isFalse();
    var span = exporter.getFinishedSpanItems().getFirst();
    assertThat(span.getAttributes().get(STATUS)).isEqualTo("reported");
    assertThat(span.getAttributes().get(INPUT)).isEqualTo(123L);
    assertThat(span.toString()).doesNotContain("private question", "private text", "test-secret");
  }

  @Test
  void leavesRerankUsageUnknownWhenProviderOmitsIt() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo("https://provider.test/rerank"))
        .andRespond(withSuccess("""
            {"results":[{"index":0,"relevance_score":0.9}]}
            """, MediaType.APPLICATION_JSON));
    var reranker = new InfomaniakReranker(builder, "https://provider.test/rerank", "test-secret", "model",
        new ProviderTextRedactor(), new ProviderCallLimiter(new SimpleMeterRegistry(), 2), tracing,
        org.mockito.Mockito.mock(ProviderUsageRecorder.class));

    reranker.rerank("question", List.of(new RetrievedChunk("d", "source", 0, "text", 0.1)), 1);

    server.verify();
    var attributes = exporter.getFinishedSpanItems().getFirst().getAttributes();
    assertThat(attributes.get(STATUS)).isEqualTo("unknown");
    assertThat(attributes.get(INPUT)).isNull();
  }

  @Test
  void recordsOneTranscriptionWithUnknownBillingUnitsRatherThanBillingPolls() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    var properties = new InfomaniakAiModels.InfomaniakAiProperties(
        1, "test-secret", "chat", "planner", "embedding", "reranker", 768, 512);
    server.expect(requestTo(properties.transcriptionUrl()))
        .andRespond(withSuccess("{\"batch_id\":\"batch\"}", MediaType.APPLICATION_JSON));
    server.expect(requestTo(properties.transcriptionResultUrl("batch")))
        .andRespond(withSuccess("{\"status\":\"success\"}", MediaType.APPLICATION_JSON));
    server.expect(requestTo(properties.transcriptionDownloadUrl("batch")))
        .andRespond(withSuccess("private transcript", MediaType.TEXT_PLAIN));
    var transcription = new InfomaniakSpeechTranscription(properties, 1, 1000,
        new ProviderCallLimiter(new SimpleMeterRegistry(), 2), timeout -> builder.build(), tracing,
        org.mockito.Mockito.mock(ProviderUsageRecorder.class));

    assertThat(transcription.transcribe("private.mp3", new byte[] {1, 2, 3})).isEqualTo("private transcript");

    server.verify();
    assertThat(exporter.getFinishedSpanItems()).hasSize(1);
    var span = exporter.getFinishedSpanItems().getFirst();
    assertThat(span.getName()).isEqualTo("infomaniak.transcription");
    assertThat(span.getAttributes().get(STATUS)).isEqualTo("unknown");
    assertThat(span.getAttributes().get(INPUT)).isNull();
    assertThat(span.toString()).doesNotContain("private", "test-secret", "batch");
  }
}
