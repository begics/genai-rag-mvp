package com.begics.rag.model;

import com.begics.rag.observability.ProviderUsageRecorder;
import com.begics.rag.observability.TraceOperations;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.api.Test;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class InfomaniakSpeechTranscriptionTest {
  private static final InfomaniakAiModels.InfomaniakAiProperties PROPERTIES =
      new InfomaniakAiModels.InfomaniakAiProperties(
          114047, "test-secret", "chat", "planner", "embedding", "reranker", 3_584, 512);

  @Test
  void submitsAudioPollsTheAsyncBatchAndDownloadsItsTranscript() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo(PROPERTIES.transcriptionUrl()))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("Authorization", org.hamcrest.Matchers.startsWith("Bearer ")))
        .andExpect(content().contentTypeCompatibleWith(MediaType.MULTIPART_FORM_DATA))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"file\"")))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"model\"")))
        .andRespond(withSuccess("{\"batch_id\":\"batch-123\"}", MediaType.APPLICATION_JSON));
    server.expect(requestTo(PROPERTIES.transcriptionResultUrl("batch-123")))
        .andExpect(method(HttpMethod.GET))
        .andRespond(withSuccess("{\"status\":\"processing\"}", MediaType.APPLICATION_JSON));
    server.expect(requestTo(PROPERTIES.transcriptionResultUrl("batch-123")))
        .andExpect(method(HttpMethod.GET))
        .andRespond(withSuccess("{\"status\":\"success\"}", MediaType.APPLICATION_JSON));
    server.expect(requestTo(PROPERTIES.transcriptionDownloadUrl("batch-123")))
        .andExpect(method(HttpMethod.GET))
        .andRespond(withSuccess("The searchable transcript.", MediaType.TEXT_PLAIN));

    ProviderUsageRecorder recorder = org.mockito.Mockito.mock(ProviderUsageRecorder.class);
    UUID callId = UUID.randomUUID();
    when(recorder.start("transcription", "whisper", false)).thenReturn(callId);
    var transcription = new InfomaniakSpeechTranscription(
        builder, PROPERTIES, 1, 1_000, new ProviderCallLimiter(new SimpleMeterRegistry(), 2),
        recorder);

    assertThat(transcription.transcribe("meeting.mp3", new byte[] {'I', 'D', '3'}))
        .isEqualTo("The searchable transcript.");
    verify(recorder).finish(callId, true, null, null, 4L);
    server.verify();
  }

  @Test
  void reportsProviderBatchFailures() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo(PROPERTIES.transcriptionUrl()))
        .andRespond(withSuccess("{\"batch_id\":\"batch-123\"}", MediaType.APPLICATION_JSON));
    server.expect(requestTo(PROPERTIES.transcriptionResultUrl("batch-123")))
        .andRespond(withSuccess("{\"status\":\"failed\"}", MediaType.APPLICATION_JSON));

    ProviderUsageRecorder recorder = org.mockito.Mockito.mock(ProviderUsageRecorder.class);
    UUID callId = UUID.randomUUID();
    when(recorder.start("transcription", "whisper", false)).thenReturn(callId);
    var transcription = new InfomaniakSpeechTranscription(
        builder, PROPERTIES, 1, 1_000, new ProviderCallLimiter(new SimpleMeterRegistry(), 2),
        recorder);

    assertThatThrownBy(() -> transcription.transcribe("meeting.mp3", new byte[] {'I', 'D', '3'}))
        .hasMessageContaining("transcription failed");
    verify(recorder).finish(callId, false, null, null, 2L);
    server.verify();
  }

  @Test
  void boundsEachWhisperRequestByTheRemainingOverallDeadline() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo(PROPERTIES.transcriptionUrl()))
        .andRespond(withSuccess("{\"batch_id\":\"batch-123\"}", MediaType.APPLICATION_JSON));
    server.expect(requestTo(PROPERTIES.transcriptionResultUrl("batch-123")))
        .andRespond(withSuccess("{\"status\":\"processing\"}", MediaType.APPLICATION_JSON));
    List<Duration> requestTimeouts = new ArrayList<>();
    ProviderUsageRecorder recorder = org.mockito.Mockito.mock(ProviderUsageRecorder.class);
    UUID callId = UUID.randomUUID();
    when(recorder.start("transcription", "whisper", false)).thenReturn(callId);
    var transcription = new InfomaniakSpeechTranscription(
        PROPERTIES, 500, 500, new ProviderCallLimiter(new SimpleMeterRegistry(), 2), timeout -> {
          requestTimeouts.add(timeout);
          return builder.build();
        }, TraceOperations.noop(), recorder);

    assertThatThrownBy(() -> transcription.transcribe("meeting.mp3", new byte[] {'I', 'D', '3'}))
        .hasMessageContaining("Timed out waiting");

    assertThat(requestTimeouts).hasSize(2);
    assertThat(requestTimeouts.get(0)).isLessThanOrEqualTo(Duration.ofMillis(500));
    assertThat(requestTimeouts.get(1)).isLessThan(requestTimeouts.get(0));
    verify(recorder).finish(callId, false, null, null, 2L);
    server.verify();
  }

  @Test
  void recordsZeroInvocationsWhenTheRequestClientCannotBeCreated() {
    ProviderUsageRecorder recorder = org.mockito.Mockito.mock(ProviderUsageRecorder.class);
    UUID callId = UUID.randomUUID();
    when(recorder.start("transcription", "whisper", false)).thenReturn(callId);
    var transcription = new InfomaniakSpeechTranscription(
        PROPERTIES, 1, 1_000, new ProviderCallLimiter(new SimpleMeterRegistry(), 2),
        timeout -> { throw new IllegalStateException("client unavailable"); }, TraceOperations.noop(), recorder);

    assertThatThrownBy(() -> transcription.transcribe("meeting.mp3", new byte[] {'I', 'D', '3'}))
        .hasMessage("client unavailable");
    verify(recorder).finish(callId, false, null, null, 0L);
  }

  @Test
  void countsTheInvocationWhenTheHttpRequestFails() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo(PROPERTIES.transcriptionUrl()))
        .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
            .withServerError());
    ProviderUsageRecorder recorder = org.mockito.Mockito.mock(ProviderUsageRecorder.class);
    UUID callId = UUID.randomUUID();
    when(recorder.start("transcription", "whisper", false)).thenReturn(callId);
    var transcription = new InfomaniakSpeechTranscription(
        builder, PROPERTIES, 1, 1_000, new ProviderCallLimiter(new SimpleMeterRegistry(), 2), recorder);

    // A provider 5xx is a retryable 503 (the indexing worker retries it) that keeps the provider failure as its cause.
    assertThatThrownBy(() -> transcription.transcribe("meeting.mp3", new byte[] {'I', 'D', '3'}))
        .isInstanceOf(com.begics.rag.failure.CapacityExceededException.class)
        .hasCauseInstanceOf(org.springframework.web.client.RestClientException.class);
    verify(recorder).finish(callId, false, null, null, 1L);
    server.verify();
  }
}
