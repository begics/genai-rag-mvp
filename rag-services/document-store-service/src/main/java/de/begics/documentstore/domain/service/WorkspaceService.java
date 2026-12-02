package de.begics.documentstore.domain.service;

import com.begics.rag.service.WorkspaceAccessService;
import de.begics.documentstore.domain.model.Workspace;
import de.begics.documentstore.domain.model.WorkspaceMember;
import de.begics.documentstore.domain.model.WorkspaceMemberRole;
import de.begics.documentstore.domain.repository.WorkspaceStore;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Service
public class WorkspaceService {

    private final WorkspaceStore workspaceStore;
    private final WorkspaceAccessService workspaceAccessService;

    public WorkspaceService(WorkspaceStore workspaceStore, WorkspaceAccessService workspaceAccessService) {
        this.workspaceStore = workspaceStore;
        this.workspaceAccessService = workspaceAccessService;
    }

    public Workspace getWorkspaceById(UUID workspaceId) {
        return workspaceStore.findById(workspaceId)
            .orElseThrow(() -> new IllegalArgumentException("Workspace not found: " + workspaceId));
    }

    public List<Workspace> getAllWorkspaces() {
        return workspaceStore.findAll();
    }

    public Workspace createWorkspace(String name) {
        Workspace workspace = new Workspace(UUID.randomUUID(), name, OffsetDateTime.now());
        return workspaceStore.create(workspace);
    }

    public Workspace updateWorkspace(UUID workspaceId, String name) {
        Workspace workspace = new Workspace(workspaceId, name, OffsetDateTime.now());
        return workspaceStore.update(workspace);
    }

    public List<WorkspaceMember> getWorkspaceMembers(UUID workspaceId) {
        return workspaceStore.findMembers(workspaceId);
    }

    public WorkspaceMember addMemberToWorkspace(UUID workspaceId, String subject, WorkspaceMemberRole role) {
        return workspaceStore.addMember(workspaceId, subject, role);
    }

    public void removeMemberFromWorkspace(UUID workspaceId, String subject) {
        workspaceStore.removeMember(workspaceId, subject);
    }

}
