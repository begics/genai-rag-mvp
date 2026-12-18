package com.begics.rag.api;

import com.begics.rag.failure.CapacityExceededException;
import com.begics.rag.failure.ProblemProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {
  private static final int CAPACITY_RETRY_SECONDS = 5;
  private static final java.util.Set<String> RESERVED_PROPERTIES =
      java.util.Set.of("status", "code", "message", "detail", "errorId", "traceId", "errors");

  @Override
  protected ResponseEntity<Object> handleExceptionInternal(Exception exception, Object body,
      HttpHeaders headers, HttpStatusCode status, WebRequest request) {
    Map<String, Object> failure = ApiFailures.describe(exception, status.value());
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, (String) failure.get("message"));
    // Same text as detail, so JSON errors and stream errors share the "message" key.
    problem.setProperty("message", problem.getDetail());
    failure.forEach((key, value) -> {
      if (!key.equals("status") && !key.equals("message")) problem.setProperty(key, value);
    });
    if (exception instanceof ProblemProperties extra) {
      // Extras add to the contract; they must never replace the correlation and status fields.
      extra.problemProperties().forEach((key, value) -> {
        if (!RESERVED_PROPERTIES.contains(key)) problem.setProperty(key, value);
      });
    }
    List<Map<String, String>> errors = fieldErrors(exception);
    if (!errors.isEmpty()) problem.setProperty("errors", errors);
    HttpHeaders responseHeaders = new HttpHeaders();
    responseHeaders.putAll(headers);
    if (exception instanceof CapacityExceededException && !responseHeaders.containsHeader("Retry-After")) {
      responseHeaders.set("Retry-After", Integer.toString(CAPACITY_RETRY_SECONDS));
    }
    responseHeaders.set("X-Error-ID", (String) failure.get("errorId"));
    responseHeaders.setCacheControl("no-store");
    return super.handleExceptionInternal(exception, problem, responseHeaders, status, request);
  }

  /** Field names and constraint messages only; rejected values are never echoed. */
  private static List<Map<String, String>> fieldErrors(Exception exception) {
    List<Map<String, String>> errors = new ArrayList<>();
    if (exception instanceof MethodArgumentNotValidException invalid) {
      invalid.getBindingResult().getFieldErrors()
          .forEach(error -> errors.add(fieldError(error.getField(), error.getDefaultMessage())));
    } else if (exception instanceof HandlerMethodValidationException invalid) {
      for (ParameterValidationResult result : invalid.getParameterValidationResults()) {
        if (result instanceof ParameterErrors parameterErrors) {
          parameterErrors.getFieldErrors()
              .forEach(error -> errors.add(fieldError(error.getField(), error.getDefaultMessage())));
        } else {
          String name = result.getMethodParameter().getParameterName();
          result.getResolvableErrors()
              .forEach(error -> errors.add(fieldError(name, error.getDefaultMessage())));
        }
      }
    } else if (exception instanceof MissingServletRequestParameterException missing) {
      errors.add(fieldError(missing.getParameterName(), "is required"));
    }
    return errors;
  }

  private static Map<String, String> fieldError(String field, String message) {
    Map<String, String> error = new LinkedHashMap<>();
    error.put("field", field == null ? "" : field);
    error.put("message", message == null ? "is invalid" : message);
    return error;
  }

  @ExceptionHandler(RuntimeException.class)
  ResponseEntity<Object> unexpected(RuntimeException exception, WebRequest request) {
    return handleExceptionInternal(exception, null, new HttpHeaders(), HttpStatus.INTERNAL_SERVER_ERROR, request);
  }
}
