package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.contract.ApiModels.SourceReference;
import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import com.begics.docling.DoclingDocumentParser;
import com.begics.rag.domain.TextStatistics;
import com.begics.rag.domain.DocumentLayout;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.cache.RagQueryCache;
import com.begics.rag.generation.AssistantPrompt;
import com.begics.rag.generation.GenerationRequest;
import com.begics.rag.generation.GroundedGenerator;
import com.begics.rag.preparation.TextChunker;
import com.begics.rag.service.WorkspaceAccessService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import com.begics.rag.testsupport.StoreTestData;
import com.begics.rag.MigratedDatabase;
import javax.sql.DataSource;
import java.io.IOException;

class JdbcDocumentStoreIT {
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
  void storesTextStatisticsPerWorkspaceAndClearsThemWhenReplacedByLegacyData() {
    UUID firstWorkspace = UUID.randomUUID();
    UUID secondWorkspace = UUID.randomUUID();
    JdbcTemplate jdbc = jdbc();
    jdbc.update("insert into workspaces(id, name) values (?, ?)", firstWorkspace, "First");
    jdbc.update("insert into workspaces(id, name) values (?, ?)", secondWorkspace, "Second");
    String id = writer.save(firstWorkspace, "statistics.txt", List.of("text"),
        List.of(vector(1, 0)), "test-model", null, new TextStatistics(9, 4, 2),
        new DocumentLayout(3, 0, 2, List.of(), null, 7));
    var statistics = new DocumentStatisticsStore(jdbc);

    assertThat(statistics.find(firstWorkspace, UUID.fromString(id)))
        .contains(new DocumentStatisticsStore.Statistics(9L, 4L, 2L, 3, 0, 2, 7));
    assertThat(statistics.find(secondWorkspace, UUID.fromString(id))).isEmpty();
    assertThat(statistics.findAll(firstWorkspace, List.of(UUID.fromString(id))))
        .containsOnlyKeys(UUID.fromString(id))
        .containsEntry(UUID.fromString(id), new DocumentStatisticsStore.Statistics(9L, 4L, 2L, 3, 0, 2, 7));
    assertThat(statistics.findAll(secondWorkspace, List.of(UUID.fromString(id)))).isEmpty();
    assertThat(statistics.findAll(firstWorkspace, List.of())).isEmpty();

    writer.save(firstWorkspace, "statistics.txt", List.of("replacement"),
        List.of(vector(1, 0)), "test-model", null);
    assertThat(statistics.find(firstWorkspace, UUID.fromString(id)))
        .contains(new DocumentStatisticsStore.Statistics(null, null, null));
  }

  @Test
  void providesActualIndexedMetadataToTheAnswerAndRefreshesItAfterReplacement() {
    UUID workspace = UUID.randomUUID();
    jdbc().update("insert into workspaces(id, name) values (?, ?)", workspace, "Metadata test");
    String id = writer.save(workspace, "report.pdf", List.of("approved text"),
        List.of(vector(1, 0)), "test-model", null, new TextStatistics(13, 12, 2),
        new DocumentLayout(4, 1, 0));
    AtomicReference<String> context = new AtomicReference<>();
    var generator = new GroundedGenerator((question, evidence) -> {
      context.set(evidence);
      return evidence.contains("PDF pages reported by converter: 4") ? "4 pages" : "5 pages";
    }, (question, answer, evidence) -> true,
        new RagQueryCache(10, Duration.ofMinutes(5), new SimpleMeterRegistry()),
        new AssistantPrompt(new NoopImprovementStore()), OpenTelemetry.noop(),
        new DocumentStatisticsStore(jdbc()));
    var request = new GenerationRequest("How many pages?", null, workspace,
        List.of(new RetrievedChunk(id, "report.pdf", 0, "approved text", 1)));

    var answer = generator.generate(request);
    assertThat(context.get()).contains("PDF pages reported by converter: 4", "detected pictures: 1");
    assertThat(answer.response().sources().getFirst().statistics().physicalPages()).isEqualTo(4);

    writer.save(workspace, "report.pdf", List.of("approved text"), List.of(vector(1, 0)),
        "test-model", null, new TextStatistics(13, 12, 2), new DocumentLayout(5, 1, 0));
    var replacement = generator.generate(request);
    assertThat(context.get()).contains("PDF pages reported by converter: 5");
    assertThat(replacement.response().answer()).isEqualTo("5 pages");
    assertThat(replacement.response().sources().getFirst().statistics().physicalPages()).isEqualTo(5);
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
  void findsTheNeighbouringPassagesOfEachHitInItsOwnWorkspaceOnly() {
    UUID other = UUID.randomUUID();
    jdbc().update("insert into workspaces(id, name) values (?, ?)", other, "Other");
    String id = writer.save(LEGACY, "five.txt", List.of("zero", "one", "two", "three", "four"),
        List.of(vector(1, 0), vector(1, 0), vector(1, 0), vector(1, 0), vector(1, 0)), "test-model", null);
    String foreign = writer.save(other, "foreign.txt", List.of("f0", "f1", "f2"),
        List.of(vector(1, 0), vector(1, 0), vector(1, 0)), "test-model", null);

    assertThat(store.neighbours(LEGACY, List.of(new RetrievedChunk(id, "five.txt", 2, "two", 1.0)), 1))
        .containsExactlyInAnyOrderEntriesOf(java.util.Map.of(id + ":1", "one", id + ":3", "three"));
    assertThat(store.neighbours(LEGACY, List.of(new RetrievedChunk(id, "five.txt", 2, "two", 1.0)), 2))
        .containsOnlyKeys(id + ":0", id + ":1", id + ":3", id + ":4");
    assertThat(store.neighbours(LEGACY, List.of(new RetrievedChunk(id, "five.txt", 0, "zero", 1.0),
            new RetrievedChunk(id, "five.txt", 4, "four", 1.0)), 1))
        .containsOnlyKeys(id + ":1", id + ":3");
    assertThat(store.neighbours(LEGACY, List.of(new RetrievedChunk(foreign, "foreign.txt", 1, "f1", 1.0)), 1)).isEmpty();
    assertThat(store.neighbours(LEGACY, List.of(), 1)).isEmpty();
    assertThat(store.neighbours(LEGACY, List.of(new RetrievedChunk(id, "five.txt", 2, "two", 1.0)), 0)).isEmpty();
  }

  @Test
  void searchesEnrichmentButReturnsTheOriginalSourcePassage() {
    String id = writer.saveChunks(LEGACY, "guide.md",
        List.of(new IndexedChunkStore.StoredChunk(
            "Markdown is written to extracted storage.",
            "Q: Where is converted Markdown persisted?\nA: Under the extracted prefix.",
            null)),
        List.of(vector(0, 1)), "test-model", null, null, null);
    writer.save(LEGACY, "distractor.txt", List.of("unrelated content"),
        List.of(vector(1, 0)), "test-model", null);

    List<RetrievedChunk> results = store.search(
        LEGACY, "converted Markdown persisted", vector(1, 0), "test-model", 2);

    assertThat(results).first().satisfies(chunk -> {
      assertThat(chunk.documentId()).isEqualTo(id);
      assertThat(chunk.content()).isEqualTo("Markdown is written to extracted storage.");
    });
    assertThat(writer.findChunksWithStaleEmbeddings(LEGACY, "new-model", 1))
        .singleElement()
        .satisfies(chunk -> assertThat(chunk.content())
            .contains("Markdown is written", "Q: Where is converted Markdown persisted?"));
  }

  @Test
  void preservesKnownAndUnknownPageLocationsThroughRetrievalAndReplacement() {
    String id = writer.saveChunks(LEGACY, "report.pdf",
        List.of(new IndexedChunkStore.StoredChunk("alpha", 1), new IndexedChunkStore.StoredChunk("beta", null)),
        List.of(vector(1, 0), vector(0, 1)), "test-model", null, null, new DocumentLayout(3, 0, 0));
    var results = search("alpha beta", vector(1, 0), "test-model", 2);
    assertThat(results).filteredOn(chunk -> chunk.chunk() == 0)
        .singleElement().extracting(RetrievedChunk::pageNumber).isEqualTo(1);
    assertThat(results).filteredOn(chunk -> chunk.chunk() == 1)
        .singleElement().extracting(RetrievedChunk::pageNumber).isNull();
    assertThatThrownBy(() -> writer.saveChunks(LEGACY, "invalid.pdf",
        List.of(new IndexedChunkStore.StoredChunk("bad", 4)), List.of(vector(1, 0)),
        "test-model", null, null, new DocumentLayout(3, 0, 0)))
        .isInstanceOf(IllegalArgumentException.class);

    writer.save(LEGACY, "report.pdf", List.of("replacement"), List.of(vector(1, 0)), "test-model", null);
    assertThat(store.search(LEGACY, "replacement", vector(1, 0), "test-model", 1))
        .singleElement().satisfies(chunk -> {
          assertThat(chunk.documentId()).isEqualTo(id);
          assertThat(chunk.pageNumber()).isNull();
        });
  }

  @Test
  void carriesStructuredOcrPageLocationsFromConversionToRetrievedAnswer() throws IOException {
    var server = new com.begics.rag.testsupport.StubServer()
        .on("/health", exchange -> exchange.sendResponseHeaders(200, -1))
        .on("/v1/convert/file", exchange -> com.begics.rag.testsupport.StubServer.json(exchange, """
          {"status":"success","document":{"md_content":"## Alpha\\n\\n## Omega",
            "json_content":{"pages":{"1":{},"2":{},"3":{}},"texts":[
              {"text":"Alpha","prov":[{"page_no":1,"charspan":[0,5]}]},
              {"text":"Omega","prov":[{"page_no":3,"charspan":[0,5]}]}
            ]}}}
          """));
    try {
      var parser = new DoclingDocumentParser(server.uri("").toString(),
          3000, new tools.jackson.databind.ObjectMapper());
      var conversion = parser.extractWithLayout("scan.pdf", "application/pdf", new byte[] {1});
      var chunks = new TextChunker().split(conversion.markdown(), conversion.layout());
      assertThat(chunks).extracting(IndexingChunk::pageNumber).containsExactly(1, 3);
      writer.saveChunks(LEGACY, "scan.pdf", chunks.stream()
              .map(chunk -> new IndexedChunkStore.StoredChunk(chunk.content(), chunk.pageNumber())).toList(),
          List.of(vector(1, 0), vector(0, 1)),
          "test-model", null, null, conversion.layout());
      var retrieved = store.search(LEGACY, "Omega", vector(0, 1), "test-model", 1);
      assertThat(retrieved).singleElement().satisfies(chunk -> {
        assertThat(chunk.content()).contains("Omega");
        assertThat(chunk.pageNumber()).isEqualTo(3);
      });
      var generator = new GroundedGenerator((question, context) -> "Page 3",
          (question, answer, context) -> context.contains("Passage PDF page reported by converter: 3"),
          new RagQueryCache(10, Duration.ofMinutes(5), new SimpleMeterRegistry()),
          new AssistantPrompt(new NoopImprovementStore()), OpenTelemetry.noop(),
          new DocumentStatisticsStore(jdbc()));
      var response = generator.generate(new GenerationRequest("Where is Omega?", null, LEGACY, retrieved));
      assertThat(response.response().answer()).isEqualTo("Page 3");
      assertThat(response.response().sources()).singleElement()
          .satisfies(source -> assertThat(source.pageNumber()).isEqualTo(3));
    } finally {
      server.close();
    }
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
  void filtersUploadsByExactFilenameOrFullKeyWithoutCrossingWorkspaces() {
    UUID firstWorkspace = UUID.randomUUID();
    UUID secondWorkspace = UUID.randomUUID();
    jdbc().update("insert into workspaces(id, name) values (?, ?)", firstWorkspace, "First");
    jdbc().update("insert into workspaces(id, name) values (?, ?)", secondWorkspace, "Second");
    String first = "uploads/first/one/report.pdf";
    String sameName = "uploads/first/two/report.pdf";
    writer.save(firstWorkspace, first, List.of("first report"), List.of(vector(1, 0)), "test-model", null);
    writer.save(firstWorkspace, sameName, List.of("second report"), List.of(vector(1, 0)), "test-model", null);
    writer.save(secondWorkspace, "uploads/second/report.pdf", List.of("private report"),
        List.of(vector(1, 0)), "test-model", null);

    assertThat(store.search(firstWorkspace, "report", vector(1, 0), "test-model", 5,
        new DocumentStore.DocumentFilter("report.pdf", null)))
        .extracting(RetrievedChunk::source).containsExactlyInAnyOrder(first, sameName);
    assertThat(store.search(firstWorkspace, "report", vector(1, 0), "test-model", 5,
        new DocumentStore.DocumentFilter(first, null)))
        .extracting(RetrievedChunk::source).containsExactly(first);
    assertThat(store.search(firstWorkspace, "report", vector(1, 0), "test-model", 5,
        new DocumentStore.DocumentFilter("report", null))).isEmpty();

    // @mentions: several documents by key or filename; only those, and never another workspace's.
    String notes = "uploads/first/notes.txt";
    writer.save(firstWorkspace, notes, List.of("report notes"), List.of(vector(1, 0)), "test-model", null);
    assertThat(store.search(firstWorkspace, "report", vector(1, 0), "test-model", 5,
        new DocumentStore.DocumentFilter(null, null, List.of(first, "notes.txt"))))
        .extracting(RetrievedChunk::source).containsExactlyInAnyOrder(first, notes);
    assertThat(store.search(secondWorkspace, "report", vector(1, 0), "test-model", 5,
        new DocumentStore.DocumentFilter(null, null, List.of(first, "notes.txt")))).isEmpty();
    assertThat(store.search(firstWorkspace, "report", vector(1, 0), "test-model", 5,
        new DocumentStore.DocumentFilter("report.pdf", null, List.of(first))))
        .extracting(RetrievedChunk::source).containsExactly(first);
    assertThat(new DocumentStore.DocumentFilter(null, null, java.util.Arrays.asList(" a ", "a", "", null)).sources())
        .containsExactly("a");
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
  void aReplacedVersionIsNoLongerSearchedUntilItsReplacementIsDeleted() {
    String older = save("policy-v3.txt", List.of("allowance 50 francs"), List.of(vector(1, 0)), "test-model", null);
    String newer = save("policy-v4.txt", List.of("allowance 55 francs"), List.of(vector(0.9f, 0.1f)), "test-model",
        null);
    assertThat(search("allowance", vector(1, 0), "test-model", 5)).extracting(RetrievedChunk::documentId)
        .containsExactlyInAnyOrder(older, newer);

    store.markReplaced(LEGACY, UUID.fromString(older), UUID.fromString(newer));

    assertThat(search("allowance", vector(1, 0), "test-model", 5)).extracting(RetrievedChunk::documentId)
        .containsExactly(newer);
    assertThat(store.listDocuments(LEGACY)).filteredOn(document -> document.id().equals(older))
        .extracting(DocumentStore.IndexedDocument::replacedBy).containsExactly(newer);
    assertThat(store.listIndexedDocumentsForPlanning(LEGACY, 10)).extracting(DocumentStore.IndexedDocument::id)
        .containsExactly(newer);
    // A question about versions also searches the old one, which is then marked as replaced.
    assertThat(store.search(LEGACY, "allowance", vector(1, 0), "test-model", 5,
        new DocumentStore.DocumentFilter(null, null).withReplaced()))
        .extracting(RetrievedChunk::documentId, RetrievedChunk::replaced)
        .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple(older, true),
            org.assertj.core.groups.Tuple.tuple(newer, false));
    // The citation view still opens the old version.
    assertThat(store.sourceChunk(LEGACY, UUID.fromString(older), 0)).isPresent();

    store.markReplaced(LEGACY, UUID.fromString(older), null);
    assertThat(search("allowance", vector(1, 0), "test-model", 5)).hasSize(2);

    store.markReplaced(LEGACY, UUID.fromString(older), UUID.fromString(newer));
    jdbc().update("delete from documents where id = ?::uuid", newer);
    assertThat(search("allowance", vector(1, 0), "test-model", 5)).extracting(RetrievedChunk::documentId)
        .containsExactly(older);
  }

  @Test
  void onlyACurrentDocumentOfTheSameWorkspaceCanReplaceAnother() {
    UUID other = UUID.randomUUID();
    jdbc().update("insert into workspaces(id, name) values (?, ?)", other, "Other");
    UUID first = UUID.fromString(save("a.txt", List.of("a"), List.of(vector(1, 0)), "test-model", null));
    UUID second = UUID.fromString(save("b.txt", List.of("b"), List.of(vector(1, 0)), "test-model", null));
    UUID third = UUID.fromString(save("c.txt", List.of("c"), List.of(vector(1, 0)), "test-model", null));
    UUID foreign = UUID.fromString(writer.save(other, "f.txt", List.of("f"), List.of(vector(1, 0)), "test-model",
        null));

    assertThatThrownBy(() -> store.markReplaced(LEGACY, first, first))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("itself");
    assertThatThrownBy(() -> store.markReplaced(LEGACY, first, foreign))
        .isInstanceOf(java.util.NoSuchElementException.class);
    assertThatThrownBy(() -> store.markReplaced(other, first, foreign))
        .isInstanceOf(java.util.NoSuchElementException.class);
    store.markReplaced(LEGACY, first, second);
    // A replaced version cannot stand in for another, so no chain points at an old version and no cycle forms.
    assertThatThrownBy(() -> store.markReplaced(LEGACY, second, first))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("replaced");
    assertThatThrownBy(() -> store.markReplaced(LEGACY, third, first))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("replaced");
    store.markReplaced(LEGACY, second, third);
    assertThat(search("a b c", vector(1, 0), "test-model", 5)).extracting(RetrievedChunk::documentId)
        .containsExactly(third.toString());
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

}
