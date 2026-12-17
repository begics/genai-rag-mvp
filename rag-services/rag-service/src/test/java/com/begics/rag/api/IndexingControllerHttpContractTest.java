package com.begics.rag.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.contract.ApiModels.IndexingJobResponse;
import com.begics.rag.contract.ApiModels.S3IngestRequest;
import com.begics.rag.failure.ApprovalConflictException;
import com.begics.rag.preparation.IndexingJobService;
import com.begics.rag.service.WorkspaceAccessService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

/** IndexingController over HTTP with the real ApiExceptionHandler, so status codes and error bodies are pinned. */
class IndexingControllerHttpContractTest {
  private static final UUID WORKSPACE = UUID.randomUUID();
  private final IndexingJobService jobs = mock(IndexingJobService.class);
  private final WorkspaceAccessService workspaces = mock(WorkspaceAccessService.class);
  private final TestingAuthenticationToken user = new TestingAuthenticationToken("reviewer", "");
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new IndexingController(jobs, workspaces))
      .setControllerAdvice(new ApiExceptionHandler()).build();

  private IndexingJobResponse job(UUID id, String status) {
    return new IndexingJobResponse(id, "a.pdf", status, status, 0, null, "INDEX");
  }

  private void resolveWorkspace() {
    when(workspaces.resolve(user, null)).thenReturn(WORKSPACE);
  }

  @Test
  void listsRecentJobsOfTheResolvedWorkspace() throws Exception {
    resolveWorkspace();
    UUID id = UUID.randomUUID();
    when(jobs.recent(WORKSPACE)).thenReturn(List.of(job(id, "QUEUED")));
    mvc.perform(get("/api/indexing-jobs").principal(user))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].id").value(id.toString()))
        .andExpect(jsonPath("$[0].status").value("QUEUED"));
  }

  @Test
  void getsOneJobAndMapsAMissingJobToA404Problem() throws Exception {
    resolveWorkspace();
    UUID id = UUID.randomUUID();
    UUID missing = UUID.randomUUID();
    when(jobs.get(id, WORKSPACE)).thenReturn(job(id, "DONE"));
    when(jobs.get(missing, WORKSPACE))
        .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Indexing job not found"));
    mvc.perform(get("/api/indexing-jobs/" + id).principal(user))
        .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DONE"));
    mvc.perform(get("/api/indexing-jobs/" + missing).principal(user))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("Indexing job not found"))
        .andExpect(jsonPath("$.message").value("Indexing job not found"))
        .andExpect(jsonPath("$.errorId").isString())
        .andExpect(header().exists("X-Error-ID"));
  }

  @Test
  void s3EnqueuePassesTheIdempotencyKeyAndReturns202() throws Exception {
    resolveWorkspace();
    UUID id = UUID.randomUUID();
    when(jobs.enqueueS3(any(S3IngestRequest.class), eq(WORKSPACE), eq("reviewer"), eq("key-1")))
        .thenReturn(job(id, "QUEUED"));
    mvc.perform(post("/api/indexing-jobs/s3").principal(user).header("Idempotency-Key", "key-1")
        .contentType(MediaType.APPLICATION_JSON).content("{\"key\":\"uploads/a.pdf\"}"))
        .andExpect(status().isAccepted()).andExpect(jsonPath("$.id").value(id.toString()));
    verify(jobs).enqueueS3(new S3IngestRequest("uploads/a.pdf"), WORKSPACE, "reviewer", "key-1");
  }

  @Test
  void s3EnqueueWithoutAKeyPassesNullAndABlankObjectKeyIsAFieldError() throws Exception {
    resolveWorkspace();
    when(jobs.enqueueS3(any(S3IngestRequest.class), eq(WORKSPACE), eq("reviewer"), eq(null)))
        .thenReturn(job(UUID.randomUUID(), "QUEUED"));
    mvc.perform(post("/api/indexing-jobs/s3").principal(user)
        .contentType(MediaType.APPLICATION_JSON).content("{\"key\":\"uploads/b.pdf\"}"))
        .andExpect(status().isAccepted());
    mvc.perform(post("/api/indexing-jobs/s3").principal(user)
        .contentType(MediaType.APPLICATION_JSON).content("{\"key\":\" \"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
        .andExpect(jsonPath("$.errors[0].field").value("key"));
  }

  @Test
  void s3EnqueueKeyReuseWithDifferentContentIsA409() throws Exception {
    resolveWorkspace();
    when(jobs.enqueueS3(any(S3IngestRequest.class), eq(WORKSPACE), eq("reviewer"), eq("key-1")))
        .thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "Idempotency key reused"));
    mvc.perform(post("/api/indexing-jobs/s3").principal(user).header("Idempotency-Key", "key-1")
        .contentType(MediaType.APPLICATION_JSON).content("{\"key\":\"uploads/c.pdf\"}"))
        .andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value("Idempotency key reused"));
  }

  @Test
  void approveReturns202AndTheConflictBodyNamesTheCurrentStatus() throws Exception {
    resolveWorkspace();
    UUID id = UUID.randomUUID();
    UUID decided = UUID.randomUUID();
    UUID missing = UUID.randomUUID();
    when(jobs.approve(id, WORKSPACE, "reviewer")).thenReturn(job(id, "QUEUED"));
    when(jobs.approve(decided, WORKSPACE, "reviewer"))
        .thenThrow(new ApprovalConflictException("This job is not awaiting approval", "QUEUED", "alice"));
    when(jobs.approve(missing, WORKSPACE, "reviewer"))
        .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Indexing job not found"));
    mvc.perform(post("/api/indexing-jobs/" + id + "/approve").principal(user))
        .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("QUEUED"));
    mvc.perform(post("/api/indexing-jobs/" + decided + "/approve").principal(user))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONFLICT"))
        .andExpect(jsonPath("$.detail").value("This job is not awaiting approval"))
        .andExpect(jsonPath("$.currentStatus").value("QUEUED"))
        .andExpect(jsonPath("$.reviewedBy").value("alice"));
    mvc.perform(post("/api/indexing-jobs/" + missing + "/approve").principal(user))
        .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @Test
  void rejectReturns200AndTheConflictBodyNamesTheCurrentStatus() throws Exception {
    resolveWorkspace();
    UUID id = UUID.randomUUID();
    UUID decided = UUID.randomUUID();
    UUID missing = UUID.randomUUID();
    when(jobs.reject(id, WORKSPACE, "reviewer")).thenReturn(job(id, "REJECTED"));
    when(jobs.reject(decided, WORKSPACE, "reviewer"))
        .thenThrow(new ApprovalConflictException("This job is not awaiting approval", "REJECTED", "bob"));
    when(jobs.reject(missing, WORKSPACE, "reviewer"))
        .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Indexing job not found"));
    mvc.perform(post("/api/indexing-jobs/" + id + "/reject").principal(user))
        .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
    mvc.perform(post("/api/indexing-jobs/" + decided + "/reject").principal(user))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.detail").value("This job is not awaiting approval"))
        .andExpect(jsonPath("$.currentStatus").value("REJECTED"))
        .andExpect(jsonPath("$.reviewedBy").value("bob"));
    mvc.perform(post("/api/indexing-jobs/" + missing + "/reject").principal(user))
        .andExpect(status().isNotFound()).andExpect(jsonPath("$.detail").value("Indexing job not found"));
  }
}
