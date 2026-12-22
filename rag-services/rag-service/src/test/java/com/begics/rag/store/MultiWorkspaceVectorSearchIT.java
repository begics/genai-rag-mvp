package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.domain.TextStatistics;
import com.begics.rag.store.VectorSearchBenchmark.AnnMetric;
import com.begics.rag.store.VectorSearchBenchmark.BenchmarkReport;
import com.begics.rag.store.VectorSearchBenchmark.PermissionFilterMetric;
import com.begics.rag.store.VectorSearchBenchmark.TruncationMetric;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Opt-in check of workspace-filtered approximate vector search with many workspaces in one index.
 *
 * <p>All chunks share one HNSW index and the workspace filter is applied by a join, so a filtered query may return
 * fewer or different neighbours than an exact search. This builds several workspaces with their own topic, runs the
 * vector part of {@link JdbcDocumentStore#search} for on-topic and off-topic queries, sweeps {@code hnsw.ef_search},
 * compares Matryoshka-style prefix truncations, and verifies restricted-user permission filtering against an
 * unfiltered exact scan (zero cross-workspace leaks). Results are logged and written to
 * {@code target/vector-search-benchmark-report.json}. Run with {@code RAG_MULTI_WORKSPACE=1}; tune with
 * {@code RAG_MULTI_WORKSPACE_COUNT} (default 30), {@code RAG_MULTI_WORKSPACE_CHUNKS} (per workspace, default 600),
 * {@code RAG_VECTOR_BENCH_DIMENSIONS} (default 800), {@code RAG_VECTOR_BENCH_EF_SEARCH} (default 10,40,100,200),
 * and {@code RAG_VECTOR_BENCH_TRUNCATIONS} (default 256,512,800).
 */
@EnabledIfEnvironmentVariable(named = "RAG_MULTI_WORKSPACE", matches = "1")
class MultiWorkspaceVectorSearchIT {
  private static final int DEFAULT_DIMENSIONS = 800;
  private static final int TOP = 10;
  private static final int QUERIES_PER_KIND = 20;
  private static final List<Integer> DEFAULT_EF_SEARCH = List.of(10, 40, 100, 200);
  private static final List<Integer> DEFAULT_TRUNCATIONS = List.of(256, 512, 800);
  private static final Path REPORT_PATH = Path.of("target", "vector-search-benchmark-report.json");
  private static final String MODEL = "profile-model";
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();

  private static final String VECTOR_QUERY = """
      select c.id
        from chunks c join documents d on d.id = c.document_id
       where c.embedding is not null and c.embedding_model = ? and d.workspace_id = ?
       order by c.embedding <=> ?::halfvec
       limit ?
      """;

  private static final String UNFILTERED_VECTOR_QUERY = """
      select c.id, d.workspace_id
        from chunks c join documents d on d.id = c.document_id
       where c.embedding is not null and c.embedding_model = ?
       order by c.embedding <=> ?::halfvec
       limit ?
      """;

  @Test
  void reportsRecallAndLatencyOfFilteredVectorSearchAcrossWorkspaces() throws Exception {
    int workspaces = Integer.getInteger("workspaces", intFromEnvironment("RAG_MULTI_WORKSPACE_COUNT", 30));
    int perWorkspace = intFromEnvironment("RAG_MULTI_WORKSPACE_CHUNKS", 600);
    int dimensions = intFromEnvironment("RAG_VECTOR_BENCH_DIMENSIONS", DEFAULT_DIMENSIONS);
    List<Integer> efSearchValues = VectorSearchBenchmark.parseIntList(
        System.getenv("RAG_VECTOR_BENCH_EF_SEARCH"), DEFAULT_EF_SEARCH);
    List<Integer> truncationDims = VectorSearchBenchmark.parseIntList(
        System.getenv("RAG_VECTOR_BENCH_TRUNCATIONS"), DEFAULT_TRUNCATIONS);
    var dataSource = MigratedDatabase.reset(POSTGRES, dimensions);
    var jdbc = new JdbcTemplate(dataSource);
    var writer = new IndexedChunkStore(jdbc);
    var random = new Random(42);

    List<UUID> ids = new ArrayList<>();
    List<float[]> centroids = new ArrayList<>();
    List<float[]> corpusVectors = new ArrayList<>(workspaces * perWorkspace);
    Map<Long, UUID> chunkOwners = new HashMap<>();
    for (int w = 0; w < workspaces; w++) {
      UUID workspace = UUID.randomUUID();
      ids.add(workspace);
      jdbc.update("insert into workspaces(id, name) values (?, ?)", workspace, "Workspace " + w);
      float[] centroid = unit(random, dimensions);
      centroids.add(centroid);
      for (int start = 0; start < perWorkspace; start += 100) {
        List<String> texts = new ArrayList<>();
        List<float[]> vectors = new ArrayList<>();
        for (int c = start; c < Math.min(perWorkspace, start + 100); c++) {
          texts.add("Workspace " + w + " passage " + c);
          float[] vec = near(centroid, 0.6f, random, dimensions);
          vectors.add(vec);
          corpusVectors.add(vec);
        }
        writer.save(workspace, "doc-" + w + "-" + start + ".txt", texts, vectors, MODEL, null,
            new TextStatistics(texts.size() * 40L, texts.size() * 7L, texts.size()));
      }
    }
    jdbc.query(
        "select c.id, d.workspace_id from chunks c join documents d on d.id = c.document_id",
        rs -> {
          chunkOwners.put(rs.getLong(1), (UUID) rs.getObject(2));
        });
    jdbc.execute("analyze");

    System.out.printf(Locale.ROOT, "MULTI_WORKSPACE workspaces=%d chunks_per_workspace=%d total=%d dimensions=%d%n",
        workspaces, perWorkspace, workspaces * perWorkspace, dimensions);
    double onTopic = measure(dataSource, "on-topic", ids, centroids, random, true, dimensions, null, chunkOwners)
        .meanRecall();
    double offTopic = measure(dataSource, "off-topic", ids, centroids, random, false, dimensions, null, chunkOwners)
        .meanRecall();

    List<AnnMetric> annSweep = new ArrayList<>();
    for (int efSearch : efSearchValues) {
      AnnMetric onMetric = measure(dataSource, "on-topic", ids, centroids, new Random(100 + efSearch), true,
          dimensions, efSearch, chunkOwners);
      AnnMetric offMetric = measure(dataSource, "off-topic", ids, centroids, new Random(200 + efSearch), false,
          dimensions, efSearch, chunkOwners);
      annSweep.add(onMetric);
      annSweep.add(offMetric);
      System.out.println(VectorSearchBenchmark.formatAnnLine(onMetric));
      System.out.println(VectorSearchBenchmark.formatAnnLine(offMetric));
    }

    List<float[]> sampleQueries = new ArrayList<>(QUERIES_PER_KIND);
    Random truncRandom = new Random(303);
    for (int q = 0; q < QUERIES_PER_KIND; q++) {
      int w = truncRandom.nextInt(ids.size());
      sampleQueries.add(near(centroids.get(w), 0.5f, truncRandom, dimensions));
    }
    List<TruncationMetric> truncationMetrics = VectorSearchBenchmark.measureTruncation(
        corpusVectors, sampleQueries, TOP, truncationDims);
    for (TruncationMetric tm : truncationMetrics) {
      System.out.println(VectorSearchBenchmark.formatTruncationLine(tm));
    }

    PermissionFilterMetric onPerm = measurePermissionFilter(
        dataSource, "on-topic", ids, centroids, new Random(404), true, dimensions, chunkOwners);
    PermissionFilterMetric offPerm = measurePermissionFilter(
        dataSource, "off-topic", ids, centroids, new Random(505), false, dimensions, chunkOwners);
    System.out.printf(Locale.ROOT,
        "MULTI_WORKSPACE_PERM kind=%s recall@%d mean=%.3f min=%.3f unfiltered_in_workspace=%.3f leaks=%d%n",
        onPerm.kind(), onPerm.topK(), onPerm.filteredMeanRecall(), onPerm.filteredMinRecall(),
        onPerm.avgUnfilteredInWorkspaceFraction(), onPerm.crossWorkspaceLeaks());
    System.out.printf(Locale.ROOT,
        "MULTI_WORKSPACE_PERM kind=%s recall@%d mean=%.3f min=%.3f unfiltered_in_workspace=%.3f leaks=%d%n",
        offPerm.kind(), offPerm.topK(), offPerm.filteredMeanRecall(), offPerm.filteredMinRecall(),
        offPerm.avgUnfilteredInWorkspaceFraction(), offPerm.crossWorkspaceLeaks());

    explain(dataSource, ids.getFirst(), unit(random, dimensions));

    VectorSearchBenchmark.writeReport(REPORT_PATH, new BenchmarkReport(
        workspaces, perWorkspace, workspaces * perWorkspace, dimensions, TOP,
        annSweep, truncationMetrics, List.of(onPerm, offPerm)));
    System.out.println("MULTI_WORKSPACE report=" + REPORT_PATH.toAbsolutePath());

    assertThat(onTopic).as("recall@%d for queries near the workspace's own topic", TOP).isGreaterThan(0.8);
    assertThat(offTopic).as("recall@%d for queries unrelated to the workspace", TOP).isGreaterThan(0.5);
    assertThat(onPerm.crossWorkspaceLeaks()).as("on-topic cross-workspace leaks").isZero();
    assertThat(offPerm.crossWorkspaceLeaks()).as("off-topic cross-workspace leaks").isZero();
  }

  private static AnnMetric measure(javax.sql.DataSource dataSource, String kind, List<UUID> ids,
      List<float[]> centroids, Random random, boolean onTopic, int dimensions, Integer efSearch,
      Map<Long, UUID> chunkOwners) throws Exception {
    List<Double> recalls = new ArrayList<>();
    List<Long> millis = new ArrayList<>();
    int shortResults = 0;
    int leaks = 0;
    for (int q = 0; q < QUERIES_PER_KIND; q++) {
      int w = random.nextInt(ids.size());
      UUID workspace = ids.get(w);
      float[] query = onTopic ? near(centroids.get(w), 0.5f, random, dimensions) : unit(random, dimensions);
      long started = System.nanoTime();
      List<Long> approximate = run(dataSource, workspace, query, false, efSearch);
      millis.add((System.nanoTime() - started) / 1_000_000);
      for (Long id : approximate) {
        if (!workspace.equals(chunkOwners.get(id))) leaks++;
      }
      Set<Long> exact = new HashSet<>(run(dataSource, workspace, query, true, null));
      recalls.add(VectorSearchBenchmark.recallAtK(approximate, exact));
      if (approximate.size() < Math.min(TOP, exact.size())) shortResults++;
    }
    AnnMetric metric = VectorSearchBenchmark.summarize(kind, efSearch, TOP, recalls, millis, shortResults, leaks);
    if (efSearch == null) {
      System.out.printf(Locale.ROOT,
          "MULTI_WORKSPACE kind=%s recall@%d mean=%.3f min=%.3f short_results=%d/%d p50_ms=%d p95_ms=%d%n",
          kind, TOP, metric.meanRecall(), metric.minRecall(), shortResults, QUERIES_PER_KIND,
          metric.p50Ms(), metric.p95Ms());
    }
    return metric;
  }

  private static PermissionFilterMetric measurePermissionFilter(
      javax.sql.DataSource dataSource, String kind, List<UUID> ids, List<float[]> centroids, Random random,
      boolean onTopic, int dimensions, Map<Long, UUID> chunkOwners) throws Exception {
    List<Double> filteredRecalls = new ArrayList<>();
    double unfilteredInWorkspaceSum = 0.0;
    int leaks = 0;
    for (int q = 0; q < QUERIES_PER_KIND; q++) {
      int w = random.nextInt(ids.size());
      UUID workspace = ids.get(w);
      float[] query = onTopic ? near(centroids.get(w), 0.5f, random, dimensions) : unit(random, dimensions);
      List<Long> filtered = run(dataSource, workspace, query, false, null);
      for (Long id : filtered) {
        if (!workspace.equals(chunkOwners.get(id))) leaks++;
      }
      Set<Long> exactFiltered = new HashSet<>(run(dataSource, workspace, query, true, null));
      filteredRecalls.add(VectorSearchBenchmark.recallAtK(filtered, exactFiltered));
      List<UUID> unfilteredOwners = runUnfilteredOwners(dataSource, query);
      long inWorkspace = unfilteredOwners.stream().filter(workspace::equals).count();
      unfilteredInWorkspaceSum += unfilteredOwners.isEmpty() ? 0.0 : (double) inWorkspace / unfilteredOwners.size();
    }
    double mean = filteredRecalls.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
    double min = filteredRecalls.stream().mapToDouble(Double::doubleValue).min().orElse(0.0);
    return new PermissionFilterMetric(
        kind, TOP, QUERIES_PER_KIND, mean, min, unfilteredInWorkspaceSum / QUERIES_PER_KIND, leaks);
  }

  /** The vector part of the production search, with the same iterative-scan setting; exact turns index scans off. */
  private static List<Long> run(javax.sql.DataSource dataSource, UUID workspace, float[] query, boolean exact,
      Integer efSearch) throws Exception {
    try (Connection connection = dataSource.getConnection()) {
      connection.setAutoCommit(false);
      try (Statement statement = connection.createStatement()) {
        statement.execute("set local hnsw.iterative_scan = relaxed_order");
        if (efSearch != null) {
          statement.execute("set local hnsw.ef_search = " + efSearch);
        }
        if (exact) {
          statement.execute("set local enable_indexscan = off");
          statement.execute("set local enable_bitmapscan = off");
        }
      }
      try (var ps = connection.prepareStatement(VECTOR_QUERY)) {
        ps.setString(1, MODEL);
        ps.setObject(2, workspace);
        ps.setString(3, literal(query));
        ps.setInt(4, TOP);
        List<Long> result = new ArrayList<>();
        try (ResultSet rows = ps.executeQuery()) {
          while (rows.next()) result.add(rows.getLong(1));
        }
        return result;
      } finally {
        connection.rollback();
      }
    }
  }

  private static List<UUID> runUnfilteredOwners(javax.sql.DataSource dataSource, float[] query) throws Exception {
    try (Connection connection = dataSource.getConnection()) {
      connection.setAutoCommit(false);
      try (Statement statement = connection.createStatement()) {
        statement.execute("set local enable_indexscan = off");
        statement.execute("set local enable_bitmapscan = off");
      }
      try (var ps = connection.prepareStatement(UNFILTERED_VECTOR_QUERY)) {
        ps.setString(1, MODEL);
        ps.setString(2, literal(query));
        ps.setInt(3, TOP);
        List<UUID> owners = new ArrayList<>();
        try (ResultSet rows = ps.executeQuery()) {
          while (rows.next()) owners.add((UUID) rows.getObject(2));
        }
        return owners;
      } finally {
        connection.rollback();
      }
    }
  }

  private static void explain(javax.sql.DataSource dataSource, UUID workspace, float[] query) throws Exception {
    try (Connection connection = dataSource.getConnection()) {
      connection.setAutoCommit(false);
      try (Statement statement = connection.createStatement()) {
        statement.execute("set local hnsw.iterative_scan = relaxed_order");
        String sql = VECTOR_QUERY.replace("?::halfvec", "'" + literal(query) + "'::halfvec")
            .replaceFirst("\\?", "'" + MODEL + "'").replaceFirst("\\?", "'" + workspace + "'")
            .replaceFirst("\\?", String.valueOf(TOP));
        try (ResultSet rows = statement.executeQuery("explain (analyze, buffers) " + sql)) {
          var joiner = new java.util.StringJoiner("\n");
          while (rows.next()) joiner.add(rows.getString(1));
          System.out.println("MULTI_WORKSPACE plan (off-topic query):\n" + joiner);
        }
      } finally {
        connection.rollback();
      }
    }
  }

  private static int intFromEnvironment(String name, int fallback) {
    String value = System.getenv(name);
    return value == null || value.isBlank() ? fallback : Integer.parseInt(value.trim());
  }

  private static float[] unit(Random random, int dimensions) {
    float[] v = new float[dimensions];
    for (int i = 0; i < v.length; i++) v[i] = (float) random.nextGaussian();
    return normalize(v);
  }

  /** A unit vector at the given mixing weight of noise around {@code centre}. */
  private static float[] near(float[] centre, float noise, Random random, int dimensions) {
    float[] n = unit(random, dimensions);
    float[] v = new float[dimensions];
    for (int i = 0; i < v.length; i++) v[i] = centre[i] * (1 - noise) + n[i] * noise;
    return normalize(v);
  }

  private static float[] normalize(float[] v) {
    double sum = 0;
    for (float x : v) sum += x * x;
    float norm = (float) Math.sqrt(sum);
    for (int i = 0; i < v.length; i++) v[i] /= norm;
    return v;
  }

  private static String literal(float[] v) {
    StringBuilder text = new StringBuilder("[");
    for (int i = 0; i < v.length; i++) {
      if (i > 0) text.append(',');
      text.append(v[i]);
    }
    return text.append(']').toString();
  }
}
