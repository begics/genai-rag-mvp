package com.begics.rag.api;

import com.begics.rag.failure.CapacityExceededException;
import io.opentelemetry.api.trace.Span;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.server.ResponseStatusException;

final class ApiFailures {
  private static final Logger log = LoggerFactory.getLogger(ApiFailures.class);

  static Map<String, Object> describe(Exception exception, int status) {
    String code = switch (status) {
      case 400 -> "INVALID_REQUEST";
      case 401 -> "AUTHENTICATION_REQUIRED";
      case 403 -> "ACCESS_DENIED";
      case 404 -> "NOT_FOUND";
      case 409 -> "CONFLICT";
      case 413 -> "UPLOAD_TOO_LARGE";
      case 429 -> "RATE_LIMITED";
      case 502, 503, 504 -> "SERVICE_UNAVAILABLE";
      default -> status >= 500 ? "INTERNAL_ERROR" : "REQUEST_FAILED";
    };
    String message = switch (status) {
      case 400 -> "The request is invalid. Check the required fields and input limits.";
      case 401 -> "Your session has expired. Sign in again.";
      case 403 -> "You do not have permission for this action. Check the selected workspace.";
      case 404 -> "The requested item was not found or is no longer available.";
      case 409 -> "This action conflicts with the current state. Refresh before trying again.";
      case 413 -> "The upload exceeds the allowed size. Upload a smaller file or batch.";
      case 429 -> "Too many requests. Wait before trying again.";
      case 502, 503, 504 -> "A required service is unavailable. Check the operation status before retrying.";
      default -> status >= 500
          ? "The request could not be completed. Check the operation status and report the error reference."
          : "The request could not be completed.";
    };
    // Client errors and capacity rejections carry reasons that are safe to show; other 5xx do not.
    if (exception instanceof ResponseStatusException described && described.getReason() != null
        && (status < 500 || described instanceof CapacityExceededException)) {
      message = described.getReason();
    }
    Map<String, Object> detail = new LinkedHashMap<>();
    String errorId = UUID.randomUUID().toString();
    detail.put("status", status);
    detail.put("code", code);
    detail.put("message", message);
    detail.put("errorId", errorId);
    if (Span.current().getSpanContext().isValid()) {
      detail.put("traceId", Span.current().getSpanContext().getTraceId());
    }
    log.warn("API failure reference={} status={} type={}", errorId, status, exception.getClass().getName());
    return detail;
  }

  private ApiFailures() {}
}
