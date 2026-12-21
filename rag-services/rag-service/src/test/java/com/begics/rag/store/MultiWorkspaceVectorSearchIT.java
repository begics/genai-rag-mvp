package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.domain.TextStatistics;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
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
 * vector part of {@link JdbcDocumentStore#search} for on-topic and off-topic queries, and compares it with an exact scan
 * (index scans disabled). It prints recall, result counts and latency as {@code MULTI_WORKSPACE} lines and fails only
 * on a recall far below what retrieval needs. Run with {@code RAG_MULTI_WORKSPACE=1}; tune with
 * {@code RAG_MULTI_WORKSPACE_COUNT} (default 30) and {@code RAG_MULTI_WORKSPACE_CHUNKS} (per workspace, default 600).
 */
@EnabledIfEnvironmentVariable(named = "RAG_MULTI_WORKSPACE", matches = "1")
class MultiWorkspaceVectorSearchIT {
  private static final int DIMENSIONS = 800;
  private static final int TOP = 10;
  private static final int QUERIES_PER_KIND = 20;
  private static final String MODEL = "profile-model";
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();

  private static final String VECTOR_QUERY = """
      select c.id
        from chunks c join documents d on d.id = c.document_id
       where c.embedding is not null and c.embedding_model = ? and d.workspace_id = ?
       order by c.embedding <=> ?::halfvec
       limit ?
      """;

  @Test
  void reportsRecallAndLatencyOfFilteredVectorSearchAcrossWorkspaces() throws Exception {
    int workspaces = Integer.getInteger("workspaces", intFromEnvironment("RAG_MULTI_WORKSPACE_COUNT", 30));
    int perWorkspace = intFromEnvironment("RAG_MULTI_WORKSPACE_CHUNKS", 600);
    var dataSource = MigratedDatabase.reset(POSTGRES, DIMENSIONS);
    var jdbc = new JdbcTemplate(dataSource);
    var writer = new IndexedChunkStore(jdbc);
    var random = new Random(42);

    List<UUID> ids = new ArrayList<>();
    List<float[]> centroids = new ArrayList<>();
    for (int w = 0; w < workspaces; w++) {
      UUID workspace = UUID.randomUUID();
      ids.add(workspace);
      jdbc.update("insert into workspaces(id, name) values (?, ?)", workspace, "Workspace " + w);
      float[] centroid = unit(random);
      centroids.add(centroid);
      for (int start = 0; start < perWorkspace; start += 100) {
        List<String> texts = new ArrayList<>();
        List<float[]> vectors = new ArrayList<>();
        for (int c = start; c < Math.min(perWorkspace, start + 100); c++) {
          texts.add("Workspace " + w + " passage " + c);
          vectors.add(near(centroid, 0.6f, random));
        }
        writer.save(workspace, "doc-" + w + "-" + start + ".txt", texts, vectors, MODEL, null,
            new TextStatistics(texts.size() * 40L, texts.size() * 7L, texts.size()));
      }
    }
    jdbc.execute("analyze");

    System.out.printf(Locale.ROOT, "MULTI_WORKSPACE workspaces=%d chunks_per_workspace=%d total=%d dimensions=%d%n",
        workspaces, perWorkspace, workspaces * perWorkspace, DIMENSIONS);
    double onTopic = measure(dataSource, "on-topic", ids, centroids, random, true);
    double offTopic = measure(dataSource, "off-topic", ids, centroids, random, false);
    explain(dataSource, ids.getFirst(), unit(random));

    assertThat(onTopic).as("recall@%d for queries near the workspace's own topic", TOP).isGreaterThan(0.8);
    assertThat(offTopic).as("recall@%d for queries unrelated to the workspace", TOP).isGreaterThan(0.5);
  }

  private static double measure(javax.sql.DataSource dataSource, String kind, List<UUID> ids, List<float[]> centroids,
      Random random, boolean onTopic) throws Exception {
    List<Double> recalls = new ArrayList<>();
    List<Long> millis = new ArrayList<>();
    int shortResults = 0;
    for (int q = 0; q < QUERIES_PER_KIND; q++) {
      int w = random.nextInt(ids.size());
      float[] query = onTopic ? near(centroids.get(w), 0.5f, random) : unit(random);
      long started = System.nanoTime();
      List<Long> approximate = run(dataSource, ids.get(w), query, false);
      millis.add((System.nanoTime() - started) / 1_000_000);
      Set<Long> exact = new HashSet<>(run(dataSource, ids.get(w), query, true));
      long hits = approximate.stream().filter(exact::contains).count();
      recalls.add(exact.isEmpty() ? 1.0 : (double) hits / exact.size());
      if (approximate.size() < Math.min(TOP, exact.size())) shortResults++;
    }
    millis.sort(null);
    double mean = recalls.stream().mapToDouble(Double::doubleValue).average().orElse(0);
    double min = recalls.stream().mapToDouble(Double::doubleValue).min().orElse(0);
    System.out.printf(Locale.ROOT,
        "MULTI_WORKSPACE kind=%s recall@%d mean=%.3f min=%.3f short_results=%d/%d p50_ms=%d p95_ms=%d%n",
        kind, TOP, mean, min, shortResults, QUERIES_PER_KIND, millis.get(millis.size() / 2),
        millis.get((int) Math.floor(millis.size() * 0.95)));
    return mean;
  }

  /** The vector part of the production search, with the same iterative-scan setting; exact turns index scans off. */
  private static List<Long> run(javax.sql.DataSource dataSource, UUID workspace, float[] query, boolean exact)
      throws Exception {
    try (Connection connection = dataSource.getConnection()) {
      connection.setAutoCommit(false);
      try (Statement statement = connection.createStatement()) {
        statement.execute("set local hnsw.iterative_scan = relaxed_order");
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

  private static float[] unit(Random random) {
    float[] v = new float[DIMENSIONS];
    for (int i = 0; i < v.length; i++) v[i] = (float) random.nextGaussian();
    return normalize(v);
  }

  /** A unit vector at the given mixing weight of noise around {@code centre}. */
  private static float[] near(float[] centre, float noise, Random random) {
    float[] n = unit(random);
    float[] v = new float[DIMENSIONS];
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
