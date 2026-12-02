package de.begics.documentstore.domain.model;

import java.time.OffsetDateTime;
import java.util.UUID;

public record WorkspaceMember(
    UUID workspaceId,
    String subject,
    WorkspaceMemberRole role,
    OffsetDateTime createdAt
) {
}
