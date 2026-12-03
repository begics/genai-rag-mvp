package de.begics.documentstore.domain.repository;

import de.begics.documentstore.domain.model.Document;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class DocumentStore {
    private static final String COLUMNS = "id, workspace_id, source, document_type, created_at";
    private static final RowMapper<Document> ROW_MAPPER = (rs, rowNum) -> new Document(
        rs.getObject("id", UUID.class),
        rs.getObject("workspace_id", UUID.class),
        rs.getString("source"),
        rs.getString("document_type"),
        rs.getObject("created_at", OffsetDateTime.class)
    );

    private final JdbcTemplate jdbcTemplate;

    public DocumentStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<Document> findByIdAndWorkspaceId(UUID id, UUID workspaceId) {
        return jdbcTemplate.query(
            "select " + COLUMNS + " from documents where id = ? and workspace_id = ?",
            ROW_MAPPER, id, workspaceId).stream().findFirst();
    }

    public List<Document> findByWorkspaceId(UUID workspaceId) {
        return jdbcTemplate.query(
            "select " + COLUMNS + " from documents where workspace_id = ? order by created_at desc",
            ROW_MAPPER, workspaceId);
    }

    /** Deletes the document; its chunks are removed by the {@code on delete cascade} foreign key. */
    public boolean delete(UUID id, UUID workspaceId) {
        return jdbcTemplate.update("delete from documents where id = ? and workspace_id = ?", id, workspaceId) > 0;
    }
}
