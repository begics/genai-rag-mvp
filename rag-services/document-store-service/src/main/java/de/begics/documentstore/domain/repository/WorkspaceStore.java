package de.begics.documentstore.domain.repository;

import de.begics.documentstore.domain.model.Workspace;
import de.begics.documentstore.domain.model.WorkspaceMember;
import de.begics.documentstore.domain.model.WorkspaceMemberRole;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class WorkspaceStore {
    private static final RowMapper<Workspace> WORKSPACE_MAPPER = (rs, rowNum) -> new Workspace(
        rs.getObject("id", UUID.class),
        rs.getString("name"),
        rs.getObject("created_at", OffsetDateTime.class)
    );
    private static final RowMapper<WorkspaceMember> MEMBER_MAPPER = (rs, rowNum) -> new WorkspaceMember(
        rs.getObject("workspace_id", UUID.class),
        rs.getString("subject"),
        WorkspaceMemberRole.valueOf(rs.getString("role")),
        rs.getObject("created_at", OffsetDateTime.class)
    );

    private final JdbcTemplate jdbcTemplate;

    public WorkspaceStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<Workspace> findById(UUID id) {
        return jdbcTemplate.query("select id, name, created_at from workspaces where id = ?",
            WORKSPACE_MAPPER, id).stream().findFirst();
    }

    public boolean rename(UUID id, String name) {
        return jdbcTemplate.update("update workspaces set name = ? where id = ?", name, id) > 0;
    }

    public List<WorkspaceMember> findMembers(UUID workspaceId) {
        return jdbcTemplate.query("""
            select workspace_id, subject, role, created_at from workspace_members
             where workspace_id = ? order by created_at, subject
            """, MEMBER_MAPPER, workspaceId);
    }

    public Optional<WorkspaceMember> addMember(UUID workspaceId, String subject, WorkspaceMemberRole role) {
        return jdbcTemplate.query("""
            insert into workspace_members (workspace_id, subject, role) values (?, ?, ?)
            on conflict (workspace_id, subject) do nothing
            returning workspace_id, subject, role, created_at
            """, MEMBER_MAPPER, workspaceId, subject, role.name()).stream().findFirst();
    }

    public boolean removeMember(UUID workspaceId, String subject) {
        return jdbcTemplate.update("delete from workspace_members where workspace_id = ? and subject = ?",
            workspaceId, subject) > 0;
    }

    public int countOwners(UUID workspaceId) {
        Integer owners = jdbcTemplate.queryForObject(
            "select count(*) from workspace_members where workspace_id = ? and role = 'OWNER'",
            Integer.class, workspaceId);
        return owners == null ? 0 : owners;
    }
}
