package de.begics.documentstore.domain.service;

import de.begics.documentstore.domain.model.Workspace;
import de.begics.documentstore.domain.model.WorkspaceMember;
import de.begics.documentstore.domain.model.WorkspaceMemberRole;
import de.begics.documentstore.domain.repository.WorkspaceStore;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class WorkspaceService {
    static final int MAX_NAME_LENGTH = 120;
    static final int MAX_SUBJECT_LENGTH = 200;

    private final WorkspaceStore workspaceStore;

    public WorkspaceService(WorkspaceStore workspaceStore) {
        this.workspaceStore = workspaceStore;
    }

    public Workspace getWorkspace(UUID workspaceId) {
        return workspaceStore.findById(workspaceId).orElseThrow(WorkspaceService::workspaceNotFound);
    }

    public Workspace renameWorkspace(UUID workspaceId, String name) {
        String trimmed = requireText(name, MAX_NAME_LENGTH, "Workspace name");
        if (!workspaceStore.rename(workspaceId, trimmed)) {
            throw workspaceNotFound();
        }
        return getWorkspace(workspaceId);
    }

    public List<WorkspaceMember> getMembers(UUID workspaceId) {
        return workspaceStore.findMembers(workspaceId);
    }

    public WorkspaceMember addMember(UUID workspaceId, String subject, String role) {
        String trimmed = requireText(subject, MAX_SUBJECT_LENGTH, "Member subject");
        WorkspaceMemberRole memberRole = parseRole(role);
        return workspaceStore.addMember(workspaceId, trimmed, memberRole)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Member already exists"));
    }

    @Transactional
    public void removeMember(UUID workspaceId, String subject) {
        boolean lastOwner = workspaceStore.findMembers(workspaceId).stream()
            .anyMatch(m -> m.subject().equals(subject) && m.role() == WorkspaceMemberRole.OWNER)
            && workspaceStore.countOwners(workspaceId) <= 1;
        if (lastOwner) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot remove the last workspace owner");
        }
        if (!workspaceStore.removeMember(workspaceId, subject)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Member not found");
        }
    }

    private static WorkspaceMemberRole parseRole(String role) {
        try {
            return WorkspaceMemberRole.valueOf(role == null ? "" : role.trim());
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Role must be OWNER or MEMBER");
        }
    }

    private static String requireText(String value, int maxLength, String label) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty() || trimmed.length() > maxLength) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                label + " must contain 1-" + maxLength + " characters");
        }
        return trimmed;
    }

    private static ResponseStatusException workspaceNotFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Workspace not found");
    }
}
