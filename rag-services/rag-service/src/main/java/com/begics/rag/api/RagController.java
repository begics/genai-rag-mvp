package com.begics.rag.api;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.service.QueryCommand;
import com.begics.rag.service.AnswerProgress;
import com.begics.rag.service.FollowUpSuggestions;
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
@RequestMapping("/api")
public class RagController {
  private final QueryCoordinator coordinator;
  private final WorkspaceAccessService workspaces;
  private final ObjectMapper objectMapper;
  private final OpsQueryRecorder recorder;
  private final FollowUpSuggestions suggestions;

  public RagController(QueryCoordinator coordinator, WorkspaceAccessService workspaces, ObjectMapper objectMapper,
      OpsQueryRecorder recorder) {
    this(coordinator, workspaces, objectMapper, recorder, (FollowUpSuggestions) null);
  }

  /** Follow-up suggestions are optional: without the bean, streamed answers end with the result. */
  @org.springframework.beans.factory.annotation.Autowired
  public RagController(QueryCoordinator coordinator, WorkspaceAccessService workspaces, ObjectMapper objectMapper,
      OpsQueryRecorder recorder, org.springframework.beans.factory.ObjectProvider<FollowUpSuggestions> suggestions) {
    this(coordinator, workspaces, objectMapper, recorder, suggestions.getIfAvailable());
  }

  RagController(QueryCoordinator coordinator, WorkspaceAccessService workspaces, ObjectMapper objectMapper,
      OpsQueryRecorder recorder, FollowUpSuggestions suggestions) {
    this.coordinator = coordinator;
    this.workspaces = workspaces;
    this.objectMapper = objectMapper;
    this.recorder = recorder;
    this.suggestions = suggestions;
  }

  private java.util.List<String> followUps(String question, ApiModels.QueryResponse result) {
    if (suggestions == null || result == null) return java.util.List.of();
    ApiModels.ExecutionMetadata metadata = result.executionMetadata();
    String asked = metadata != null && metadata.standaloneQuestion() != null ? metadata.standaloneQuestion() : question;
    return suggestions.suggest(asked, result.answer(), result.sources(), metadata);
  }

  @PostMapping("/query")
  public ApiModels.QueryResponse query(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.QueryRequest request) {
    UUID workspaceId = workspaces.resolve(authentication, workspace);
    return recorder.measure(workspaceId,
        () -> coordinator.answer(QueryCommand.direct(request, workspaceId, AnswerProgress.NONE,
            PaperImportAccess.allowed(authentication))));
  }

  /** Same query as server-sent events: draft text while it is generated, then the verified result. */
  @PostMapping("/query/stream")
  public void queryStream(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.QueryRequest request, HttpServletResponse response) {
    UUID workspaceId = workspaces.resolve(authentication, workspace);
    AnswerEventStream events = new AnswerEventStream(response, objectMapper);
    events.run(() -> recorder.measure(workspaceId,
        () -> coordinator.answer(QueryCommand.direct(request, workspaceId, events,
            PaperImportAccess.allowed(authentication)))), result -> followUps(request.question(), result));
  }
}
