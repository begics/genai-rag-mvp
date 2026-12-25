package com.begics.rag.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

class AnswerEventStreamTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final MockHttpServletResponse response = new MockHttpServletResponse();
  private final AnswerEventStream stream = new AnswerEventStream(response, JSON);

  @Test
  void sendsDraftsThenTheResultAndLeavesOutEmptyDrafts() throws Exception {
    stream.run(() -> {
      stream.draft(null);
      stream.draft("");
      stream.draft("Hold");
      return Map.of("answer", "Hold it.");
    });

    assertThat(response.getContentAsString()).isEqualTo(
        "event: draft\ndata: {\"text\":\"Hold\"}\n\nevent: result\ndata: {\"answer\":\"Hold it.\"}\n\n");
    assertThat(response.getContentType()).startsWith("text/event-stream");
    assertThat(response.getHeader("X-Accel-Buffering")).isEqualTo("no");
  }

  @Test
  void aFailureBeforeTheFirstEventKeepsItsNormalHttpError() throws Exception {
    var failure = new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "busy");

    assertThatThrownBy(() -> stream.run(() -> {
      throw failure;
    })).isSameAs(failure);
    assertThat(response.isCommitted()).isFalse();
    assertThat(response.getContentAsString()).isEmpty();
  }

  @Test
  void aFailureAfterADraftEndsTheStreamWithItsStatus() throws Exception {
    stream.run(() -> {
      stream.draft("Hold");
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "busy");
    });

    assertThat(response.getContentAsString()).contains("event: error").contains("\"status\":503");
  }

  /** A reader who leaves must stop the model call, not cause an error. */
  @Test
  void aReaderWhoLeavesStopsTheQueryQuietly() throws Exception {
    AtomicBoolean continued = new AtomicBoolean();
    var gone = leavesAfter(0);
    gone.run(() -> {
      gone.draft("Hold");
      continued.set(true);
      return Map.of();
    });
    assertThat(continued).isFalse();
  }

  @Test
  void aReaderWhoLeavesBeforeTheErrorEventIsIgnored() throws Exception {
    var gone = leavesAfter(1);
    gone.run(() -> {
      gone.draft("Hold");
      throw new IllegalStateException("model failed");
    });
  }

  private static AnswerEventStream leavesAfter(int events) throws IOException {
    HttpServletResponse closing = mock(HttpServletResponse.class);
    var output = mock(ServletOutputStream.class);
    var opened = when(closing.getOutputStream());
    for (int i = 0; i < events; i++) {
      opened = opened.thenReturn(output);
    }
    opened.thenThrow(new IOException("connection reset"));
    return new AnswerEventStream(closing, JSON);
  }
}
