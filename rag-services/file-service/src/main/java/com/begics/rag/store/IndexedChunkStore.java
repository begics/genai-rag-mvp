package com.begics.rag.store;

import com.begics.rag.domain.StorageLimits;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Writes the vector knowledge base (documents and chunks tables) during data preparation.
 * The schema is owned by rag-service Flyway migrations; rag-service only reads it for retrieval.
 */
@Repository
public class IndexedChunkStore {
  private final JdbcTemplate jdbc;

  public IndexedChunkStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public record ChunkToEmbed(long id, String content) {}

  public record EmbeddingUpdate(long chunkId, float[] embedding) {}

  @Transactional
  public String save(UUID workspaceId, String source, List<String> chunks, List<float[]> embeddings,
      String embeddingModel, UUID documentId) {
    if (chunks.size() != embeddings.size()) {
      throw new IllegalArgumentException("Each chunk must have exactly one embedding");
    }
    String owner = ownerOf(workspaceId);
    if (owner != null) {
      lockUser(owner);
    }
    String existingId = jdbc.query("""
        select id::text from documents where workspace_id = ? and source = ? limit 1
        """, rs -> rs.next() ? rs.getString(1) : null, workspaceId, source);
    String id = existingId != null ? existingId
        : documentId == null ? UUID.randomUUID().toString() : documentId.toString();
    jdbc.update("""
        insert into documents(id, source, workspace_id, document_type) values (?::uuid, ?, ?, ?)
        on conflict (id) do update set source = excluded.source, workspace_id = excluded.workspace_id,
                                        document_type = excluded.document_type
        """, id, source, workspaceId, documentType(source));
    jdbc.update("delete from chunks where document_id = ?::uuid", id);
    List<Object[]> chunkRows = new ArrayList<>(chunks.size());
    for (int i = 0; i < chunks.size(); i++) {
      chunkRows.add(new Object[] {id, i, chunks.get(i), vector(embeddings.get(i)), embeddingModel});
    }
    jdbc.batchUpdate("""
        insert into chunks(document_id, chunk_no, content, embedding, embedding_model)
        values (?::uuid, ?, ?, ?::halfvec, ?)
        """, chunkRows);
    jdbc.update("""
        update chunks
           set size_bytes = coalesce(pg_column_size(content), 0)
                          + coalesce(pg_column_size(embedding), 0)
                          + coalesce(pg_column_size(search_vector), 0)
         where document_id = ?::uuid
        """, id);
    enforceLimit(owner, "This operation");
    return id;
  }

  public List<ChunkToEmbed> findChunksWithStaleEmbeddings(UUID workspaceId, String embeddingModel, int limit) {
    return jdbc.query("""
        select c.id, c.content from chunks c join documents d on d.id = c.document_id
         where d.workspace_id = ? and (c.embedding is null or c.embedding_model is distinct from ?)
         order by c.id
         limit ?
        """, (rs, row) -> new ChunkToEmbed(rs.getLong(1), rs.getString(2)), workspaceId, embeddingModel, limit);
  }

  @Transactional
  public void updateEmbeddings(UUID workspaceId, List<EmbeddingUpdate> updates, String embeddingModel) {
    if (updates.isEmpty()) {
      return;
    }
    String owner = ownerOf(workspaceId);
    if (owner != null) {
      lockUser(owner);
    }
    List<Object[]> batchArgs = new ArrayList<>(updates.size());
    for (EmbeddingUpdate update : updates) {
      batchArgs.add(new Object[] {vector(update.embedding()), embeddingModel, workspaceId, update.chunkId()});
    }
    int[] counts = jdbc.batchUpdate("""
        update chunks c set embedding = ?::halfvec, embedding_model = ?
          from documents d
         where c.document_id = d.id and d.workspace_id = ? and c.id = ?
        """, batchArgs);
    for (int i = 0; i < counts.length; i++) {
      if (counts[i] == 0) {
        throw new IllegalStateException("Expected to update one embedding for chunk " + updates.get(i).chunkId());
      }
    }
    List<Object[]> sizeArgs = new ArrayList<>(updates.size());
    for (EmbeddingUpdate update : updates) {
      sizeArgs.add(new Object[] {update.chunkId()});
    }
    jdbc.batchUpdate("""
        update chunks
           set size_bytes = coalesce(pg_column_size(content), 0)
                          + coalesce(pg_column_size(embedding), 0)
                          + coalesce(pg_column_size(search_vector), 0)
         where id = ?
        """, sizeArgs);
    enforceLimit(owner, "Re-indexing");
  }

  private void enforceLimit(String owner, String operation) {
    if (owner == null) {
      return;
    }
    Long bytes = jdbc.queryForObject("""
        select coalesce(sum(c.size_bytes), 0)
          from chunks c
          join documents d on d.id = c.document_id
          join workspace_members m on m.workspace_id = d.workspace_id and m.role = 'OWNER'
         where m.subject = ?
        """, Long.class, owner);
    long indexedBytes = bytes == null ? 0 : bytes;
    if (indexedBytes > StorageLimits.USER_LIMIT_BYTES) {
      throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
          operation + " would increase indexed data to " + StorageLimits.formatBytes(indexedBytes)
              + ", above your 1 GB limit. Delete indexed files to free space, then try again.");
    }
  }

  private String ownerOf(UUID workspaceId) {
    return jdbc.query("""
        select subject from workspace_members where workspace_id = ? and role = 'OWNER' limit 1
        """, rs -> rs.next() ? rs.getString(1) : null, workspaceId);
  }

  private void lockUser(String subject) {
    jdbc.queryForObject("select pg_advisory_xact_lock(hashtextextended(?, 0))::text", String.class, subject);
  }

  static String documentType(String source) {
    String lower = source == null ? "" : source.toLowerCase(Locale.ROOT);
    if (lower.endsWith(".pdf")) return "pdf";
    if (lower.endsWith(".csv")) return "csv";
    if (lower.endsWith(".md")) return "markdown";
    if (lower.endsWith(".txt")) return "text";
    if (lower.matches(".*\\.(mp3|mp4|ogg|opus|wav|webm|wma|m4a|aac|flac)$")) return "media";
    return "other";
  }

  static String vector(float[] values) {
    StringBuilder result = new StringBuilder("[");
    for (int i = 0; i < values.length; i++) {
      if (i > 0) result.append(',');
      result.append(values[i]);
    }
    return result.append(']').toString();
  }
}
