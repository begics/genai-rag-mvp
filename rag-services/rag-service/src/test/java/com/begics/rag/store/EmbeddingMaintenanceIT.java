package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.service.WorkspaceAccessService;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import com.begics.rag.testsupport.StoreTestData;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** Re-embedding after a model change, and migration of chunks written by older schema versions. */
class EmbeddingMaintenanceIT {
  private static final int INITIAL_VECTOR_DIMENSIONS = 768;
  private static final int VECTOR_DIMENSIONS = 3_584;
  private static final UUID LEGACY = WorkspaceAccessService.LEGACY_WORKSPACE_ID;

  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();

  private DataSource dataSource;
  private JdbcDocumentStore store;
  private IndexedChunkStore writer;

  @BeforeEach
  void migrateAndCreateStore() {
    dataSource = MigratedDatabase.reset(POSTGRES, VECTOR_DIMENSIONS);
    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    store = new JdbcDocumentStore(jdbc);
    writer = new IndexedChunkStore(jdbc);
  }

  @Test
  void isolatesRetrievalAndReembeddingBetweenWorkspaces() {
    UUID firstWorkspace = UUID.randomUUID();
    UUID secondWorkspace = UUID.randomUUID();
    JdbcTemplate jdbc = jdbc();
    jdbc.update("insert into workspaces(id, name) values (?, ?)", firstWorkspace, "First");
    jdbc.update("insert into workspaces(id, name) values (?, ?)", secondWorkspace, "Second");
    writer.save(firstWorkspace, "private.txt", List.of("private workspace token"),
        List.of(vector(1, 0)), "test-model", null);
    String secondDocumentId = writer.save(secondWorkspace, "other.txt", List.of("other workspace token"),
        List.of(vector(0, 1)), "old-model", null);

    assertThat(store.search(firstWorkspace, "other workspace token", vector(0, 1), "test-model", 5))
        .extracting(RetrievedChunk::source)
        .doesNotContain("other.txt");
    List<IndexedChunkStore.ChunkToEmbed> stale = writer.findChunksWithStaleEmbeddings(firstWorkspace, "new-model", 10);
    assertThat(stale).extracting(IndexedChunkStore.ChunkToEmbed::content)
        .containsExactly("private workspace token");
    writer.updateEmbeddings(firstWorkspace,
        List.of(new IndexedChunkStore.EmbeddingUpdate(stale.getFirst().id(), vector(1, 0))), "new-model");
    assertThat(jdbc.queryForObject("""
        select embedding_model from chunks c join documents d on d.id = c.document_id
         where d.id = ?::uuid
        """, String.class, secondDocumentId)).isEqualTo("old-model");
  }

  @Test
  void updatesEmbeddingsInOneBatchAndRejectsChunksOutsideTheWorkspace() {
    save("batch.txt", List.of("first chunk", "second chunk"),
        List.of(vector(0, 1), vector(0, 1)), "old-model", null);
    List<IndexedChunkStore.ChunkToEmbed> pending = writer.findChunksWithStaleEmbeddings(LEGACY, "new-model", 100);
    assertThat(pending).hasSize(2);

    writer.updateEmbeddings(LEGACY, List.of(
        new IndexedChunkStore.EmbeddingUpdate(pending.get(0).id(), vector(1, 0)),
        new IndexedChunkStore.EmbeddingUpdate(pending.get(1).id(), vector(1, 0))), "new-model");

    assertThat(writer.findChunksWithStaleEmbeddings(LEGACY, "new-model", 100)).isEmpty();

    UUID otherWorkspace = UUID.randomUUID();
    new JdbcTemplate(dataSource).update(
        "insert into workspaces(id, name) values (?, ?)", otherWorkspace, "Other");
    assertThatThrownBy(() -> writer.updateEmbeddings(otherWorkspace, List.of(
        new IndexedChunkStore.EmbeddingUpdate(pending.getFirst().id(), vector(0, 1))), "other-model"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(Long.toString(pending.getFirst().id()));
  }

  @Test
  void selectsAndUpdatesChunksWithMissingEmbeddings() {
    String documentId = save("manual.txt", List.of("needs embedding"), List.of(vector(0, 1)), "old-model", null);
    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    List<IndexedChunkStore.ChunkToEmbed> pending = writer.findChunksWithStaleEmbeddings(LEGACY, "new-model", 100);

    assertThat(pending).hasSize(1);
    assertThat(pending.getFirst().content()).isEqualTo("needs embedding");
    assertThat(search("no lexical match", vector(1, 0), "new-model", 1)).isEmpty();
    assertThat(new JdbcTemplate(dataSource).queryForObject(
        "select embedding_model from chunks where document_id = ?::uuid", String.class, documentId))
        .isEqualTo("old-model");
    writer.updateEmbeddings(LEGACY,
        List.of(new IndexedChunkStore.EmbeddingUpdate(pending.getFirst().id(), vector(1, 0))), "new-model");

    assertThat(writer.findChunksWithStaleEmbeddings(LEGACY, "new-model", 100)).isEmpty();
    assertThat(search("no lexical match", vector(1, 0), "new-model", 1))
        .extracting(RetrievedChunk::content)
        .containsExactly("needs embedding");
  }

  @Test
  void migratesExistingChunksWithoutRetainingLegacyVectors() {
    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    jdbc.execute("drop schema public cascade");
    jdbc.execute("create schema public");
    Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration")
        .target(MigrationVersion.fromVersion("2"))
        .placeholders(Map.of("embeddingDimensions", "768", "targetEmbeddingDimensions", "768"))
        .load()
        .migrate();
    String documentId = "8f04f78a-bc4b-4ac4-86b4-7e314d0b1bd1";
    jdbc.update("insert into documents(id, source) values (?::uuid, ?)", documentId, "preserved.txt");
    jdbc.update("insert into chunks(document_id, chunk_no, content, embedding) "
        + "values (?::uuid, 0, ?, ?::vector)", documentId, "existing searchable content",
        legacyVector(1, 0));
    Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration")
        .placeholders(Map.of("embeddingDimensions", "768", "targetEmbeddingDimensions", "768"))
        .load()
        .migrate();
    store = new JdbcDocumentStore(jdbc);

    Integer indexedDimensions = jdbc.queryForObject(
        "select vector_dims(embedding::vector) from chunks where document_id = ?::uuid",
        Integer.class, documentId);
    Boolean legacyColumnExists = jdbc.queryForObject(
        "select exists (select 1 from information_schema.columns "
            + "where table_schema = 'public' and table_name = 'chunks' "
            + "and column_name = 'embedding_legacy')",
        Boolean.class);
    String currentType = jdbc.queryForObject(
        "select format_type(a.atttypid, a.atttypmod) from pg_attribute a "
            + "join pg_class c on c.oid = a.attrelid "
            + "where c.relname = 'chunks' and a.attname = 'embedding'",
        String.class);
    List<RetrievedChunk> results = search("existing searchable content", vector(1, 0), "test-model", 5);

    assertThat(legacyColumnExists).isFalse();
    assertThat(indexedDimensions).isNull();
    assertThat(currentType).isEqualTo("halfvec(768)");
    assertThat(results).extracting(RetrievedChunk::content)
        .containsExactly("existing searchable content");
  }

  private String save(String source, List<String> chunks, List<float[]> embeddings, String model,
      UUID documentId) {
    return writer.save(LEGACY, source, chunks, embeddings, model, documentId);
  }

  private List<RetrievedChunk> search(String query, float[] embedding, String model, int limit) {
    return store.search(LEGACY, query, embedding, model, limit);
  }

  private JdbcTemplate jdbc() {
    return new JdbcTemplate(dataSource);
  }

  private static float[] vector(float first, float second) {
    return StoreTestData.vector(VECTOR_DIMENSIONS, first, second);
  }

  private static String legacyVector(float first, float second) {
    float[] values = StoreTestData.vector(INITIAL_VECTOR_DIMENSIONS, first, second);
    StringBuilder result = new StringBuilder("[");
    for (int i = 0; i < values.length; i++) {
      if (i > 0) result.append(',');
      result.append(values[i]);
    }
    return result.append(']').toString();
  }
}
