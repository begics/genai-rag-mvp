package com.begics.rag.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.observability.ProviderUsageRecorder;
import com.begics.rag.observability.TraceOperations;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class InfomaniakRerankerTest {
  @Test
  void returnsCandidatesInTheOrderSelectedByInfomaniak() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    var properties = new InfomaniakAiModels.InfomaniakAiProperties(
        114047, "test-secret", "chat", "planner", "embedding", "BAAI/bge-reranker-v2-m3", 3_584, 512);
    server.expect(requestTo(properties.rerankUrl()))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("Authorization", "Bearer test-secret"))
        .andExpect(content().string(org.hamcrest.Matchers.containsString(
            "Q: Why is the first passage relevant?")))
        .andRespond(withSuccess("""
            {"results":[
              {"index":1,"relevance_score":0.97},
              {"index":0,"relevance_score":0.42}
            ],"usage":{"total_tokens":15}}
            """, MediaType.APPLICATION_JSON));
    ProviderUsageRecorder recorder = org.mockito.Mockito.mock(ProviderUsageRecorder.class);
    UUID callId = UUID.randomUUID();
    when(recorder.start("rerank", "BAAI/bge-reranker-v2-m3", false)).thenReturn(callId);
    Reranker reranker = new InfomaniakReranker(
        builder, properties, new ProviderTextRedactor(), new ProviderCallLimiter(new SimpleMeterRegistry(), 2),
        TraceOperations.noop(), recorder);
    List<RetrievedChunk> candidates = List.of(
        new RetrievedChunk("d1", "one.txt", 0, "first", 0.8, null,
            "Q: Why is the first passage relevant?\nA: It contains the answer."),
        new RetrievedChunk("d2", "two.txt", 1, "second", 0.7, 3).withNeighbours("before two", "after two"));

    List<RetrievedChunk> ranked = reranker.rerank("question", candidates, 2);
    // Reranking keeps a passage's neighbours, which a second (corrective) rerank relies on.
    assertThat(ranked.getFirst().before()).isEqualTo("before two");
    assertThat(ranked.getFirst().after()).isEqualTo("after two");

    assertThat(ranked).extracting(RetrievedChunk::content)
        .containsExactly("second", "first");
    assertThat(ranked).extracting(RetrievedChunk::score)
        .containsExactly(0.97, 0.42);
    assertThat(ranked).extracting(RetrievedChunk::pageNumber).containsExactly(3, null);
    assertThat(ranked.get(1).searchContent()).contains("first passage relevant");
    verify(recorder).finish(callId, true, 15L, 0L, 1L);
    server.verify();
  }

  @Test
  void masksPiiBeforeSendingQuestionsAndPassagesToReranking() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    var properties = new InfomaniakAiModels.InfomaniakAiProperties(
        114047, "test-secret", "chat", "planner", "embedding", "reranker", 3_584, 512);
    server.expect(requestTo(properties.rerankUrl()))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("[REDACTED_EMAIL]")))
        .andExpect(content().string(org.hamcrest.Matchers.not(
            org.hamcrest.Matchers.containsString("orbit.synthetic@example.test"))))
        .andRespond(withSuccess("""
            {"results":[{"index":0,"relevance_score":0.9}]}
            """, MediaType.APPLICATION_JSON));
    Reranker reranker = new InfomaniakReranker(
        builder, properties, new ProviderTextRedactor(), new ProviderCallLimiter(new SimpleMeterRegistry(), 2),
        TraceOperations.noop(), org.mockito.Mockito.mock(ProviderUsageRecorder.class));
    RetrievedChunk candidate = new RetrievedChunk(
        "d1", "one.txt", 0, "Contact orbit.synthetic@example.test", 0.8);

    reranker.rerank("Find orbit.synthetic@example.test", List.of(candidate), 1);

    server.verify();
  }

  @Test
  void recordsInvalidProviderResultsAsFailedWithReportedUsage() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    var properties = new InfomaniakAiModels.InfomaniakAiProperties(
        114047, "test-secret", "chat", "planner", "embedding", "reranker", 3_584, 512);
    server.expect(requestTo(properties.rerankUrl()))
        .andRespond(withSuccess("""
            {"results":[{"index":1,"relevance_score":0.9}],"usage":{"total_tokens":12}}
            """, MediaType.APPLICATION_JSON));
    ProviderUsageRecorder recorder = org.mockito.Mockito.mock(ProviderUsageRecorder.class);
    UUID callId = UUID.randomUUID();
    when(recorder.start("rerank", "reranker", false)).thenReturn(callId);
    Reranker reranker = new InfomaniakReranker(
        builder, properties, new ProviderTextRedactor(), new ProviderCallLimiter(new SimpleMeterRegistry(), 2),
        TraceOperations.noop(), recorder);
    RetrievedChunk candidate = new RetrievedChunk("d1", "one.txt", 0, "first", 0.8);

    assertThatThrownBy(() -> reranker.rerank("question", List.of(candidate), 1))
        .hasMessageContaining("invalid reranking result index");
    verify(recorder).finish(callId, false, 12L, 0L, 1L);
    server.verify();
  }

  @Test
  void recordsMissingProviderResultsAsFailed() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    var properties = new InfomaniakAiModels.InfomaniakAiProperties(
        114047, "test-secret", "chat", "planner", "embedding", "reranker", 3_584, 512);
    server.expect(requestTo(properties.rerankUrl()))
        .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
    ProviderUsageRecorder recorder = org.mockito.Mockito.mock(ProviderUsageRecorder.class);
    UUID callId = UUID.randomUUID();
    when(recorder.start("rerank", "reranker", false)).thenReturn(callId);
    Reranker reranker = new InfomaniakReranker(
        builder, properties, new ProviderTextRedactor(), new ProviderCallLimiter(new SimpleMeterRegistry(), 2),
        TraceOperations.noop(), recorder);
    RetrievedChunk candidate = new RetrievedChunk("d1", "one.txt", 0, "first", 0.8);

    assertThatThrownBy(() -> reranker.rerank("question", List.of(candidate), 1))
        .hasMessageContaining("empty reranking response");
    verify(recorder).finish(callId, false, null, null, 1L);
    server.verify();
  }
}
