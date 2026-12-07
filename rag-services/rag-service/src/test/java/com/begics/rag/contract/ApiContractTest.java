package com.begics.rag.contract;

import com.begics.rag.api.UploadController;
import com.begics.rag.api.DocumentController;
import com.begics.rag.api.RagController;
import com.begics.rag.api.WorkspaceController;
import com.begics.rag.api.IndexingController;
import com.begics.rag.document.DocumentCompareService;
import com.begics.rag.document.DocumentContentService;
import com.begics.rag.document.IndexedDocumentService;
import com.begics.rag.document.InvoiceExtractionService;
import com.begics.rag.preparation.DocumentUploadService;
import com.begics.rag.preparation.IndexingJobService;
import com.begics.rag.preparation.StorageQuotaService;
import com.begics.rag.service.OpsQueryRecorder;
import com.begics.rag.service.QueryCoordinator;
import com.begics.rag.service.WorkspaceAccessService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.security.oauth2.client.autoconfigure.servlet.OAuth2ClientWebSecurityAutoConfiguration;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.web.OAuth2ResourceServerWebSecurityAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;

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
@AutoConfigureMockMvc(addFilters = false)
@ImportAutoConfiguration(exclude = {
    OAuth2ClientWebSecurityAutoConfiguration.class,
    OAuth2ResourceServerWebSecurityAutoConfiguration.class,
})
class ApiContractTest {

  @Autowired
  private MockMvc mockMvc;

  @MockitoBean
  private ClientRegistrationRepository clientRegistrations;

  @MockitoBean
  private DocumentUploadService uploadService;

  @MockitoBean
  private WorkspaceAccessService workspaces;

  @MockitoBean
  private DocumentContentService documentContent;

  @MockitoBean
  private DocumentCompareService documentCompare;

  @MockitoBean
  private IndexedDocumentService indexedDocuments;

  @MockitoBean
  private StorageQuotaService storageQuota;

  @MockitoBean
  private QueryCoordinator queryCoordinator;

  @MockitoBean
  private OpsQueryRecorder queryRecorder;

  @MockitoBean
  private IndexingJobService indexingJobs;

  @MockitoBean
  private InvoiceExtractionService invoiceExtraction;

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
}
