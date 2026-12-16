package com.begics.rag.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.store.DocumentStore;
import com.begics.rag.store.IndexedChunkStore;
import com.begics.rag.store.JdbcDocumentStore;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import com.begics.rag.testsupport.StoreTestData;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Sends SQL injection payloads through the application's own store methods (not hand-written SQL)
 * and checks that they are stored and matched as plain text, never executed, and never widen a query
 * across workspaces.
 */
@Tag("security")
class SqlInjectionIT {
  private static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();
  private static final int DIMENSIONS = 3;
  private static final String MODEL = "test-model";
  private static final String DROP_TABLE = "report'); drop table chunks; --.txt";
  private static final String ALWAYS_TRUE = "x' or '1'='1";

  private JdbcTemplate jdbc;
  private IndexedChunkStore writer;
  private JdbcDocumentStore store;
  private UUID workspace;
  private UUID otherWorkspace;

  @BeforeEach
  void migrateAndSeedTwoWorkspaces() {
    jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, DIMENSIONS));
    writer = new IndexedChunkStore(jdbc);
    store = new JdbcDocumentStore(jdbc);
    workspace = workspace("Mine");
    otherWorkspace = workspace("Other");
    writer.save(otherWorkspace, "secret.txt", List.of("other workspace secret"),
        List.of(new float[] {1, 0, 0}), MODEL, null);
  }

  @Test
  void storesAnInjectionPayloadInASourceNameAsPlainText() {
    writer.save(workspace, DROP_TABLE, List.of("quarterly figures"),
        List.of(new float[] {1, 0, 0}), MODEL, null);

    assertThat(store.listDocuments(workspace))
        .extracting(DocumentStore.IndexedDocument::source)
        .containsExactly(DROP_TABLE);
    assertThat(jdbc.queryForObject("select count(*) from chunks", Integer.class)).isEqualTo(2);
  }

  @Test
  void searchTextCannotWidenTheQueryToAnotherWorkspace() {
    writer.save(workspace, "mine.txt", List.of("my notes"), List.of(new float[] {0, 1, 0}), MODEL, null);

    var results = store.search(workspace, ALWAYS_TRUE + " secret", new float[] {1, 0, 0}, MODEL, 10);

    assertThat(results).extracting(chunk -> chunk.source()).containsOnly("mine.txt");
  }

  @Test
  void sourceAndTypeFiltersAreMatchedLiterally() {
    UUID firstWorkspace = workspace;
    UUID secondWorkspace = workspace("Second");
    writer.save(firstWorkspace, "private.txt", List.of("first workspace document"),
        List.of(new float[] {1, 0, 0}), "test-model", null);
    writer.save(secondWorkspace, "other.txt", List.of("second workspace document"),
        List.of(new float[] {0, 1, 0}), "test-model", null);
    int documentsBefore = jdbc.queryForObject("select count(*) from documents", Integer.class);

    var sourceInjection = store.search(
        firstWorkspace, "document", new float[] {1, 0, 0}, "test-model", 5,
        new DocumentStore.DocumentFilter("missing.txt' OR 1=1 --", null));
    var typeInjection = store.search(
        firstWorkspace, "document", new float[] {1, 0, 0}, "test-model", 5,
        new DocumentStore.DocumentFilter(null, "txt' OR 1=1 --"));

    assertThat(sourceInjection).isEmpty();
    assertThat(typeInjection).isEmpty();
    assertThat(jdbc.queryForObject("select count(*) from documents", Integer.class)).isEqualTo(documentsBefore);
    assertThat(store.search(firstWorkspace, "document", new float[] {1, 0, 0}, "test-model", 5))
        .extracting(chunk -> chunk.source())
        .containsExactly("private.txt");
  }

  @Test
  void deleteBySourceDeletesNothingForAnAlwaysTruePayload() {
    writer.save(workspace, "mine.txt", List.of("my notes"), List.of(new float[] {1, 0, 0}), MODEL, null);

    store.deleteBySource(workspace, ALWAYS_TRUE);

    assertThat(store.listDocuments(workspace)).hasSize(1);
    assertThat(store.listDocuments(otherWorkspace)).hasSize(1);
  }

  private UUID workspace(String name) {
    return StoreTestData.workspace(jdbc, name);
  }
}
