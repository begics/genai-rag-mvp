package com.begics.rag.store;

import com.begics.rag.domain.RetrievedChunk;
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

@Repository
public class JdbcDocumentStore implements DocumentStore {
  private static final int RRF_CONSTANT = 60;
  /** pgvector's default of 40 missed about 30 % of exact neighbours for off-topic questions; 200 missed none. */
  static final int HNSW_EF_SEARCH = 200;
  private static final int MAX_FTS_TOKENS = 24;
  private static final Pattern FTS_TOKEN_PATTERN = Pattern.compile("[\\p{L}\\p{N}]+");
  private final JdbcTemplate jdbc;
  public JdbcDocumentStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

  @Override
  public List<IndexedDocument> listDocuments(UUID workspaceId) {
    return jdbc.query("""
        select d.id::text, d.source, count(c.id)::integer,
               coalesce(sum(c.size_bytes), 0)::bigint, d.replaced_by::text
          from documents d left join chunks c on c.document_id = d.id
         where d.workspace_id = ?
         group by d.id, d.source, d.created_at, d.replaced_by
         order by d.created_at desc, d.source
        """, (rs, row) -> new IndexedDocument(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getLong(4),
            rs.getString(5)),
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
         where d.workspace_id = ? and d.replaced_by is null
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
  public void markReplaced(UUID workspaceId, UUID documentId, UUID replacementId) {
    if (documentId.equals(replacementId)) {
      throw new IllegalArgumentException("A document cannot replace itself");
    }
    if (replacementId != null) {
      // Locks the replacement, so it cannot be marked replaced while it becomes another document's replacement.
      List<String> replacement = jdbc.query(
          "select coalesce(replaced_by::text, '') from documents where id = ? and workspace_id = ? for update",
          (rs, row) -> rs.getString(1), replacementId, workspaceId);
      if (replacement.isEmpty()) throw new java.util.NoSuchElementException("The newer version was not found");
      if (!replacement.getFirst().isEmpty()) {
        throw new IllegalArgumentException("The newer version is itself replaced; choose the current version");
      }
    }
    int updated = jdbc.update("update documents set replaced_by = ? where id = ? and workspace_id = ?",
        replacementId, documentId, workspaceId);
    if (updated == 0) throw new java.util.NoSuchElementException("The document was not found");
  }

  @Override
  @Transactional
  public void deleteBySource(UUID workspaceId, String source) {
    jdbc.update("delete from documents where workspace_id = ? and source = ?", workspaceId, source);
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
    if (filter == null || !filter.includeReplaced()) filterClause.append(" and d.replaced_by is null");
    List<Object> filterArgs = new ArrayList<>(2);
    if (filter != null && filter.documentType() != null && !filter.documentType().isBlank()) {
      filterClause.append(" and d.document_type = ?");
      filterArgs.add(filter.documentType().toLowerCase(Locale.ROOT));
    }
    if (filter != null && filter.source() != null && !filter.source().isBlank()) {
      filterClause.append(" and (d.source = ? or d.source_name = ?)");
      filterArgs.add(filter.source());
      filterArgs.add(filter.source());
    }
    if (filter != null && !filter.sources().isEmpty()) {
      filterClause.append(" and (d.source = any(?) or d.source_name = any(?))");
      filterArgs.add(filter.sources().toArray(String[]::new));
      filterArgs.add(filter.sources().toArray(String[]::new));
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
        select d.id::text as doc_id, d.source, c.chunk_no, c.content, f.score, c.page_number,
               c.search_content, d.replaced_by is not null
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
          stmt.execute("set local hnsw.ef_search = " + HNSW_EF_SEARCH);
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

  @Override
  @Transactional(readOnly = true)
  public java.util.Map<String, String> neighbours(UUID workspaceId, List<RetrievedChunk> passages, int radius) {
    if (passages.isEmpty() || radius <= 0) return java.util.Map.of();
    UUID[] documents = passages.stream().map(passage -> UUID.fromString(passage.documentId())).toArray(UUID[]::new);
    Integer[] chunks = passages.stream().map(RetrievedChunk::chunk).toArray(Integer[]::new);
    java.util.Map<String, String> result = new java.util.LinkedHashMap<>();
    jdbc.query(con -> {
      var ps = con.prepareStatement("""
          select c.document_id::text, c.chunk_no, c.content
            from chunks c
            join documents d on d.id = c.document_id
            join unnest(?::uuid[], ?::int[]) as hit(document_id, chunk_no) on hit.document_id = c.document_id
           where d.workspace_id = ?
             and c.chunk_no between hit.chunk_no - ? and hit.chunk_no + ?
             and c.chunk_no <> hit.chunk_no
          """);
      ps.setArray(1, con.createArrayOf("uuid", documents));
      ps.setArray(2, con.createArrayOf("integer", chunks));
      ps.setObject(3, workspaceId);
      ps.setInt(4, radius);
      ps.setInt(5, radius);
      return ps;
    }, rs -> {
      result.putIfAbsent(rs.getString(1) + ":" + rs.getInt(2), rs.getString(3));
    });
    return result;
  }

  private RetrievedChunk mapChunk(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
    return new RetrievedChunk(rs.getString(1), rs.getString(2),
        rs.getInt(3), rs.getString(4), rs.getDouble(5), rs.getObject(6, Integer.class),
        rs.getString(7), "", "", rs.getBoolean(8));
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
