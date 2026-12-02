package de.begics.documentstore.domain.repository;

import de.begics.documentstore.domain.model.Document;
import de.begics.documentstore.domain.model.DocumentStatus;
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
public class DocumentStore {
    private static final Logger logger = LoggerFactory.getLogger(DocumentStore.class);

    private final JdbcTemplate jdbcTemplate;
    private final RowMapper<Document> rowMapper;

    public DocumentStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.rowMapper = (rs, rowNum) -> new Document(
            UUID.fromString(rs.getString("id")),
            UUID.fromString(rs.getString("workspace_id")),
            rs.getString("title"),
            rs.getString("source"),
            DocumentStatus.valueOf(rs.getString("status")),
            rs.getObject("created_at", OffsetDateTime.class),
            rs.getObject("updated_at", OffsetDateTime.class),
            rs.getString("created_by")
        );
    }

    public Optional<Document> findById(UUID id) {
        String sql = "SELECT id, workspace_id, title, source, status, created_at, updated_at, created_by FROM documents WHERE id = ?";
        List<Document> results = jdbcTemplate.query(sql, rowMapper, id.toString());
        return results.isEmpty() ? Optional.empty() : Optional.of(results.get(0));
    }

    public Optional<Document> findByIdAndWorkspaceId(UUID id, UUID workspaceId) {
        String sql = "SELECT id, workspace_id, title, source, status, created_at, updated_at, created_by FROM documents WHERE id = ? AND workspace_id = ?";
        List<Document> results = jdbcTemplate.query(sql, rowMapper, id.toString(), workspaceId.toString());
        return results.isEmpty() ? Optional.empty() : Optional.of(results.get(0));
    }

    public List<Document> findByWorkspaceId(UUID workspaceId) {
        String sql = "SELECT id, workspace_id, title, source, status, created_at, updated_at, created_by FROM documents WHERE workspace_id = ? ORDER BY created_at DESC";
        return jdbcTemplate.query(sql, rowMapper, workspaceId.toString());
    }

    public Document create(Document document) {
        String sql = "INSERT INTO documents (id, workspace_id, title, source, status, created_at, updated_at, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
        jdbcTemplate.update(sql,
            document.id().toString(),
            document.workspaceId().toString(),
            document.title(),
            document.source(),
            document.status().name(),
            document.createdAt(),
            document.updatedAt(),
            document.createdBy()
        );
        logger.info("Created document {} in workspace {}", document.id(), document.workspaceId());
        return document;
    }

    public Document update(Document document) {
        String sql = "UPDATE documents SET title = ?, status = ?, updated_at = ? WHERE id = ? AND workspace_id = ?";
        int rowsAffected = jdbcTemplate.update(sql,
            document.title(),
            document.status().name(),
            document.updatedAt(),
            document.id().toString(),
            document.workspaceId().toString()
        );
        if (rowsAffected == 0) {
            throw new IllegalArgumentException("Document not found: " + document.id());
        }
        logger.info("Updated document {} in workspace {}", document.id(), document.workspaceId());
        return document;
    }

    public void delete(UUID id, UUID workspaceId) {
        String sql = "DELETE FROM documents WHERE id = ? AND workspace_id = ?";
        int rowsAffected = jdbcTemplate.update(sql, id.toString(), workspaceId.toString());
        if (rowsAffected == 0) {
            throw new IllegalArgumentException("Document not found: " + id);
        }
        logger.info("Deleted document {} from workspace {}", id, workspaceId);
    }

}
