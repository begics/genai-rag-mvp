package com.begics.rag.failure;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Expected capacity rejection whose message is safe to show to users. */
public class CapacityExceededException extends ResponseStatusException {
  public CapacityExceededException(String message) {
    super(HttpStatus.SERVICE_UNAVAILABLE, message);
  }

  public CapacityExceededException(String message, Throwable cause) {
    super(HttpStatus.SERVICE_UNAVAILABLE, message, cause);
  }
}
