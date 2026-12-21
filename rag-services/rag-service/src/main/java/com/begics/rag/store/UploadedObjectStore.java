package com.begics.rag.store;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class UploadedObjectStore {
  private final JdbcTemplate jdbc;

  public UploadedObjectStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  // The cleanup obligation must survive rollback of the transaction doing the PUT.
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void reserveUploads(List<String> keys) {
    for (String key : keys) {
      jdbc.update("""
          insert into pending_object_deletions(object_key, retry_at)
          values (?, now() + interval '5 minutes')
          """, key);
    }
  }

  public void releaseUnwritten(List<String> keys) {
    for (String key : keys) {
      jdbc.update("delete from pending_object_deletions where object_key=? and attempts=0", key);
    }
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void lockUpload(String key) {
    if (jdbc.queryForList("""
        select object_key from pending_object_deletions
        where object_key=? and attempts=0 for update
        """, String.class, key).isEmpty()) {
      throw new IllegalStateException("Upload reservation lost before writing");
    }
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void finishUpload(String key) {
    if (jdbc.update("delete from pending_object_deletions where object_key=? and attempts=0", key) != 1) {
      throw new IllegalStateException("Missing upload reservation at registration");
    }
  }

  public void record(String key, UUID workspaceId, String uploadedBy) {
    record(key, workspaceId, uploadedBy, (String) null);
  }

  public void record(String key, UUID workspaceId, String uploadedBy, String contentSha256) {
    jdbc.update("""
        insert into uploaded_objects(object_key, workspace_id, uploaded_by, content_sha256)
        values (?, ?, ?, ?)
        """, key, workspaceId, uploadedBy, contentSha256);
  }

  public boolean record(
      String key, UUID workspaceId, String uploadedBy, String idempotencyKeyHash, String fingerprint) {
    return record(key, workspaceId, uploadedBy, idempotencyKeyHash, fingerprint, null);
  }

  public boolean record(String key, UUID workspaceId, String uploadedBy, String idempotencyKeyHash,
      String fingerprint, String contentSha256) {
    return jdbc.update("""
        insert into uploaded_objects(
          object_key, workspace_id, uploaded_by, idempotency_key_hash, request_fingerprint, content_sha256)
        values (?, ?, ?, ?, ?, ?)
        on conflict (workspace_id, uploaded_by, idempotency_key_hash)
          where idempotency_key_hash is not null do nothing
        """, key, workspaceId, uploadedBy, idempotencyKeyHash, fingerprint, contentSha256) == 1;
  }

  /** The oldest object in the workspace with exactly these bytes, if any. */
  public java.util.Optional<String> findByContent(UUID workspaceId, String contentSha256) {
    return jdbc.queryForList("""
        select object_key from uploaded_objects
         where workspace_id = ? and content_sha256 = ?
         order by uploaded_at, object_key limit 1
        """, String.class, workspaceId, contentSha256).stream().findFirst();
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
