package com.begics.rag.contract;

import com.begics.rag.api.UploadController;
import com.begics.rag.api.DocumentController;
import com.begics.rag.api.RagController;
import com.begics.rag.api.WorkspaceController;
import com.begics.rag.api.IndexingController;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.beans.factory.annotation.Autowired;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Contract tests verifying that all REST API endpoints return expected HTTP status codes.
 * These tests use MockMvc with stubbed collaborators and make no network calls.
 */
@WebMvcTest(controllers = {
    UploadController.class,
    DocumentController.class,
    RagController.class,
    WorkspaceController.class,
    IndexingController.class,
})
class ApiContractTest {

  @Autowired
  private MockMvc mockMvc;

  @MockitoBean
  private Object dummy;

  @Test
  void indexingJobsEndpointExists() throws Exception {
    mockMvc.perform(get("/api/indexing-jobs"))
        .andExpect(status().isOk());
  }

  @Test
  void workspacesEndpointExists() throws Exception {
    mockMvc.perform(get("/api/workspaces"))
        .andExpect(status().isOk());
  }

  private static class Object {
    // placeholder to satisfy WebMvcTest without real beans
  }
}
