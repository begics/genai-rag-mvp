package com.begics.rag.failure;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** 409 for an approve or reject on a job that is no longer awaiting approval; reports where the job is now. */
public class ApprovalConflictException extends ResponseStatusException implements ProblemProperties {
  private final transient Map<String, Object> properties = new LinkedHashMap<>();

  public ApprovalConflictException(String message, String currentStatus, String reviewedBy) {
    super(HttpStatus.CONFLICT, message);
    if (currentStatus != null) properties.put("currentStatus", currentStatus);
    if (reviewedBy != null) properties.put("reviewedBy", reviewedBy);
  }

  @Override
  public Map<String, Object> problemProperties() {
    return properties;
  }
}
