package de.begics.documentstore.domain.controller;

import com.begics.rag.service.WorkspaceAccessService;
import de.begics.documentstore.domain.model.Workspace;
import de.begics.documentstore.domain.model.WorkspaceMember;
import de.begics.documentstore.domain.model.WorkspaceMemberRole;
import de.begics.documentstore.domain.service.WorkspaceService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/workspaces")
public class WorkspaceController {

    private final WorkspaceService workspaceService;
    private final WorkspaceAccessService workspaceAccessService;

    public WorkspaceController(WorkspaceService workspaceService, WorkspaceAccessService workspaceAccessService) {
        this.workspaceService = workspaceService;
        this.workspaceAccessService = workspaceAccessService;
    }

    @GetMapping
    public ResponseEntity<List<com.begics.rag.service.WorkspaceAccessService.Workspace>> getAllWorkspaces(
            Authentication authentication) {
        // Return only workspaces accessible to the authenticated user
        List<com.begics.rag.service.WorkspaceAccessService.Workspace> workspaces = 
            workspaceAccessService.list(authentication);
        return ResponseEntity.ok(workspaces);
    }

    @GetMapping("/{id}")
    public ResponseEntity<Workspace> getWorkspace(
            Authentication authentication,
            @PathVariable UUID id) {
        // Validate access to workspace
        workspaceAccessService.resolve(authentication, id.toString());
        Workspace workspace = workspaceService.getWorkspaceById(id);
        return ResponseEntity.ok(workspace);
    }

    @PostMapping
    public ResponseEntity<Workspace> createWorkspace(
            Authentication authentication,
            @RequestBody CreateWorkspaceRequest request) {
        // Create workspace and add creator as OWNER
        Workspace workspace = workspaceService.createWorkspace(request.name());
        workspaceService.addMemberToWorkspace(workspace.id(), authentication.getName(), WorkspaceMemberRole.OWNER);
        return ResponseEntity.status(HttpStatus.CREATED).body(workspace);
    }

    @PutMapping("/{id}")
    public ResponseEntity<Workspace> updateWorkspace(
            Authentication authentication,
            @PathVariable UUID id,
            @RequestBody UpdateWorkspaceRequest request) {
        // Validate access to workspace
        workspaceAccessService.resolve(authentication, id.toString());
        Workspace workspace = workspaceService.updateWorkspace(id, request.name());
        return ResponseEntity.ok(workspace);
    }

    @GetMapping("/{id}/members")
    public ResponseEntity<List<WorkspaceMember>> getWorkspaceMembers(
            Authentication authentication,
            @PathVariable UUID id) {
        // Validate access to workspace
        workspaceAccessService.resolve(authentication, id.toString());
        List<WorkspaceMember> members = workspaceService.getWorkspaceMembers(id);
        return ResponseEntity.ok(members);
    }

    @PostMapping("/{id}/members")
    public ResponseEntity<WorkspaceMember> addMember(
            Authentication authentication,
            @PathVariable UUID id,
            @RequestBody AddMemberRequest request) {
        // Validate access to workspace
        workspaceAccessService.resolve(authentication, id.toString());
        WorkspaceMember member = workspaceService.addMemberToWorkspace(
            id,
            request.subject(),
            WorkspaceMemberRole.valueOf(request.role())
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(member);
    }

    @DeleteMapping("/{id}/members/{subject}")
    public ResponseEntity<Void> removeMember(
            Authentication authentication,
            @PathVariable UUID id,
            @PathVariable String subject) {
        // Validate access to workspace
        workspaceAccessService.resolve(authentication, id.toString());
        workspaceService.removeMemberFromWorkspace(id, subject);
        return ResponseEntity.noContent().build();
    }

    public record CreateWorkspaceRequest(String name) {}
    public record UpdateWorkspaceRequest(String name) {}
    public record AddMemberRequest(String subject, String role) {}

}
