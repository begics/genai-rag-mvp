package de.begics.documentstore.domain.model;

import java.time.OffsetDateTime;
import java.util.UUID;

public record Document(
    UUID id,
    UUID workspaceId,
    String title,
    String source,
    DocumentStatus status,
    OffsetDateTime createdAt,
    OffsetDateTime updatedAt,
    String createdBy
) {

    public Document withStatus(DocumentStatus newStatus) {
        return new Document(id, workspaceId, title, source, newStatus, createdAt, OffsetDateTime.now(), createdBy);
    }

    public Document withTitle(String newTitle) {
        return new Document(id, workspaceId, newTitle, source, status, createdAt, OffsetDateTime.now(), createdBy);
    }

}
