package com.begics.rag.service;

import com.begics.rag.store.OpsIncidentStore;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import java.time.Instant;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class OpsIncidentService {
  private final OpsIncidentStore store;

  public OpsIncidentService(OpsIncidentStore store) {
    this.store = store;
  }

  public List<Signal> signals(UUID workspace, int days) {
    if (days < 1 || days > 90) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Period must be between 1 and 90 days");
    return store.signals(workspace, days).stream()
        .map(s -> new Signal(s.type(), s.id(), s.createdAt(), s.description(), s.diagnosticId(),
            s.failureMode(), s.failureStage(), s.failureStageDurationMs())).toList();
  }

  public List<Incident> list(UUID workspace) {
    return store.list(workspace).stream().map(i -> new Incident(i.id(), i.signalType(), i.signalId(), i.stage(),
        i.symptom(), i.cause(), i.action(), i.verification(), i.followUp(), i.status(), i.createdBy(),
        i.createdAt(), i.updatedAt())).toList();
  }

  public UUID create(UUID workspace, String subject, Request request) {
    if ((request.signalType() == null) != (request.signalId() == null)
        || (request.signalType() != null && !store.signalExists(workspace, request.signalType(), request.signalId()))) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Signal not found in this workspace");
    }
    UUID id = UUID.randomUUID();
    try {
      store.create(workspace, id, subject, request.note());
    } catch (DuplicateKeyException exception) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "An incident already exists for this signal", exception);
    }
    return id;
  }

  public void update(UUID workspace, UUID id, Request request) {
    if (request.signalType() != null || request.signalId() != null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "An incident's signal cannot be changed");
    }
    if (store.update(workspace, id, request.note()) == 0) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Incident not found");
    }
  }

  public record Request(
      @Pattern(regexp = "FEEDBACK|QUERY_FAILURE") String signalType,
      @jakarta.validation.constraints.Positive Long signalId,
      @NotNull @Pattern(regexp = "unknown|upload|scan|extract|screen|review|chunk|embed|index|access|plan|search|rerank|answer|check|respond") String stage,
      @NotBlank @Size(max = 2000) String symptom,
      @NotNull @Size(max = 4000) String cause,
      @NotNull @Size(max = 4000) String action,
      @NotNull @Size(max = 4000) String verification,
      @NotNull @Size(max = 4000) String followUp,
      @NotNull @Pattern(regexp = "OPEN|RESOLVED") String status) {
    OpsIncidentStore.Note note() {
      return new OpsIncidentStore.Note(signalType, signalId, stage, symptom, cause, action, verification, followUp, status);
    }
  }

  public record Signal(String type, long id, Instant createdAt, String description, UUID diagnosticId,
                       String failureMode, String failureStage, Long failureStageDurationMs) {}
  public record Incident(UUID id, String signalType, Long signalId, String stage, String symptom,
                         String cause, String action, String verification, String followUp, String status,
                         String createdBy, Instant createdAt, Instant updatedAt) {}
}
