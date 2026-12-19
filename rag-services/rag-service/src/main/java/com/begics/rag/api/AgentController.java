package com.begics.rag.api;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.service.QueryCoordinator;
import com.begics.rag.service.OpsQueryRecorder;
import com.begics.rag.service.WorkspaceAccessService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/agent")
public class AgentController {
  private final QueryCoordinator coordinator;
  private final WorkspaceAccessService workspaces;
  private final ObjectMapper objectMapper;
  private final OpsQueryRecorder recorder;

  public AgentController(QueryCoordinator coordinator, WorkspaceAccessService workspaces, ObjectMapper objectMapper,
      OpsQueryRecorder recorder) {
    this.coordinator = coordinator;
    this.workspaces = workspaces;
    this.objectMapper = objectMapper;
    this.recorder = recorder;
  }

  @PostMapping("/query")
  public ApiModels.AgentQueryResponse query(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.AgentQueryRequest request) {
    UUID workspaceId = workspaces.resolve(authentication, workspace);
    return recorder.measure(workspaceId, () -> coordinator.agentQuery(request, workspaceId, null,
        PaperImportAccess.allowed(authentication)));
  }

  /** Same query as server-sent events: completed steps, draft text, then the verified result. */
  @PostMapping("/query/stream")
  public void queryStream(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.AgentQueryRequest request, HttpServletResponse response) {
    UUID workspaceId = workspaces.resolve(authentication, workspace);
    AnswerEventStream events = new AnswerEventStream(response, objectMapper);
    events.run(() -> recorder.measure(workspaceId, () -> coordinator.agentQuery(request, workspaceId, events,
        PaperImportAccess.allowed(authentication))));
  }
}
