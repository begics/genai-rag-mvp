package com.begics.rag.api;

import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {
  @Override
  protected ResponseEntity<Object> handleExceptionInternal(Exception exception, Object body,
      HttpHeaders headers, HttpStatusCode status, WebRequest request) {
    Map<String, Object> failure = ApiFailures.describe(exception, status.value());
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, (String) failure.get("message"));
    failure.forEach((key, value) -> {
      if (!key.equals("status") && !key.equals("message")) problem.setProperty(key, value);
    });
    HttpHeaders responseHeaders = new HttpHeaders();
    responseHeaders.putAll(headers);
    responseHeaders.set("X-Error-ID", (String) failure.get("errorId"));
    responseHeaders.setCacheControl("no-store");
    return super.handleExceptionInternal(exception, problem, responseHeaders, status, request);
  }

  @ExceptionHandler(RuntimeException.class)
  ResponseEntity<Object> unexpected(RuntimeException exception, WebRequest request) {
    return handleExceptionInternal(exception, null, new HttpHeaders(), HttpStatus.INTERNAL_SERVER_ERROR, request);
  }
}
