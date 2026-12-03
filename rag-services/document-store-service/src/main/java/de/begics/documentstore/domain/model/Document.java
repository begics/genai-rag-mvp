package de.begics.documentstore.domain.model;

import java.time.OffsetDateTime;
import java.util.UUID;

/** Read model of the {@code documents} table owned by rag-service Flyway migrations. */
public record Document(
    UUID id,
    UUID workspaceId,
    String source,
    String documentType,
    OffsetDateTime createdAt
) {
}
