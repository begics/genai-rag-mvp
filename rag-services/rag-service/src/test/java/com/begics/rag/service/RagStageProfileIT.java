package com.begics.rag.service;

import com.begics.rag.testsupport.RagServices;
import com.begics.rag.MigratedDatabase;
import com.begics.rag.cache.RagQueryCache;
import com.begics.rag.contract.ApiModels;
import com.begics.rag.domain.TextStatistics;
import com.begics.rag.generation.AssistantPrompt;
import com.begics.rag.generation.GroundedGenerator;
import com.begics.rag.model.EmbeddingModel;
import com.begics.rag.retrieval.HybridRetriever;
import com.begics.rag.store.DocumentStatisticsStore;
import com.begics.rag.store.IndexedChunkStore;
import com.begics.rag.store.JdbcDocumentStore;
import com.begics.rag.store.NoopImprovementStore;
import com.begics.rag.store.QueryDiagnosticsStore;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import com.begics.rag.testsupport.StoreTestData;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Opt-in stage split of the query path against real PostgreSQL with stubbed providers that sleep for a
 * fixed time. Run with RAG_STAGE_PROFILE=1; it prints a table and asserts nothing about speed.
 * The stub delays are assumptions, so the provider rows only show the configured delay; the
 * statistics, prompt and cache rows and the search row measure the real code and database.
 */
@EnabledIfEnvironmentVariable(named = "RAG_STAGE_PROFILE", matches = "1")
class RagStageProfileIT {
  private static final int DIMENSIONS = 800;
  private static final int QUERIES = 40;
  private static final long EMBED_MS = 20;
  private static final long RERANK_MS = 40;
  private static final long ANSWER_MS = 300;
  private static final long GROUNDING_MS = 150;
  private static final List<String> STAGES =
      List.of("search", "rerank", "statistics", "prompt", "answer_cache", "answer", "grounding");
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();

  @Test
  void printsTheStageSplitForSmallAndLargeLibraries() throws Exception {
    for (int[] shape : new int[][] {{0, 0}, {20, 5}, {500, 10}}) {
      profile(shape[0], shape[1]);
    }
  }

  private void profile(int documents, int chunksPerDocument) throws Exception {
    var dataSource = MigratedDatabase.reset(POSTGRES, DIMENSIONS);
    var jdbc = new JdbcTemplate(dataSource);
    UUID workspace = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, ?)", workspace, "Profile");
    var writer = new IndexedChunkStore(jdbc);
    for (int d = 0; d < documents; d++) {
      List<String> chunks = new ArrayList<>();
      List<float[]> vectors = new ArrayList<>();
      for (int c = 0; c < chunksPerDocument; c++) {
        chunks.add("Manual " + d + " section " + c + " explains how to reset the pump and check the fuse.");
        double angle = (d * chunksPerDocument + c) * 0.01;
        vectors.add(StoreTestData.vector(DIMENSIONS, (float) Math.cos(angle), (float) Math.sin(angle)));
      }
      writer.save(workspace, "manual-" + d + ".txt", chunks, vectors, "profile-model", null,
          new TextStatistics(chunksPerDocument * 80L, chunksPerDocument * 14L, chunksPerDocument));
    }
    jdbc.execute("analyze");

    MeterRegistry meters = new SimpleMeterRegistry();
    var cache = new RagQueryCache(1_000, Duration.ofMinutes(5), meters);
    EmbeddingModel embeddings = text -> {
      sleep(EMBED_MS);
      return StoreTestData.vector(DIMENSIONS, 1f, 0.2f);
    };
    var retriever = new HybridRetriever(new JdbcDocumentStore(jdbc), embeddings,
        (query, candidates, limit) -> {
          sleep(RERANK_MS);
          return candidates.stream().limit(limit).toList();
        }, cache, new NoopImprovementStore(), OpenTelemetry.noop());
    var generator = new GroundedGenerator(
        (question, context) -> {
          sleep(ANSWER_MS);
          return "Reset the pump.";
        },
        (question, answer, context) -> {
          sleep(GROUNDING_MS);
          return true;
        },
        cache, new AssistantPrompt(new NoopImprovementStore()), OpenTelemetry.noop(),
        new DocumentStatisticsStore(jdbc), new QueryDiagnosticsStore(jdbc),
        tools.jackson.databind.json.JsonMapper.builder().build(), meters, false);
    var service = RagServices.of(retriever, generator, new RequestGuardrails(""), OpenTelemetry.noop(), meters);

    String label = documents * chunksPerDocument + " chunks";
    report(label + " · cold (cache miss)", meters, () -> run(service, workspace, QUERIES));
    report(label + " · warm (cache hit)", meters, () -> run(service, workspace, QUERIES));
  }

  private static void run(RagService service, UUID workspace, int count) {
    for (int i = 0; i < count; i++) {
      service.query(new ApiModels.QueryRequest("How do I reset pump number " + i + "?"), workspace);
    }
  }

  private static void report(String title, MeterRegistry meters, Runnable phase) {
    double[] before = snapshot(meters);
    phase.run();
    double[] after = snapshot(meters);
    StringBuilder row = new StringBuilder("| " + title + " |");
    for (int i = 0; i < after.length; i += 2) {
      long count = (long) (after[i] - before[i]);
      row.append(count == 0 ? " - |" : String.format(" %.1f |", (after[i + 1] - before[i + 1]) / count));
    }
    System.out.println("STAGE_PROFILE " + row);
  }

  /** count and total milliseconds for each stage, then the end-to-end query duration. */
  private static double[] snapshot(MeterRegistry meters) {
    double[] values = new double[(STAGES.size() + 1) * 2];
    int index = 0;
    for (String stage : STAGES) {
      var timer = meters.find("rag.query.stage.duration").tag("stage", stage).timer();
      values[index++] = timer == null ? 0 : timer.count();
      values[index++] = timer == null ? 0 : timer.totalTime(TimeUnit.MILLISECONDS);
    }
    double count = 0;
    double total = 0;
    for (Timer timer : meters.find("rag.query.duration").timers()) {
      count += timer.count();
      total += timer.totalTime(TimeUnit.MILLISECONDS);
    }
    values[index++] = count;
    values[index] = total;
    return values;
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(interrupted);
    }
  }
}
