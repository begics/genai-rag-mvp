package com.begics.rag.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import tools.jackson.databind.ObjectMapper;

/**
 * Pure-Java measurement helpers and JSON report model for P7 (ANN {@code ef_search} sweep, Matryoshka vector
 * truncation, and permission-filtered recall). Keeps math and report generation testable without Docker.
 */
public final class VectorSearchBenchmark {
  private static final ObjectMapper JSON = new ObjectMapper();

  private VectorSearchBenchmark() {}

  public static float[] truncateAndNormalize(float[] full, int targetDims) {
    if (full == null || full.length == 0) {
      throw new IllegalArgumentException("Full vector must not be empty");
    }
    if (targetDims <= 0 || targetDims > full.length) {
      throw new IllegalArgumentException(
          "targetDims must be between 1 and " + full.length + " (got " + targetDims + ")");
    }
    float[] truncated = new float[targetDims];
    double sum = 0.0;
    for (int i = 0; i < targetDims; i++) {
      truncated[i] = full[i];
      sum += (double) full[i] * full[i];
    }
    double norm = Math.sqrt(sum);
    if (norm == 0.0) {
      return truncated;
    }
    for (int i = 0; i < targetDims; i++) {
      truncated[i] = (float) (truncated[i] / norm);
    }
    return truncated;
  }

  public static double cosineSimilarity(float[] a, float[] b) {
    if (a.length != b.length) {
      throw new IllegalArgumentException("Vectors must have equal length (" + a.length + " vs " + b.length + ")");
    }
    double dot = 0.0;
    double normA = 0.0;
    double normB = 0.0;
    for (int i = 0; i < a.length; i++) {
      dot += (double) a[i] * b[i];
      normA += (double) a[i] * a[i];
      normB += (double) b[i] * b[i];
    }
    if (normA == 0.0 || normB == 0.0) {
      return 0.0;
    }
    return dot / (Math.sqrt(normA) * Math.sqrt(normB));
  }

  public static double recallAtK(List<Long> actual, Collection<Long> expected) {
    if (expected == null || expected.isEmpty()) {
      return 1.0;
    }
    long hits = actual.stream().filter(expected::contains).count();
    return (double) hits / expected.size();
  }

  public static long percentile(List<Long> sortedValues, double p) {
    if (sortedValues == null || sortedValues.isEmpty()) {
      return 0L;
    }
    if (p <= 0.0) {
      return sortedValues.getFirst();
    }
    if (p >= 1.0) {
      return sortedValues.getLast();
    }
    int index = (int) Math.floor((sortedValues.size() - 1) * p);
    return sortedValues.get(Math.min(index, sortedValues.size() - 1));
  }

  public static List<Integer> parseIntList(String csv, List<Integer> defaults) {
    if (csv == null || csv.isBlank()) {
      return List.copyOf(defaults);
    }
    List<Integer> values = new ArrayList<>();
    for (String part : csv.split(",")) {
      String trimmed = part.strip();
      if (trimmed.isEmpty()) {
        continue;
      }
      int value = Integer.parseInt(trimmed);
      if (value <= 0) {
        throw new IllegalArgumentException("Expected positive integer in list, got: " + value);
      }
      values.add(value);
    }
    if (values.isEmpty()) {
      throw new IllegalArgumentException("Integer list must contain at least one value");
    }
    return List.copyOf(values);
  }

  public static List<TruncationMetric> measureTruncation(
      List<float[]> corpus, List<float[]> queries, int topK, List<Integer> targetDimensions) {
    if (corpus.isEmpty() || queries.isEmpty()) {
      throw new IllegalArgumentException("Corpus and queries must not be empty");
    }
    int fullDims = corpus.getFirst().length;
    int effectiveK = Math.min(topK, corpus.size());
    List<Set<Long>> fullTopK = new ArrayList<>(queries.size());
    for (float[] query : queries) {
      fullTopK.add(new HashSet<>(exactTopK(corpus, query, effectiveK)));
    }

    List<TruncationMetric> metrics = new ArrayList<>();
    for (int dims : targetDimensions) {
      if (dims > fullDims) {
        continue;
      }
      List<float[]> truncatedCorpus = new ArrayList<>(corpus.size());
      for (float[] vector : corpus) {
        truncatedCorpus.add(truncateAndNormalize(vector, dims));
      }
      double recallSum = 0.0;
      double recallMin = 1.0;
      for (int q = 0; q < queries.size(); q++) {
        float[] truncatedQuery = truncateAndNormalize(queries.get(q), dims);
        List<Long> actual = exactTopK(truncatedCorpus, truncatedQuery, effectiveK);
        double recall = recallAtK(actual, fullTopK.get(q));
        recallSum += recall;
        recallMin = Math.min(recallMin, recall);
      }
      metrics.add(new TruncationMetric(
          dims, fullDims, (double) dims / fullDims, effectiveK, recallSum / queries.size(), recallMin));
    }
    return List.copyOf(metrics);
  }

  private static List<Long> exactTopK(List<float[]> corpus, float[] query, int k) {
    List<ScoredId> scored = new ArrayList<>(corpus.size());
    for (int i = 0; i < corpus.size(); i++) {
      scored.add(new ScoredId(i, cosineSimilarity(corpus.get(i), query)));
    }
    scored.sort(Comparator.comparingDouble(ScoredId::score).reversed());
    int limit = Math.min(k, scored.size());
    List<Long> ids = new ArrayList<>(limit);
    for (int i = 0; i < limit; i++) {
      ids.add(scored.get(i).id());
    }
    return ids;
  }

  public static AnnMetric summarize(
      String kind, Integer efSearch, int topK, List<Double> recalls, List<Long> latenciesMs,
      int shortResults, int leakCount) {
    List<Long> sorted = new ArrayList<>(latenciesMs);
    sorted.sort(null);
    double mean = recalls.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
    double min = recalls.stream().mapToDouble(Double::doubleValue).min().orElse(0.0);
    return new AnnMetric(
        kind,
        efSearch,
        topK,
        recalls.size(),
        mean,
        min,
        shortResults,
        leakCount,
        percentile(sorted, 0.50),
        percentile(sorted, 0.95));
  }

  public static void writeReport(Path output, BenchmarkReport report) throws IOException {
    Path parent = output.toAbsolutePath().getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    String json = JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report);
    Files.writeString(output, json + System.lineSeparator());
  }

  public static String formatAnnLine(AnnMetric m) {
    String ef = m.efSearch() == null ? "default" : String.valueOf(m.efSearch());
    return String.format(Locale.ROOT,
        "MULTI_WORKSPACE_BENCH kind=%s ef_search=%s recall@%d mean=%.3f min=%.3f short_results=%d/%d"
            + " leaks=%d p50_ms=%d p95_ms=%d",
        m.kind(), ef, m.topK(), m.meanRecall(), m.minRecall(), m.shortResults(), m.queries(),
        m.leakCount(), m.p50Ms(), m.p95Ms());
  }

  public static String formatTruncationLine(TruncationMetric m) {
    return String.format(Locale.ROOT,
        "MULTI_WORKSPACE_TRUNC dims=%d/%d ratio=%.3f recall@%d mean=%.3f min=%.3f",
        m.dimensions(), m.fullDimensions(), m.compressionRatio(), m.topK(), m.meanRecall(), m.minRecall());
  }

  private record ScoredId(long id, double score) {}

  public record AnnMetric(
      String kind,
      Integer efSearch,
      int topK,
      int queries,
      double meanRecall,
      double minRecall,
      int shortResults,
      int leakCount,
      long p50Ms,
      long p95Ms) {}

  public record TruncationMetric(
      int dimensions,
      int fullDimensions,
      double compressionRatio,
      int topK,
      double meanRecall,
      double minRecall) {}

  public record PermissionFilterMetric(
      String kind,
      int topK,
      int queries,
      double filteredMeanRecall,
      double filteredMinRecall,
      double avgUnfilteredInWorkspaceFraction,
      int crossWorkspaceLeaks) {}

  public record BenchmarkReport(
      int workspaces,
      int chunksPerWorkspace,
      int totalChunks,
      int dimensions,
      int topK,
      List<AnnMetric> annSweep,
      List<TruncationMetric> truncation,
      List<PermissionFilterMetric> permissionFilter) {}
}
