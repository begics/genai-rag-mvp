package com.begics.rag.api;

import com.begics.rag.service.IdempotentCreations;
import com.begics.rag.service.OpsIncidentService;
import com.begics.rag.service.WorkspaceAccessService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ops")
public class OpsIncidentController {
  private final OpsIncidentService incidents;
  private final WorkspaceAccessService workspaces;
  private final IdempotentCreations creations;

  public OpsIncidentController(
      OpsIncidentService incidents, WorkspaceAccessService workspaces, IdempotentCreations creations) {
    this.incidents = incidents;
    this.workspaces = workspaces;
    this.creations = creations;
  }

  @GetMapping("/signals")
  public List<OpsIncidentService.Signal> signals(Authentication auth,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @RequestParam(defaultValue = "7") int days) {
    return incidents.signals(workspaces.resolve(auth, workspace), days);
  }

  @GetMapping("/incidents")
  public List<OpsIncidentService.Incident> list(Authentication auth,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace) {
    return incidents.list(workspaces.resolve(auth, workspace));
  }

  @PostMapping("/incidents")
  @ResponseStatus(HttpStatus.CREATED)
  public Created create(Authentication auth,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
      @Valid @RequestBody OpsIncidentService.Request request) {
    return new Created(creations.incident(
        workspaces.resolve(auth, workspace), auth.getName(), request, idempotencyKey));
  }

  @PutMapping("/incidents/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void update(Authentication auth,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace, @PathVariable UUID id,
      @Valid @RequestBody OpsIncidentService.Request request) {
    incidents.update(workspaces.resolve(auth, workspace), id, request);
  }

  public record Created(UUID id) {}
}
