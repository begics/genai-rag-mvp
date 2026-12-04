package com.begics.rag.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

class MlxWhisperSpeechTranscriptionTest {
  @Test
  void sendsSupportedAudioToTheLocalServiceWithBearerAuthentication() {
    RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:18766");
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    server.expect(requestTo("http://localhost:18766/v1/transcriptions"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("Authorization", "Bearer local-test-token"))
        .andExpect(header("X-File-Extension", "mp3"))
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_OCTET_STREAM))
        .andExpect(content().bytes(new byte[] {'I', 'D', '3'}))
        .andRespond(withSuccess("{\"text\":\"  Local transcript.  \"}", MediaType.APPLICATION_JSON));

    var transcription = new MlxWhisperSpeechTranscription(builder.build(), "local-test-token");

    assertThat(transcription.available()).isTrue();
    assertThat(transcription.supports("meeting.MP3")).isTrue();
    assertThat(transcription.transcribe("meeting.mp3", new byte[] {'I', 'D', '3'}))
        .isEqualTo("Local transcript.");
    server.verify();
  }

  @Test
  void acceptsTheComposeWhisperHostAndRejectsExternalHosts() {
    assertThat(new MlxWhisperSpeechTranscription(
            RestClient.builder(), "http://whisper:18766", "local-test-token", 1000).available())
        .isTrue();
    assertThatThrownBy(() -> new MlxWhisperSpeechTranscription(
            RestClient.builder(), "http://example.com:18766", "local-test-token", 1000))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("RAG_MLX_WHISPER_BASE_URL");
  }

  @Test
  void rejectsUnsupportedFormatsAndEmptyFilesBeforeCallingTheService() {
    var transcription = new MlxWhisperSpeechTranscription(RestClient.builder().build(), "local-test-token");

    assertThatThrownBy(() -> transcription.transcribe("notes.txt", new byte[] {1}))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("format is not supported");
    assertThatThrownBy(() -> transcription.transcribe("meeting.mp3", new byte[0]))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("file is empty");
  }
}
