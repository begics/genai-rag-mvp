package com.begics.rag.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.quality.RagasEvaluationService;
import com.begics.rag.service.WorkspaceAccessService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

class OpsRagasControllerTest {
  private static final UUID WORKSPACE = UUID.randomUUID();
  private final RagasEvaluationService evaluations = mock(RagasEvaluationService.class);
  private final WorkspaceAccessService workspaces = mock(WorkspaceAccessService.class);
  private final TestingAuthenticationToken user = new TestingAuthenticationToken("admin", "");
  private final JsonMapper json = JsonMapper.builder().build();
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new OpsRagasController(evaluations, workspaces))
      .setControllerAdvice(new ApiExceptionHandler()).build();

  @Test
  void listsGetsAndStartsJobsWithinTheResolvedWorkspace() throws Exception {
    when(workspaces.resolve(user, null)).thenReturn(WORKSPACE);
    UUID jobId = UUID.randomUUID();
    when(evaluations.list(WORKSPACE)).thenReturn(json.readTree("[{\"id\":\"j1\"}]"));
    when(evaluations.get(WORKSPACE, jobId)).thenReturn(json.readTree("{\"status\":\"RUNNING\"}"));
    when(evaluations.start(eq(WORKSPACE), any(RagasEvaluationService.StartRequest.class)))
        .thenReturn(json.readTree("{\"id\":\"new\"}"));

    mvc.perform(get("/api/ops/ragas/jobs").principal(user))
        .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value("j1"));
    mvc.perform(get("/api/ops/ragas/jobs/" + jobId).principal(user))
        .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RUNNING"));
    mvc.perform(post("/api/ops/ragas/jobs").principal(user).contentType(MediaType.APPLICATION_JSON)
        .content("{\"dataset\":\"default\",\"records\":[]}"))
        .andExpect(status().isAccepted()).andExpect(jsonPath("$.id").value("new"));
  }

  @Test
  void mapsServiceRefusalsAndUnreadableBodiesToProblemResponses() throws Exception {
    when(workspaces.resolve(user, null)).thenReturn(WORKSPACE);
    UUID missing = UUID.randomUUID();
    when(evaluations.get(WORKSPACE, missing))
        .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Evaluation job not found"));
    when(evaluations.start(eq(WORKSPACE), any(RagasEvaluationService.StartRequest.class)))
        .thenThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "evaluator internals"));

    mvc.perform(get("/api/ops/ragas/jobs/" + missing).principal(user))
        .andExpect(status().isNotFound()).andExpect(jsonPath("$.detail").value("Evaluation job not found"));
    mvc.perform(post("/api/ops/ragas/jobs").principal(user).contentType(MediaType.APPLICATION_JSON)
        .content("{\"dataset\":\"default\"}"))
        .andExpect(status().isBadGateway()).andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
    mvc.perform(post("/api/ops/ragas/jobs").principal(user).contentType(MediaType.APPLICATION_JSON)
        .content("{not json"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
  }
}
