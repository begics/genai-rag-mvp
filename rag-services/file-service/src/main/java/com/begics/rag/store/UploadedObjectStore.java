package com.begics.rag.store;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class UploadedObjectStore {
  private final JdbcTemplate jdbc;

  public UploadedObjectStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public void record(String key, UUID workspaceId, String uploadedBy) {
    jdbc.update("""
        insert into uploaded_objects(object_key, workspace_id, uploaded_by)
        values (?, ?, ?)
        """, key, workspaceId, uploadedBy);
  }

  public boolean record(
      String key, UUID workspaceId, String uploadedBy, String idempotencyKeyHash, String fingerprint) {
    return jdbc.update("""
        insert into uploaded_objects(
          object_key, workspace_id, uploaded_by, idempotency_key_hash, request_fingerprint)
        values (?, ?, ?, ?, ?)
        on conflict (workspace_id, uploaded_by, idempotency_key_hash)
          where idempotency_key_hash is not null do nothing
        """, key, workspaceId, uploadedBy, idempotencyKeyHash, fingerprint) == 1;
  }

  public java.util.Optional<IdempotentUpload> findIdempotent(
      UUID workspaceId, String uploadedBy, String idempotencyKeyHash) {
    return jdbc.query("""
        select object_key, request_fingerprint from uploaded_objects
         where workspace_id = ? and uploaded_by = ? and idempotency_key_hash = ?
        """, (rs, row) -> new IdempotentUpload(
            rs.getString("object_key"), rs.getString("request_fingerprint")),
        workspaceId, uploadedBy, idempotencyKeyHash).stream().findFirst();
  }

  public record IdempotentUpload(String key, String fingerprint) {}
}
