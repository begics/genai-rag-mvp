package com.begics.rag.contract;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.api.DocumentController;
import com.begics.rag.api.IndexingController;
import com.begics.rag.api.RagController;
import com.begics.rag.api.UploadController;
import com.begics.rag.api.WorkspaceController;
import com.begics.rag.document.DocumentContentService;
import com.begics.rag.document.IndexedDocumentService;
import com.begics.rag.preparation.DocumentUploadService;
import com.begics.rag.preparation.IndexingJobService;
import com.begics.rag.preparation.StorageQuotaService;
import com.begics.rag.service.OpsQueryRecorder;
import com.begics.rag.service.QueryCoordinator;
import com.begics.rag.service.WorkspaceAccessService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.web.OAuth2ResourceServerWebSecurityAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** Verifies key REST mappings with isolated collaborators and no network calls. */
@WebMvcTest(controllers = {
    UploadController.class,
    DocumentController.class,
    RagController.class,
    WorkspaceController.class,
    IndexingController.class
})
@AutoConfigureMockMvc(addFilters = false)
@ImportAutoConfiguration(exclude = OAuth2ResourceServerWebSecurityAutoConfiguration.class)
class ApiContractTest {
  @Autowired MockMvc mockMvc;
  @MockitoBean DocumentUploadService uploadService;
  @MockitoBean WorkspaceAccessService workspaces;
  @MockitoBean com.begics.rag.service.IdempotentCreations creations;
  @MockitoBean DocumentContentService documentContent;
  @MockitoBean IndexedDocumentService indexedDocuments;
  @MockitoBean StorageQuotaService storageQuota;
  @MockitoBean QueryCoordinator queryCoordinator;
  @MockitoBean OpsQueryRecorder queryRecorder;
  @MockitoBean IndexingJobService indexingJobs;

  @Test
  void indexingJobsEndpointExists() throws Exception {
    mockMvc.perform(get("/api/indexing-jobs")).andExpect(status().isOk());
  }

  @Test
  void indexingJobsCarryStepProgressAsAdditiveJsonFields() throws Exception {
    var running = new ApiModels.IndexingJobResponse(
        java.util.UUID.randomUUID(), "a.pdf", "PROCESSING", "EMBEDDING", 0, null, "INDEX", "[]", null,
        null, null, null, null, null, null, null, 1, null, 120, 480, 12_500L);
    var idle = new ApiModels.IndexingJobResponse(
        java.util.UUID.randomUUID(), "b.pdf", "QUEUED", "QUEUED", 0, null, "INDEX");
    org.mockito.Mockito.when(workspaces.resolve(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
        .thenReturn(java.util.UUID.randomUUID());
    org.mockito.Mockito.when(indexingJobs.recent(org.mockito.ArgumentMatchers.any()))
        .thenReturn(java.util.List.of(running, idle));

    mockMvc.perform(get("/api/indexing-jobs"))
        .andExpect(status().isOk())
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].progressDone").value(120))
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].progressTotal").value(480))
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].stageElapsedMillis").value(12500))
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].attemptCount").value(1))
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[1].progressDone").doesNotExist());
  }

  @Test
  void workspacesEndpointExists() throws Exception {
    mockMvc.perform(get("/api/workspaces")).andExpect(status().isOk());
  }
}
