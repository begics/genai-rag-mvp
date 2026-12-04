package com.begics.rag.api;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.service.AnswerProgress;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/**
 * Writes a query's progress as server-sent events: {@code step}, {@code draft}, then one {@code result}
 * or {@code error}. Nothing is sent until the first event, so a query that fails before producing any
 * progress is answered with its normal HTTP error.
 */
final class AnswerEventStream implements AnswerProgress {
  private static final Logger log = LoggerFactory.getLogger(AnswerEventStream.class);

  private final HttpServletResponse response;
  private final ObjectMapper objectMapper;
  private boolean started;

  AnswerEventStream(HttpServletResponse response, ObjectMapper objectMapper) {
    this.response = response;
    this.objectMapper = objectMapper;
  }

  /** Runs the query and ends the stream with its result, or with an error event once events were sent. */
  void run(Supplier<?> query) {
    try {
      send("result", query.get());
    } catch (ClientDisconnectedException exception) {
      log.debug("Client left before the answer was complete");
    } catch (RuntimeException exception) {
      if (!started) {
        throw exception;
      }
      log.warn("Query failed after streaming started: {}", exception.getClass().getName());
      boolean described = exception instanceof ResponseStatusException status && status.getReason() != null;
      try {
        send("error", Map.of(
            "status", exception instanceof ResponseStatusException status ? status.getStatusCode().value() : 500,
            "message", described
                ? ((ResponseStatusException) exception).getReason()
                : "The answer could not be completed. Try again."));
      } catch (ClientDisconnectedException ignored) {
        // Nobody is left to tell.
      }
    }
  }

  @Override
  public void step(ApiModels.AgentStepResponse step) {
    send("step", step);
  }

  @Override
  public void draft(String text) {
    if (text != null && !text.isEmpty()) {
      send("draft", Map.of("text", text));
    }
  }

  private void send(String event, Object data) {
    try {
      if (!started) {
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        // Tells Nginx to pass events through as they are written.
        response.setHeader("X-Accel-Buffering", "no");
        started = true;
      }
      String frame = "event: " + event + "\ndata: " + objectMapper.writeValueAsString(data) + "\n\n";
      response.getOutputStream().write(frame.getBytes(StandardCharsets.UTF_8));
      response.flushBuffer();
    } catch (IOException exception) {
      throw new ClientDisconnectedException(exception);
    }
  }

  /** Stops the running query, including the model call, when the reader is gone. */
  static final class ClientDisconnectedException extends RuntimeException {
    ClientDisconnectedException(IOException cause) {
      super(cause);
    }
  }
}
