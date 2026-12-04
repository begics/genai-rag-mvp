package com.begics.rag.store;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DocumentStatisticsStore {
  private final JdbcTemplate jdbc;

  public DocumentStatisticsStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public Optional<Statistics> find(UUID workspaceId, UUID documentId) {
    return jdbc.query("""
        select extracted_characters, extracted_letters, extracted_words, physical_pages, detected_pictures,
               detected_tables, slide_count
          from documents where workspace_id = ? and id = ?
        """, rs -> rs.next() ? Optional.of(new Statistics(
            rs.getObject(1, Long.class), rs.getObject(2, Long.class), rs.getObject(3, Long.class),
            rs.getObject(4, Integer.class), rs.getObject(5, Integer.class), rs.getObject(6, Integer.class),
            rs.getObject(7, Integer.class)))
            : Optional.empty(), workspaceId, documentId);
  }

  public Map<UUID, Statistics> findAll(UUID workspaceId, Collection<UUID> documentIds) {
    if (documentIds.isEmpty()) {
      return Map.of();
    }
    StringJoiner placeholders = new StringJoiner(", ");
    ArrayList<Object> arguments = new ArrayList<>();
    arguments.add(workspaceId);
    for (UUID id : documentIds) {
      placeholders.add("?");
      arguments.add(id);
    }
    return jdbc.query("""
        select id, extracted_characters, extracted_letters, extracted_words,
               physical_pages, detected_pictures, detected_tables, slide_count
          from documents where workspace_id = ? and id in (
        """ + placeholders + ")", rs -> {
          Map<UUID, Statistics> statistics = new LinkedHashMap<>();
          while (rs.next()) {
            statistics.put(rs.getObject(1, UUID.class), new Statistics(
                rs.getObject(2, Long.class), rs.getObject(3, Long.class), rs.getObject(4, Long.class),
                rs.getObject(5, Integer.class), rs.getObject(6, Integer.class), rs.getObject(7, Integer.class),
                rs.getObject(8, Integer.class)));
          }
          return statistics;
        }, arguments.toArray());
  }

  public record Statistics(Long characters, Long letters, Long words,
                           Integer physicalPages, Integer detectedPictures, Integer detectedTables, Integer slideCount) {
    public Statistics(Long characters, Long letters, Long words) {
      this(characters, letters, words, null, null, null, null);
    }

    public Statistics(Long characters, Long letters, Long words,
        Integer physicalPages, Integer detectedPictures, Integer detectedTables) {
      this(characters, letters, words, physicalPages, detectedPictures, detectedTables, null);
    }
  }
}
