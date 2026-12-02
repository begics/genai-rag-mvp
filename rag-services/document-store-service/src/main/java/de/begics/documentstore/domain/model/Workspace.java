package de.begics.documentstore.domain.model;

import java.time.OffsetDateTime;
import java.util.UUID;

public record Workspace(
    UUID id,
    String name,
    OffsetDateTime createdAt
) {
}
