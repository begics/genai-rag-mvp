package de.begics.documentstore.domain.controller;

import com.begics.rag.service.WorkspaceAccessService;
import de.begics.documentstore.domain.model.Workspace;
import de.begics.documentstore.domain.model.WorkspaceMember;
import de.begics.documentstore.domain.service.WorkspaceService;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/workspaces")
public class WorkspaceController {
    private static final int MAX_NAME_LENGTH = 120;

    private final WorkspaceService workspaceService;
    private final WorkspaceAccessService workspaceAccessService;

    public WorkspaceController(WorkspaceService workspaceService, WorkspaceAccessService workspaceAccessService) {
        this.workspaceService = workspaceService;
        this.workspaceAccessService = workspaceAccessService;
    }

    @GetMapping
    public List<WorkspaceAccessService.Workspace> list(Authentication authentication) {
        return workspaceAccessService.list(authentication);
    }

    @PostMapping
    public ResponseEntity<WorkspaceAccessService.Workspace> create(Authentication authentication,
                                                                    @RequestBody WorkspaceRequest request) {
        String name = request == null || request.name() == null ? "" : request.name().trim();
        if (name.isEmpty() || name.length() > MAX_NAME_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Workspace name must contain 1-" + MAX_NAME_LENGTH + " characters");
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(workspaceAccessService.create(authentication, name));
    }

    @GetMapping("/{id}")
    public Workspace get(Authentication authentication, @PathVariable UUID id) {
        return workspaceService.getWorkspace(resolve(authentication, id));
    }

    @PutMapping("/{id}")
    public Workspace rename(Authentication authentication, @PathVariable UUID id,
                            @RequestBody WorkspaceRequest request) {
        return workspaceService.renameWorkspace(resolve(authentication, id), request == null ? null : request.name());
    }

    @GetMapping("/{id}/members")
    public List<WorkspaceMember> members(Authentication authentication, @PathVariable UUID id) {
        return workspaceService.getMembers(resolve(authentication, id));
    }

    @PostMapping("/{id}/members")
    public ResponseEntity<WorkspaceMember> addMember(Authentication authentication, @PathVariable UUID id,
                                                     @RequestBody MemberRequest request) {
        UUID workspaceId = resolve(authentication, id);
        WorkspaceMember member = request == null
            ? workspaceService.addMember(workspaceId, null, null)
            : workspaceService.addMember(workspaceId, request.subject(), request.role());
        return ResponseEntity.status(HttpStatus.CREATED).body(member);
    }

    @DeleteMapping("/{id}/members/{subject}")
    public ResponseEntity<Void> removeMember(Authentication authentication, @PathVariable UUID id,
                                             @PathVariable String subject) {
        workspaceService.removeMember(resolve(authentication, id), subject);
        return ResponseEntity.noContent().build();
    }

    private UUID resolve(Authentication authentication, UUID id) {
        return workspaceAccessService.resolve(authentication, id.toString());
    }

    public record WorkspaceRequest(String name) {}

    public record MemberRequest(String subject, String role) {}
}
