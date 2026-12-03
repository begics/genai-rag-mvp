package de.begics.documentstore.domain.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.begics.rag.service.WorkspaceAccessService;
import de.begics.documentstore.domain.model.Document;
import de.begics.documentstore.domain.service.DocumentService;
import de.begics.documentstore.domain.service.WorkspaceService;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

class DocumentStoreControllersTest {
    private final DocumentService documents = mock(DocumentService.class);
    private final WorkspaceService workspaceService = mock(WorkspaceService.class);
    private final WorkspaceAccessService access = mock(WorkspaceAccessService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
        new DocumentController(documents, access), new WorkspaceController(workspaceService, access)).build();
    private final UUID workspaceId = UUID.randomUUID();

    @Test
    void listsDocumentsOfTheResolvedWorkspace() throws Exception {
        when(access.resolve(any(), eq(workspaceId.toString()))).thenReturn(workspaceId);
        when(documents.getDocumentsInWorkspace(workspaceId)).thenReturn(List.of(
            new Document(UUID.randomUUID(), workspaceId, "a.pdf", "pdf", OffsetDateTime.now())));

        mvc.perform(get("/api/documents").header("X-Workspace-ID", workspaceId.toString()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].source").value("a.pdf"));
    }

    @Test
    void doesNotDeleteWhenWorkspaceAccessIsDenied() throws Exception {
        UUID documentId = UUID.randomUUID();
        when(access.resolve(any(), eq(workspaceId.toString())))
            .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));

        mvc.perform(delete("/api/documents/" + documentId).header("X-Workspace-ID", workspaceId.toString()))
            .andExpect(status().isForbidden());
        verify(documents, never()).deleteDocument(any(), any());
    }

    @Test
    void deletesDocumentInTheResolvedWorkspace() throws Exception {
        UUID documentId = UUID.randomUUID();
        when(access.resolve(any(), isNull())).thenReturn(workspaceId);

        mvc.perform(delete("/api/documents/" + documentId)).andExpect(status().isNoContent());
        verify(documents).deleteDocument(documentId, workspaceId);
    }

    @Test
    void rejectsBlankWorkspaceNamesOnCreate() throws Exception {
        mvc.perform(post("/api/workspaces").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\" \"}"))
            .andExpect(status().isBadRequest());
        verify(access, never()).create(any(), any());
    }

    @Test
    void createsWorkspaceForTheCaller() throws Exception {
        when(access.create(any(), eq("Team")))
            .thenReturn(new WorkspaceAccessService.Workspace(workspaceId, "Team", "OWNER"));

        mvc.perform(post("/api/workspaces").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\" Team \"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.role").value("OWNER"));
    }

    @Test
    void checksOwnershipBeforeManagingMembers() throws Exception {
        when(access.resolve(any(), eq(workspaceId.toString())))
            .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));

        mvc.perform(post("/api/workspaces/" + workspaceId + "/members").contentType(MediaType.APPLICATION_JSON)
                .content("{\"subject\":\"bob\",\"role\":\"OWNER\"}"))
            .andExpect(status().isForbidden());
        verify(workspaceService, never()).addMember(any(), any(), any());
    }
}
