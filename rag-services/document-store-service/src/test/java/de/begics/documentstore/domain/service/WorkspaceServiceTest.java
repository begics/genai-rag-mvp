package de.begics.documentstore.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.begics.documentstore.domain.model.WorkspaceMember;
import de.begics.documentstore.domain.model.WorkspaceMemberRole;
import de.begics.documentstore.domain.repository.WorkspaceStore;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.server.ResponseStatusException;

class WorkspaceServiceTest {
    private final WorkspaceStore store = mock(WorkspaceStore.class);
    private final WorkspaceService service = new WorkspaceService(store);
    private final UUID workspaceId = UUID.randomUUID();

    @Test
    void rejectsBlankAndOversizedNames() {
        assertStatus(() -> service.renameWorkspace(workspaceId, " "), HttpStatus.BAD_REQUEST);
        assertStatus(() -> service.renameWorkspace(workspaceId, "x".repeat(WorkspaceService.MAX_NAME_LENGTH + 1)),
            HttpStatus.BAD_REQUEST);
        verify(store, never()).rename(any(), anyString());
    }

    @Test
    void rejectsUnknownRoles() {
        assertStatus(() -> service.addMember(workspaceId, "alice", "ADMIN"), HttpStatus.BAD_REQUEST);
        assertStatus(() -> service.addMember(workspaceId, "alice", null), HttpStatus.BAD_REQUEST);
    }

    @Test
    void reportsDuplicateMembersAsConflict() {
        when(store.addMember(workspaceId, "alice", WorkspaceMemberRole.MEMBER)).thenReturn(Optional.empty());

        assertStatus(() -> service.addMember(workspaceId, " alice ", "MEMBER"), HttpStatus.CONFLICT);
    }

    @Test
    void addsTrimmedMember() {
        WorkspaceMember member = member("alice", WorkspaceMemberRole.MEMBER);
        when(store.addMember(workspaceId, "alice", WorkspaceMemberRole.MEMBER)).thenReturn(Optional.of(member));

        assertThat(service.addMember(workspaceId, " alice ", "MEMBER")).isEqualTo(member);
    }

    @Test
    void refusesToRemoveTheLastOwner() {
        when(store.findMembers(workspaceId)).thenReturn(List.of(member("owner", WorkspaceMemberRole.OWNER)));
        when(store.countOwners(workspaceId)).thenReturn(1);

        assertStatus(() -> service.removeMember(workspaceId, "owner"), HttpStatus.CONFLICT);
        verify(store, never()).removeMember(any(), anyString());
    }

    @Test
    void removesAnOwnerWhenAnotherOwnerRemains() {
        when(store.findMembers(workspaceId)).thenReturn(List.of(
            member("owner", WorkspaceMemberRole.OWNER), member("second", WorkspaceMemberRole.OWNER)));
        when(store.countOwners(workspaceId)).thenReturn(2);
        when(store.removeMember(workspaceId, "owner")).thenReturn(true);

        service.removeMember(workspaceId, "owner");

        verify(store).removeMember(workspaceId, "owner");
    }

    @Test
    void reportsRemovingAnUnknownMemberAsNotFound() {
        when(store.findMembers(workspaceId)).thenReturn(List.of());
        when(store.removeMember(workspaceId, "ghost")).thenReturn(false);

        assertStatus(() -> service.removeMember(workspaceId, "ghost"), HttpStatus.NOT_FOUND);
    }

    private WorkspaceMember member(String subject, WorkspaceMemberRole role) {
        return new WorkspaceMember(workspaceId, subject, role, OffsetDateTime.now());
    }

    private static void assertStatus(Runnable action, HttpStatusCode expected) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ResponseStatusException.class,
            e -> assertThat(e.getStatusCode()).isEqualTo(expected));
    }
}
