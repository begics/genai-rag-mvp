package com.begics.rag.model;

import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.domain.TranscriptionFormats;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

final class MlxWhisperSpeechTranscription implements SpeechTranscription {
  private static final int MAX_FILE_BYTES = 100 * 1024 * 1024;
  private static final String TRANSCRIPTION_PATH = "/v1/transcriptions";

  private final RestClient restClient;
  private final String apiToken;

  MlxWhisperSpeechTranscription(
      RestClient.Builder builder, String baseUrl, String apiToken, int timeoutMs) {
    validateSettings(baseUrl, apiToken, timeoutMs);
    Duration timeout = Duration.ofMillis(timeoutMs);
    HttpClient httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
    JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
    requestFactory.setReadTimeout(timeout);
    this(builder.baseUrl(baseUrl).requestFactory(requestFactory).build(), apiToken);
  }

  MlxWhisperSpeechTranscription(RestClient restClient, String apiToken) {
    this.restClient = restClient;
    this.apiToken = apiToken;
  }

  @Override
  public boolean available() {
    return true;
  }

  @Override
  public boolean supports(String filename) {
    return TranscriptionFormats.supports(filename);
  }

  @Override
  public String transcribe(String filename, byte[] content) {
    if (!supports(filename)) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This audio/video format is not supported");
    }
    if (content == null || content.length == 0) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Audio/video file is empty");
    }
    if (content.length > MAX_FILE_BYTES) {
      throw new ResponseStatusException(
          HttpStatus.CONTENT_TOO_LARGE, "Audio/video transcription requires a file up to 100 MiB");
    }
    String extension = filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT);
    Transcript response = restClient.post()
        .uri(TRANSCRIPTION_PATH)
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiToken)
        .header("X-File-Extension", extension)
        .contentType(MediaType.APPLICATION_OCTET_STREAM)
        .body(content)
        .retrieve()
        .body(Transcript.class);
    if (response == null || response.text() == null || response.text().isBlank()) {
      throw new IllegalStateException("Local MLX Whisper returned an empty transcript");
    }
    return response.text().strip();
  }

  private static void validateSettings(String baseUrl, String apiToken, int timeoutMs) {
    if (apiToken == null || apiToken.isBlank()) {
      throw new IllegalStateException("RAG_MLX_WHISPER_API_TOKEN must be configured");
    }
    if (timeoutMs < 1) {
      throw new IllegalStateException("RAG_MLX_WHISPER_TIMEOUT_MS must be positive");
    }
    try {
      URI uri = URI.create(baseUrl);
      String host = uri.getHost();
      if (!"http".equals(uri.getScheme()) || host == null || uri.getUserInfo() != null
          || uri.getQuery() != null || uri.getFragment() != null
          || !(host.equals("localhost") || host.equals("127.0.0.1")
              || host.equals("host.docker.internal") || host.equals("whisper"))) {
        throw new IllegalArgumentException();
      }
    } catch (IllegalArgumentException exception) {
      throw new IllegalStateException(
          "RAG_MLX_WHISPER_BASE_URL must use HTTP on localhost, host.docker.internal, or whisper", exception);
    }
  }

  private record Transcript(String text) {}
}
