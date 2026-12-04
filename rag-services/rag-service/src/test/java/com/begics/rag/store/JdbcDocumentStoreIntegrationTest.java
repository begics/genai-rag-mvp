package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.ApiModels.SourceReference;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.service.WorkspaceAccessService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.springframework.security.authentication.TestingAuthenticationToken;
import java.io.IOException;
import java.io.InputStream;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class JdbcDocumentStoreIntegrationTest {
  private static final int INITIAL_VECTOR_DIMENSIONS = 768;
  private static final int VECTOR_DIMENSIONS = 3_584;
  private static final UUID LEGACY = WorkspaceAccessService.LEGACY_WORKSPACE_ID;

  @Container
  static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("pgvector/pgvector:pg17")
          .withDatabaseName("rag")
          .withUsername("rag")
          .withPassword("rag");

  private DriverManagerDataSource dataSource;
  private JdbcDocumentStore store;
  private IndexedChunkStore writer;

  @BeforeEach
  void migrateAndCreateStore() {
    dataSource = new DriverManagerDataSource(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    jdbc.execute("drop schema public cascade");
    jdbc.execute("create schema public");
    Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration")
        .placeholders(Map.of(
            "embeddingDimensions", "1536",
            "targetEmbeddingDimensions", Integer.toString(VECTOR_DIMENSIONS)))
        .load()
        .migrate();
    store = new JdbcDocumentStore(jdbc);
    writer = new IndexedChunkStore(jdbc);
  }

  @Test
  void persistsAndRanksChunksWithTheirSourceReferences() {
    String firstId = save("notes.txt", List.of("aligned", "orthogonal"),
        List.of(vector(1, 0), vector(0, 1)), "test-model", null);
    String secondId = save("other.txt", List.of("nearby"), List.of(vector(0.8f, 0.6f)), "test-model", null);

    List<RetrievedChunk> results = search("no lexical match", vector(1, 0), "test-model", 3);

    assertThat(results).extracting(RetrievedChunk::content)
        .containsExactly("aligned", "nearby", "orthogonal");
    assertThat(results.stream()
        .map(chunk -> new SourceReference(chunk.documentId(), chunk.source(), chunk.chunk())).toList())
        .containsExactly(
            new SourceReference(firstId, "notes.txt", 0),
            new SourceReference(secondId, "other.txt", 0),
            new SourceReference(firstId, "notes.txt", 1));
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
  void listsIndexedDocumentsForPlanningWithoutByteSizesAndHonoursTheLimit() {
    save("older.txt", List.of("older"), List.of(vector(1, 0)), "test-model", null);
    save("newer.txt", List.of("newer one", "newer two"),
        List.of(vector(1, 0), vector(0, 1)), "test-model", null);

    List<DocumentStore.IndexedDocument> all = store.listIndexedDocumentsForPlanning(
        LEGACY, 10);
    List<DocumentStore.IndexedDocument> limited = store.listIndexedDocumentsForPlanning(
        LEGACY, 1);

    assertThat(all).extracting(DocumentStore.IndexedDocument::source)
        .containsExactlyInAnyOrder("older.txt", "newer.txt");
    assertThat(all).extracting(DocumentStore.IndexedDocument::indexedBytes).containsOnly(0L);
    assertThat(all).filteredOn(document -> document.source().equals("newer.txt"))
        .extracting(DocumentStore.IndexedDocument::chunks).containsExactly(2);
    assertThat(limited).hasSize(1);
  }

  @Test
  void treatsSqlInjectionShapedSearchFiltersAsValuesAndPreservesWorkspaceIsolation() {
    UUID firstWorkspace = UUID.randomUUID();
    UUID secondWorkspace = UUID.randomUUID();
    JdbcTemplate jdbc = jdbc();
    jdbc.update("insert into workspaces(id, name) values (?, ?)", firstWorkspace, "First");
    jdbc.update("insert into workspaces(id, name) values (?, ?)", secondWorkspace, "Second");
    writer.save(firstWorkspace, "private.txt", List.of("first workspace document"),
        List.of(vector(1, 0)), "test-model", null);
    writer.save(secondWorkspace, "other.txt", List.of("second workspace document"),
        List.of(vector(0, 1)), "test-model", null);

    List<RetrievedChunk> sourceInjection = store.search(
        firstWorkspace, "document", vector(1, 0), "test-model", 5,
        new DocumentStore.DocumentFilter("missing.txt' OR 1=1 --", null));
    List<RetrievedChunk> typeInjection = store.search(
        firstWorkspace, "document", vector(1, 0), "test-model", 5,
        new DocumentStore.DocumentFilter(null, "txt' OR 1=1 --"));

    assertThat(sourceInjection).isEmpty();
    assertThat(typeInjection).isEmpty();
    assertThat(jdbc.queryForObject("select count(*) from documents", Integer.class)).isEqualTo(2);
    assertThat(store.search(firstWorkspace, "document", vector(1, 0), "test-model", 5))
        .extracting(RetrievedChunk::source)
        .containsExactly("private.txt");
  }

  @Test
  void listsIndexedDocumentsAndChunkCountsOnlyForTheirWorkspace() {
    UUID firstWorkspace = UUID.randomUUID();
    UUID secondWorkspace = UUID.randomUUID();
    JdbcTemplate jdbc = jdbc();
    jdbc.update("insert into workspaces(id, name) values (?, ?)", firstWorkspace, "First");
    jdbc.update("insert into workspaces(id, name) values (?, ?)", secondWorkspace, "Second");
    writer.save(firstWorkspace, "uploads/first/notes.txt",
        List.of("first chunk", "second chunk"), List.of(vector(1, 0), vector(0, 1)), "test-model", null);
    writer.save(secondWorkspace, "uploads/second/private.pdf",
        List.of("private chunk"), List.of(vector(1, 0)), "test-model", null);

    assertThat(store.listDocuments(firstWorkspace))
        .extracting(DocumentStore.IndexedDocument::source, DocumentStore.IndexedDocument::chunks)
        .containsExactly(org.assertj.core.groups.Tuple.tuple("uploads/first/notes.txt", 2));
  }

  @Test
  void resolvesDocumentSourceOnlyInsideItsWorkspace() {
    UUID firstWorkspace = UUID.randomUUID();
    UUID secondWorkspace = UUID.randomUUID();
    jdbc().update("insert into workspaces(id, name) values (?, ?)", firstWorkspace, "First");
    jdbc().update("insert into workspaces(id, name) values (?, ?)", secondWorkspace, "Second");
    String id = writer.save(firstWorkspace, "uploads/" + firstWorkspace + "/notes.txt",
        List.of("content"), List.of(vector(1, 0)), "test-model", null);

    assertThat(store.sourceChunk(firstWorkspace, UUID.fromString(id), 0))
        .contains(new DocumentStore.SourceChunk("uploads/" + firstWorkspace + "/notes.txt", "content"));
    assertThat(store.sourceChunk(secondWorkspace, UUID.fromString(id), 0)).isEmpty();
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

  @Test
  void combinesVectorAndPostgresFullTextResultsWithReciprocalRankFusion() {
    String lexicalId = save("manual.txt", List.of("zebralight calibration procedure"),
        List.of(vector(0, 1)), "test-model", null);
    String vectorId = save("misc.txt", List.of("unrelated reference material"),
        List.of(vector(1, 0)), "test-model", null);

    List<RetrievedChunk> results = search("zebralight", vector(1, 0), "test-model", 2);

    assertThat(results).extracting(RetrievedChunk::content)
        .containsExactly("zebralight calibration procedure", "unrelated reference material");
    assertThat(results.getFirst().documentId()).isEqualTo(lexicalId);
    assertThat(results.get(1).documentId()).isEqualTo(vectorId);
  }

  @Test
  void filtersRetrievalByDocumentTypeAndSource() {
    save("manual.pdf", List.of("pdf calibration procedure"),
        List.of(vector(1, 0)), "test-model", null);
    save("notes.txt", List.of("text calibration procedure"),
        List.of(vector(1, 0)), "test-model", null);

    List<RetrievedChunk> pdfResults = store.search(
        LEGACY, "calibration",
        vector(1, 0), "test-model", 5,
        new DocumentStore.DocumentFilter(null, "pdf"));

    List<RetrievedChunk> sourceResults = store.search(
        LEGACY, "calibration",
        vector(1, 0), "test-model", 5,
        new DocumentStore.DocumentFilter("manual.pdf", null));

    assertThat(pdfResults).extracting(RetrievedChunk::source).containsExactly("manual.pdf");
    assertThat(sourceResults).extracting(RetrievedChunk::source).containsExactly("manual.pdf");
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
  void indexingJobDocumentIdMakesRetriesIdempotent() {
    UUID documentId = UUID.randomUUID();
    save("job-source.txt", List.of("first attempt", "stale extra chunk"),
        List.of(vector(1, 0), vector(0, 1)), "model-v1", documentId);
    String retriedId = save("job-source.txt", List.of("successful retry"),
        List.of(vector(1, 0)), "model-v1", documentId);

    assertThat(retriedId).isEqualTo(documentId.toString());
    assertThat(new JdbcTemplate(dataSource).queryForObject(
        "select count(*) from chunks where document_id = ?::uuid", Integer.class, documentId.toString()))
        .isEqualTo(1);
    assertThat(search("successful retry", vector(1, 0), "model-v1", 5))
        .extracting(RetrievedChunk::content)
        .containsExactly("successful retry");
  }

  @Test
  void meetsTheRetrievalEvaluationDatasetRecallAndReciprocalRankThresholds() throws IOException {
    ObjectMapper objectMapper = new ObjectMapper();
    List<RetrievalCase> cases;
    try (InputStream input = getClass().getResourceAsStream("/retrieval-evaluation.json")) {
      if (input == null) {
        throw new IllegalStateException("Retrieval evaluation dataset is missing");
      }
      cases = objectMapper.readValue(input, new TypeReference<>() {});
    }

    int hits = 0;
    double reciprocalRankSum = 0;
    for (RetrievalCase evaluation : cases) {
      for (EvaluationDocument document : evaluation.documents()) {
        save(document.source(), List.of(document.text()),
            List.of(vector((float) document.vector()[0], (float) document.vector()[1])),
            "evaluation-model", null);
      }
      List<RetrievedChunk> results = search(
          evaluation.question(),
          vector((float) evaluation.queryVector()[0], (float) evaluation.queryVector()[1]),
          "evaluation-model", 5);
      int rank = -1;
      for (int i = 0; i < results.size(); i++) {
        if (results.get(i).source().equals(evaluation.expectedSource())) {
          rank = i + 1;
          break;
        }
      }
      if (rank > 0) {
        hits++;
        reciprocalRankSum += 1.0 / rank;
      }
      jdbc().execute("truncate table documents cascade");
    }

    double recallAtFive = (double) hits / cases.size();
    double meanReciprocalRank = reciprocalRankSum / cases.size();
    assertThat(recallAtFive).isGreaterThanOrEqualTo(1.0);
    assertThat(meanReciprocalRank).isGreaterThanOrEqualTo(0.75);
  }

  @Test
  void provisionsPrivateWorkspacesAndEnforcesOwnerOnlyAccess() {
    WorkspaceAccessService access = new WorkspaceAccessService(jdbc());
    var alice = new TestingAuthenticationToken("alice-sub", null, "ROLE_USER");
    var bob = new TestingAuthenticationToken("bob-sub", null, "ROLE_USER");

    UUID aliceWorkspace = access.resolve(alice, null);
    UUID bobWorkspace = access.resolve(bob, null);
    assertThat(aliceWorkspace).isNotEqualTo(bobWorkspace);
    assertThatThrownBy(() -> access.resolve(bob, aliceWorkspace.toString()))
        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
        .hasMessageContaining("Workspace access denied");

    var aliceTeam = access.create(alice, "Team");
    assertThat(access.resolve(alice, aliceTeam.id().toString())).isEqualTo(aliceTeam.id());
    assertThatThrownBy(() -> access.resolve(bob, aliceTeam.id().toString()))
        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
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

  private record RetrievalCase(
      String question, String expectedSource, double[] queryVector, List<EvaluationDocument> documents) {}
  private record EvaluationDocument(String source, String text, double[] vector) {}

  private static float[] vector(float first, float second) {
    float[] values = new float[VECTOR_DIMENSIONS];
    values[0] = first;
    values[1] = second;
    return values;
  }

  private static String legacyVector(float first, float second) {
    float[] values = new float[INITIAL_VECTOR_DIMENSIONS];
    values[0] = first;
    values[1] = second;
    StringBuilder result = new StringBuilder("[");
    for (int i = 0; i < values.length; i++) {
      if (i > 0) result.append(',');
      result.append(values[i]);
    }
    return result.append(']').toString();
  }
}
