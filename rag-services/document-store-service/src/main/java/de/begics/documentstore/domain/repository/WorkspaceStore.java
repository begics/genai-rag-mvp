package de.begics.documentstore.domain.repository;

import de.begics.documentstore.domain.model.Workspace;
import de.begics.documentstore.domain.model.WorkspaceMember;
import de.begics.documentstore.domain.model.WorkspaceMemberRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class WorkspaceStore {
    private static final Logger logger = LoggerFactory.getLogger(WorkspaceStore.class);

    private final JdbcTemplate jdbcTemplate;
    private final RowMapper<Workspace> workspaceRowMapper;
    private final RowMapper<WorkspaceMember> memberRowMapper;

    public WorkspaceStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.workspaceRowMapper = (rs, rowNum) -> new Workspace(
            UUID.fromString(rs.getString("id")),
            rs.getString("name"),
            rs.getObject("created_at", OffsetDateTime.class)
        );
        this.memberRowMapper = (rs, rowNum) -> new WorkspaceMember(
            UUID.fromString(rs.getString("workspace_id")),
            rs.getString("subject"),
            WorkspaceMemberRole.valueOf(rs.getString("role")),
            rs.getObject("created_at", OffsetDateTime.class)
        );
    }

    public Optional<Workspace> findById(UUID id) {
        String sql = "SELECT id, name, created_at FROM workspaces WHERE id = ?";
        List<Workspace> results = jdbcTemplate.query(sql, workspaceRowMapper, id.toString());
        return results.isEmpty() ? Optional.empty() : Optional.of(results.get(0));
    }

    public List<Workspace> findAll() {
        String sql = "SELECT id, name, created_at FROM workspaces ORDER BY created_at DESC";
        return jdbcTemplate.query(sql, workspaceRowMapper);
    }

    public Workspace create(Workspace workspace) {
        String sql = "INSERT INTO workspaces (id, name, created_at) VALUES (?, ?, ?)";
        jdbcTemplate.update(sql, workspace.id().toString(), workspace.name(), workspace.createdAt());
        logger.info("Created workspace {}", workspace.id());
        return workspace;
    }

    public Workspace update(Workspace workspace) {
        String sql = "UPDATE workspaces SET name = ? WHERE id = ?";
        int rowsAffected = jdbcTemplate.update(sql, workspace.name(), workspace.id().toString());
        if (rowsAffected == 0) {
            throw new IllegalArgumentException("Workspace not found: " + workspace.id());
        }
        logger.info("Updated workspace {}", workspace.id());
        return workspace;
    }

    public Optional<WorkspaceMember> findMember(UUID workspaceId, String subject) {
        String sql = "SELECT workspace_id, subject, role, created_at FROM workspace_members WHERE workspace_id = ? AND subject = ?";
        List<WorkspaceMember> results = jdbcTemplate.query(sql, memberRowMapper, workspaceId.toString(), subject);
        return results.isEmpty() ? Optional.empty() : Optional.of(results.get(0));
    }

    public List<WorkspaceMember> findMembers(UUID workspaceId) {
        String sql = "SELECT workspace_id, subject, role, created_at FROM workspace_members WHERE workspace_id = ? ORDER BY created_at";
        return jdbcTemplate.query(sql, memberRowMapper, workspaceId.toString());
    }

    public WorkspaceMember addMember(UUID workspaceId, String subject, WorkspaceMemberRole role) {
        String sql = "INSERT INTO workspace_members (workspace_id, subject, role, created_at) VALUES (?, ?, ?, ?)";
        WorkspaceMember member = new WorkspaceMember(workspaceId, subject, role, OffsetDateTime.now());
        jdbcTemplate.update(sql, workspaceId.toString(), subject, role.name(), member.createdAt());
        logger.info("Added member {} to workspace {}", subject, workspaceId);
        return member;
    }

    public void removeMember(UUID workspaceId, String subject) {
        String sql = "DELETE FROM workspace_members WHERE workspace_id = ? AND subject = ?";
        int rowsAffected = jdbcTemplate.update(sql, workspaceId.toString(), subject);
        if (rowsAffected == 0) {
            throw new IllegalArgumentException("Member not found in workspace");
        }
        logger.info("Removed member {} from workspace {}", subject, workspaceId);
    }

}
