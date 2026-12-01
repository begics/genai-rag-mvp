package com.begics.rag.store;

import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.domain.StorageLimits;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Repository
public class JdbcDocumentStore implements DocumentStore {
  private static final int RRF_CONSTANT = 60;
  private static final int MAX_FTS_TOKENS = 24;
  private static final Pattern FTS_TOKEN_PATTERN = Pattern.compile("[\\p{L}\\p{N}]+");
  static final UUID LEGACY_WORKSPACE_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private final JdbcTemplate jdbc;
  public JdbcDocumentStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

  @Override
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
    List<Object[]> chunkRows = new java.util.ArrayList<>(chunks.size());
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
    long indexedBytes = owner == null ? 0 : indexedBytesForOwner(owner);
    if (owner != null && indexedBytes > StorageLimits.USER_LIMIT_BYTES) {
      throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
          "This operation would increase indexed data to " + StorageLimits.formatBytes(indexedBytes)
              + ", above your 1 GB limit. Delete indexed files to free space, then try again.");
    }
    return id;
  }

  public String save(
      String source, List<String> chunks, List<float[]> embeddings, String embeddingModel, UUID documentId) {
    return save(LEGACY_WORKSPACE_ID, source, chunks, embeddings, embeddingModel, documentId);
  }

  @Override
  public List<IndexedDocument> listDocuments(UUID workspaceId) {
    return jdbc.query("""
        select d.id::text, d.source, count(c.id)::integer,
               coalesce(sum(c.size_bytes), 0)::bigint
          from documents d left join chunks c on c.document_id = d.id
         where d.workspace_id = ?
         group by d.id, d.source, d.created_at
         order by d.created_at desc, d.source
        """, (rs, row) -> new IndexedDocument(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getLong(4)),
        workspaceId);
  }

  @Override
  public long indexedUsage(String ownerSubject) {
    Long bytes = jdbc.queryForObject("""
        select coalesce(sum(c.size_bytes), 0)
          from chunks c
          join documents d on d.id = c.document_id
          join workspace_members m on m.workspace_id = d.workspace_id and m.role = 'OWNER'
         where m.subject = ?
        """, Long.class, ownerSubject);
    return bytes == null ? 0 : bytes;
  }

  @Override
  public List<IndexedDocument> listIndexedDocumentsForPlanning(UUID workspaceId, int limit) {
    return jdbc.query("""
        select d.id::text, d.source, count(c.id)::integer
          from documents d join chunks c on c.document_id = d.id
         where d.workspace_id = ?
         group by d.id, d.source, d.created_at
         order by d.created_at desc, d.source
         limit ?
        """, (rs, row) -> new IndexedDocument(rs.getString(1), rs.getString(2), rs.getInt(3), 0L),
        workspaceId, limit);
  }

  @Override
  public java.util.Optional<SourceChunk> sourceChunk(UUID workspaceId, UUID documentId, int chunkNumber) {
    return jdbc.query("""
        select d.source, c.content
         from documents d join chunks c on c.document_id = d.id
        where d.id = ? and d.workspace_id = ? and c.chunk_no = ?
        """, rs -> rs.next()
        ? java.util.Optional.of(new SourceChunk(rs.getString(1), rs.getString(2)))
        : java.util.Optional.empty(), documentId, workspaceId, chunkNumber);
  }

  @Override
  @Transactional
  public void deleteBySource(UUID workspaceId, String source) {
    jdbc.update("delete from documents where workspace_id = ? and source = ?", workspaceId, source);
  }

  private String ownerOf(UUID workspaceId) {
    return jdbc.query("""
        select subject from workspace_members where workspace_id = ? and role = 'OWNER' limit 1
        """, rs -> rs.next() ? rs.getString(1) : null, workspaceId);
  }

  private void lockUser(String subject) {
    jdbc.queryForObject("select pg_advisory_xact_lock(hashtextextended(?, 0))::text", String.class, subject);
  }

  private long indexedBytesForOwner(String subject) {
    return indexedUsage(subject);
  }

  @Override
  @Transactional(readOnly = true)
  public List<RetrievedChunk> search(
      UUID workspaceId, String query, float[] embedding, String embeddingModel, int limit) {
    return search(workspaceId, query, embedding, embeddingModel, limit, new DocumentFilter(null, null));
  }

  @Override
  @Transactional(readOnly = true)
  public List<RetrievedChunk> search(
      UUID workspaceId, String query, float[] embedding, String embeddingModel, int limit,
      DocumentFilter filter) {
    StringBuilder filterClause = new StringBuilder();
    List<Object> filterArgs = new ArrayList<>(2);
    if (filter != null && filter.documentType() != null && !filter.documentType().isBlank()) {
      filterClause.append(" and d.document_type = ?");
      filterArgs.add(filter.documentType().toLowerCase(Locale.ROOT));
    }
    if (filter != null && filter.source() != null && !filter.source().isBlank()) {
      filterClause.append(" and d.source = ?");
      filterArgs.add(filter.source());
    }

    String sql = """
        with params as (
          select ?::halfvec as qvec,
                 to_tsquery('simple', nullif(?::text, '')) as tsq
        ),
        vector_matches as (
          select c.id as chunk_id,
                 row_number() over (order by c.embedding <=> p.qvec) as rnk
            from chunks c
            join documents d on d.id = c.document_id
            cross join params p
           where c.embedding is not null
             and c.embedding_model = ?
             and d.workspace_id = ?
        """ + filterClause + """
           order by c.embedding <=> p.qvec
           limit ?
        ),
        text_matches as (
          select c.id as chunk_id,
                 row_number() over (
                   order by ts_rank_cd(c.search_vector, p.tsq) desc, c.id
                 ) as rnk
            from chunks c
            join documents d on d.id = c.document_id
            cross join params p
           where p.tsq is not null
             and c.search_vector @@ p.tsq
             and d.workspace_id = ?
        """ + filterClause + """
           order by ts_rank_cd(c.search_vector, p.tsq) desc, c.id
           limit ?
        ),
        fused as (
          select chunk_id, sum(rrf) as score
            from (
              select chunk_id, 1.0 / (%d + rnk) as rrf from vector_matches
              union all
              select chunk_id, 1.0 / (%d + rnk) as rrf from text_matches
            ) combined
           group by chunk_id
           order by score desc
           limit ?
        )
        select d.id::text as doc_id, d.source, c.chunk_no, c.content, f.score
          from fused f
          join chunks c on c.id = f.chunk_id
          join documents d on d.id = c.document_id
         order by f.score desc
        """.formatted(RRF_CONSTANT, RRF_CONSTANT);

    List<Object> args = new ArrayList<>(7 + filterArgs.size() * 2);
    args.add(vector(embedding));
    args.add(buildOrTsQuery(query));
    args.add(embeddingModel);
    args.add(workspaceId);
    args.addAll(filterArgs);
    args.add(limit);
    args.add(workspaceId);
    args.addAll(filterArgs);
    args.add(limit);
    args.add(limit);

    return jdbc.execute((ConnectionCallback<List<RetrievedChunk>>) con -> {
      boolean manageTx = con.getAutoCommit();
      boolean previousReadOnly = con.isReadOnly();
      if (manageTx) {
        con.setAutoCommit(false);
        con.setReadOnly(true);
      }
      try {
        try (Statement stmt = con.createStatement()) {
          stmt.execute("set local hnsw.iterative_scan = relaxed_order");
        }
        List<RetrievedChunk> results = new ArrayList<>();
        try (PreparedStatement ps = con.prepareStatement(sql)) {
          for (int i = 0; i < args.size(); i++) {
            ps.setObject(i + 1, args.get(i));
          }
          try (ResultSet rs = ps.executeQuery()) {
            int row = 0;
            while (rs.next()) {
              results.add(mapChunk(rs, row++));
            }
          }
        }
        if (manageTx) {
          con.commit();
        }
        return results;
      } catch (Throwable ex) {
        if (manageTx) {
          try {
            con.rollback();
          } catch (SQLException suppressed) {
            ex.addSuppressed(suppressed);
          }
        }
        if (ex instanceof SQLException sqlEx) {
          throw sqlEx;
        }
        if (ex instanceof RuntimeException runtimeEx) {
          throw runtimeEx;
        }
        throw new SQLException("Hybrid search failed", ex);
      } finally {
        if (manageTx) {
          try {
            con.setReadOnly(previousReadOnly);
          } catch (SQLException ignored) {
          }
          try {
            con.setAutoCommit(true);
          } catch (SQLException ignored) {
          }
        }
      }
    });
  }

  static String buildOrTsQuery(String query) {
    if (query == null || query.isBlank()) {
      return "";
    }
    Set<String> tokens = new LinkedHashSet<>();
    Matcher matcher = FTS_TOKEN_PATTERN.matcher(query.toLowerCase(Locale.ROOT));
    while (matcher.find() && tokens.size() < MAX_FTS_TOKENS) {
      String token = matcher.group();
      if (token.length() > 1 || Character.isDigit(token.charAt(0))) {
        tokens.add(token);
      }
    }
    return String.join(" | ", tokens);
  }

  public List<RetrievedChunk> search(String query, float[] embedding, String embeddingModel, int limit) {
    return search(LEGACY_WORKSPACE_ID, query, embedding, embeddingModel, limit);
  }

  @Override
  public List<ChunkToEmbed> findChunksWithStaleEmbeddings(
      UUID workspaceId, String embeddingModel, int limit) {
    return jdbc.query("""
        select c.id, c.content from chunks c join documents d on d.id = c.document_id
         where d.workspace_id = ? and (c.embedding is null or c.embedding_model is distinct from ?)
         order by c.id
         limit ?
        """, (rs, row) -> new ChunkToEmbed(rs.getLong(1), rs.getString(2)), workspaceId, embeddingModel, limit);
  }

  public List<ChunkToEmbed> findChunksWithStaleEmbeddings(String embeddingModel, int limit) {
    return findChunksWithStaleEmbeddings(LEGACY_WORKSPACE_ID, embeddingModel, limit);
  }

  @Override
  @Transactional
  public void updateEmbedding(UUID workspaceId, long chunkId, float[] embedding, String embeddingModel) {
    updateEmbeddings(workspaceId, List.of(new EmbeddingUpdate(chunkId, embedding)), embeddingModel);
  }

  @Override
  @Transactional
  public void updateEmbeddings(UUID workspaceId, List<EmbeddingUpdate> updates, String embeddingModel) {
    if (updates.isEmpty()) {
      return;
    }
    String owner = ownerOf(workspaceId);
    if (owner != null) {
      lockUser(owner);
    }
    List<Object[]> batchArgs = new java.util.ArrayList<>(updates.size());
    for (EmbeddingUpdate update : updates) {
      batchArgs.add(new Object[] {
          vector(update.embedding()), embeddingModel, workspaceId, update.chunkId()});
    }
    int[] counts = jdbc.batchUpdate("""
        update chunks c set embedding = ?::halfvec, embedding_model = ?
          from documents d
         where c.document_id = d.id and d.workspace_id = ? and c.id = ?
        """, batchArgs);
    for (int i = 0; i < counts.length; i++) {
      if (counts[i] == 0) {
        throw new IllegalStateException(
            "Expected to update one embedding for chunk " + updates.get(i).chunkId());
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
    long indexedBytes = owner == null ? 0 : indexedBytesForOwner(owner);
    if (owner != null && indexedBytes > StorageLimits.USER_LIMIT_BYTES) {
      throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
          "Re-indexing would increase indexed data to " + StorageLimits.formatBytes(indexedBytes)
              + ", above your 1 GB limit. Delete indexed files to free space, then try again.");
    }
  }

  public void updateEmbedding(long chunkId, float[] embedding, String embeddingModel) {
    updateEmbedding(LEGACY_WORKSPACE_ID, chunkId, embedding, embeddingModel);
  }

  private static String documentType(String source) {
    String lower = source == null ? "" : source.toLowerCase(java.util.Locale.ROOT);
    if (lower.endsWith(".pdf")) return "pdf";
    if (lower.endsWith(".csv")) return "csv";
    if (lower.endsWith(".md")) return "markdown";
    if (lower.endsWith(".txt")) return "text";
    if (lower.matches(".*\\.(mp3|mp4|ogg|opus|wav|webm|wma|m4a|aac|flac)$")) return "media";
    return "other";
  }

  private RetrievedChunk mapChunk(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
    return new RetrievedChunk(rs.getString(1), rs.getString(2),
        rs.getInt(3), rs.getString(4), rs.getDouble(5));
  }

  private static String vector(float[] values) {
    StringBuilder result = new StringBuilder("[");
    for (int i = 0; i < values.length; i++) {
      if (i > 0) result.append(',');
      result.append(values[i]);
    }
    return result.append(']').toString();
  }
}
