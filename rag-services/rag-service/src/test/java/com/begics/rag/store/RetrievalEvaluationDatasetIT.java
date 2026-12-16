package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.service.WorkspaceAccessService;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import com.begics.rag.testsupport.StoreTestData;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;

/**
 * Retrieval quality gate: hybrid search over the checked-in dataset (retrieval-evaluation.json)
 * must keep recall@5 and mean reciprocal rank above their thresholds.
 */
class RetrievalEvaluationDatasetIT {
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

  private record RetrievalCase(
      String question, String expectedSource, double[] queryVector, List<EvaluationDocument> documents) {}
  private record EvaluationDocument(String source, String text, double[] vector) {}
}
