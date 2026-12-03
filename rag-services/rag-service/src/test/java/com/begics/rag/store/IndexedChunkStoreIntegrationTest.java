package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class IndexedChunkStoreIntegrationTest {
  @Container
  static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("pgvector/pgvector:pg17")
          .withDatabaseName("file_service")
          .withUsername("file_service")
          .withPassword("file_service");

  private JdbcTemplate jdbc;
  private IndexedChunkStore store;

  @BeforeEach
  void createDatabaseSchema() {
    var dataSource = new DriverManagerDataSource(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    jdbc = new JdbcTemplate(dataSource);
    jdbc.execute("drop schema public cascade");
    jdbc.execute("create schema public");
    new ResourceDatabasePopulator(
        new ClassPathResource("db/file-service-integration-schema.sql")).execute(dataSource);
    store = new IndexedChunkStore(jdbc);
  }

  @Test
  void storesChunksWithEmbeddingsAndReplacesThemOnReindex() {
    UUID workspaceId = createWorkspace();
    UUID documentId = UUID.randomUUID();

    String id = store.save(workspaceId, "manual.pdf", List.of("first", "second"),
        List.of(new float[] {1, 0, 0}, new float[] {0, 1, 0}), "model-a", documentId);

    assertThat(id).isEqualTo(documentId.toString());
    assertThat(jdbc.queryForObject("select document_type from documents where id = ?::uuid", String.class, id))
        .isEqualTo("pdf");
    assertThat(jdbc.queryForList(
        "select content from chunks where document_id = ?::uuid order by chunk_no", String.class, id))
        .containsExactly("first", "second");
    assertThat(jdbc.queryForObject(
        "select count(*) from chunks where size_bytes > 0 and embedding_model = 'model-a'", Integer.class))
        .isEqualTo(2);

    String again = store.save(workspaceId, "manual.pdf", List.of("replaced"),
        List.of(new float[] {0, 0, 1}), "model-a", UUID.randomUUID());

    assertThat(again).isEqualTo(id);
    assertThat(jdbc.queryForList("select content from chunks", String.class)).containsExactly("replaced");
  }

  @Test
  void findsAndUpdatesStaleEmbeddingsOnlyWithinTheWorkspace() {
    UUID workspaceId = createWorkspace();
    UUID otherWorkspace = createWorkspace();
    store.save(workspaceId, "a.txt", List.of("one", "two"),
        List.of(new float[] {1, 0, 0}, new float[] {0, 1, 0}), "old-model", null);
    store.save(otherWorkspace, "b.txt", List.of("other"),
        List.of(new float[] {1, 0, 0}), "old-model", null);

    var stale = store.findChunksWithStaleEmbeddings(workspaceId, "new-model", 10);
    assertThat(stale).extracting(IndexedChunkStore.ChunkToEmbed::content).containsExactly("one", "two");

    store.updateEmbeddings(workspaceId, stale.stream()
        .map(chunk -> new IndexedChunkStore.EmbeddingUpdate(chunk.id(), new float[] {0, 0, 1}))
        .toList(), "new-model");

    assertThat(store.findChunksWithStaleEmbeddings(workspaceId, "new-model", 10)).isEmpty();
    assertThat(store.findChunksWithStaleEmbeddings(otherWorkspace, "new-model", 10)).hasSize(1);

    long foreignChunk = store.findChunksWithStaleEmbeddings(otherWorkspace, "new-model", 10).getFirst().id();
    assertThatThrownBy(() -> store.updateEmbeddings(workspaceId,
        List.of(new IndexedChunkStore.EmbeddingUpdate(foreignChunk, new float[] {0, 0, 1})), "new-model"))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void rejectsMismatchedChunkAndEmbeddingCounts() {
    UUID workspaceId = createWorkspace();

    assertThatThrownBy(() -> store.save(workspaceId, "a.txt", List.of("one"), List.of(), "model", null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private UUID createWorkspace() {
    UUID id = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, ?)", id, "Workspace");
    jdbc.update("insert into workspace_members(workspace_id, subject, role) values (?, ?, 'OWNER')", id, "owner-" + id);
    return id;
  }
}
