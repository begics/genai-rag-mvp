package com.begics.rag.api;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.improvement.PromptVersionService;
import com.begics.rag.improvement.SelfImprovementService;
import com.begics.rag.service.WorkspaceAccessService;
import com.begics.rag.store.ImprovementStore;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Business refusals of prompt versioning reach the client as 409 with the reason, not as a 500. */
class PromptRefusalContractTest {
  private static final UUID WORKSPACE = UUID.randomUUID();
  private final ImprovementStore store = mock(ImprovementStore.class);
  private final WorkspaceAccessService workspaces = mock(WorkspaceAccessService.class);
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new SelfImprovementController(
      mock(SelfImprovementService.class), new PromptVersionService(store), workspaces))
      .setControllerAdvice(new ApiExceptionHandler()).build();
  private final TestingAuthenticationToken user = new TestingAuthenticationToken("user", "");

  @Test
  void promoteWithoutEnoughEvidenceIsAConflictWithTheReason() throws Exception {
    when(workspaces.resolve(user, null)).thenReturn(WORKSPACE);
    when(store.classifiedFeedbackCount(WORKSPACE)).thenReturn(1L);
    mvc.perform(post("/api/self-improvement/prompts/promote").principal(user).param("version", "v2"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.detail").value(
            "Cannot promote prompt: need at least 3 classified feedback samples, have 1"))
        .andExpect(jsonPath("$.code").value("CONFLICT"));
  }

  @Test
  void promotingAnUnknownVersionIsNotFoundWithTheReason() throws Exception {
    when(workspaces.resolve(user, null)).thenReturn(WORKSPACE);
    when(store.classifiedFeedbackCount(WORKSPACE)).thenReturn(5L);
    org.mockito.Mockito.doThrow(new org.springframework.web.server.ResponseStatusException(
            org.springframework.http.HttpStatus.NOT_FOUND, "Prompt version does not exist: v9"))
        .when(store).promotePrompt(WORKSPACE, "v9");
    mvc.perform(post("/api/self-improvement/prompts/promote").principal(user).param("version", "v9"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("Prompt version does not exist: v9"))
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  void registeringASecondActivePromptIsAConflictWithTheReason() throws Exception {
    when(workspaces.resolve(user, null)).thenReturn(WORKSPACE);
    when(store.promptVersions(WORKSPACE)).thenReturn(List.of(
        new ImprovementStore.PromptVersion("v1", "Existing.", "ACTIVE")));
    mvc.perform(post("/api/self-improvement/prompts/register").principal(user)
        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":\"v2\",\"instruction\":\"New.\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.detail").value("Workspace already has an active prompt"));
  }
}
