package com.begics.fileservice;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.api.IndexingController;
import com.begics.rag.security.SecurityConfiguration;
import com.begics.rag.service.IndexingJobService;
import com.begics.rag.service.InvoiceExtractionService;
import com.begics.rag.service.WorkspaceAccessService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = IndexingController.class, properties = {
    "app.file-service.enabled=true",
    "spring.security.oauth2.client.registration.keycloak.client-id=test-client",
    "spring.security.oauth2.client.provider.keycloak.authorization-uri=http://localhost:8180/realms/rag/protocol/openid-connect/auth",
    "spring.security.oauth2.client.provider.keycloak.token-uri=http://localhost:8180/realms/rag/protocol/openid-connect/token",
    "spring.security.oauth2.client.provider.keycloak.user-info-uri=http://localhost:8180/realms/rag/protocol/openid-connect/userinfo",
    "spring.security.oauth2.client.provider.keycloak.jwk-set-uri=http://localhost:8180/realms/rag/protocol/openid-connect/certs"
})
@Import(SecurityConfiguration.class)
class FileServiceSecurityTest {
  private static final UUID WORKSPACE_ID = UUID.randomUUID();

  @Autowired
  private MockMvc mvc;

  @MockitoBean
  private IndexingJobService jobs;

  @MockitoBean
  private InvoiceExtractionService invoices;

  @MockitoBean
  private WorkspaceAccessService workspaces;

  @MockitoBean
  private JwtDecoder jwtDecoder;

  @Test
  void rejectsUnauthenticatedIndexingJobRequests() throws Exception {
    mvc.perform(get("/api/indexing-jobs")).andExpect(status().isUnauthorized());
  }

  @Test
  void resolvesWorkspaceForAuthenticatedIndexingJobRequests() throws Exception {
    when(workspaces.resolve(any(), isNull())).thenReturn(WORKSPACE_ID);
    when(jobs.recent(WORKSPACE_ID)).thenReturn(List.of());

    mvc.perform(get("/api/indexing-jobs").with(oidcLogin()))
        .andExpect(status().isOk());

    verify(workspaces).resolve(any(), isNull());
    verify(jobs).recent(WORKSPACE_ID);
  }
}
