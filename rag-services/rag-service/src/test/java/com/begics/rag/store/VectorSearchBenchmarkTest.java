package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import com.begics.rag.store.VectorSearchBenchmark.AnnMetric;
import com.begics.rag.store.VectorSearchBenchmark.BenchmarkReport;
import com.begics.rag.store.VectorSearchBenchmark.PermissionFilterMetric;
import com.begics.rag.store.VectorSearchBenchmark.TruncationMetric;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VectorSearchBenchmarkTest {
  @TempDir
  Path tempDir;

  @Test
  void truncatesPrefixAndRenormalizesToUnitLength() {
    float[] full = {3f, 4f, 12f, 0f};
    float[] truncated = VectorSearchBenchmark.truncateAndNormalize(full, 2);

    assertThat(truncated).hasSize(2);
    assertThat(truncated[0]).isCloseTo(0.6f, within(1e-6f));
    assertThat(truncated[1]).isCloseTo(0.8f, within(1e-6f));
    assertThat(VectorSearchBenchmark.cosineSimilarity(truncated, truncated)).isCloseTo(1.0, within(1e-6));
  }

  @Test
  void rejectsInvalidTruncationDimensions() {
    assertThatThrownBy(() -> VectorSearchBenchmark.truncateAndNormalize(new float[] {1f, 2f}, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> VectorSearchBenchmark.truncateAndNormalize(new float[] {1f, 2f}, 3))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void computesRecallAndPercentiles() {
    assertThat(VectorSearchBenchmark.recallAtK(List.of(1L, 2L, 3L), Set.of(2L, 3L, 4L, 5L)))
        .isCloseTo(0.5, within(1e-9));
    assertThat(VectorSearchBenchmark.recallAtK(List.of(1L), Set.of())).isEqualTo(1.0);
    assertThat(VectorSearchBenchmark.percentile(List.of(5L, 10L, 20L, 40L, 100L), 0.50)).isEqualTo(20L);
    assertThat(VectorSearchBenchmark.percentile(List.of(5L, 10L, 20L, 40L, 100L), 0.95)).isEqualTo(40L);
    assertThat(VectorSearchBenchmark.percentile(List.of(), 0.50)).isZero();
  }

  @Test
  void parsesPositiveIntegerListsAndFallsBackToDefaults() {
    assertThat(VectorSearchBenchmark.parseIntList("", List.of(10, 40))).containsExactly(10, 40);
    assertThat(VectorSearchBenchmark.parseIntList(" 16, 64 , 128 ", List.of(10))).containsExactly(16, 64, 128);
    assertThatThrownBy(() -> VectorSearchBenchmark.parseIntList("10,-5", List.of(10)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void measuresTruncationAgainstFullDimensionExactTopK() {
    Random random = new Random(7);
    List<float[]> corpus = new ArrayList<>();
    for (int i = 0; i < 40; i++) {
      corpus.add(randomUnit(random, 64));
    }
    List<float[]> queries = List.of(randomUnit(random, 64), randomUnit(random, 64), randomUnit(random, 64));

    List<TruncationMetric> metrics = VectorSearchBenchmark.measureTruncation(
        corpus, queries, 5, List.of(16, 32, 64, 128));

    assertThat(metrics).hasSize(3);
    assertThat(metrics.get(0).dimensions()).isEqualTo(16);
    assertThat(metrics.get(0).meanRecall()).isBetween(0.0, 1.0);
    assertThat(metrics.get(1).dimensions()).isEqualTo(32);
    assertThat(metrics.get(1).meanRecall()).isBetween(0.0, 1.0);
    assertThat(metrics.get(2).dimensions()).isEqualTo(64);
    assertThat(metrics.get(2).meanRecall()).isCloseTo(1.0, within(1e-9));
    assertThat(metrics.get(2).compressionRatio()).isCloseTo(1.0, within(1e-9));
  }

  @Test
  void writesStructuredJsonBenchmarkReport() throws Exception {
    AnnMetric ann = VectorSearchBenchmark.summarize(
        "on-topic", 40, 10, List.of(0.9, 1.0), List.of(4L, 12L), 0, 0);
    TruncationMetric trunc = new TruncationMetric(512, 800, 0.64, 10, 0.85, 0.70);
    PermissionFilterMetric perm = new PermissionFilterMetric("on-topic", 10, 20, 0.95, 0.80, 0.30, 0);
    BenchmarkReport report = new BenchmarkReport(
        30, 600, 18_000, 800, 10, List.of(ann), List.of(trunc), List.of(perm));

    Path output = tempDir.resolve("nested/vector-search-benchmark-report.json");
    VectorSearchBenchmark.writeReport(output, report);

    String json = Files.readString(output);
    assertThat(json)
        .contains("\"annSweep\"")
        .contains("\"efSearch\" : 40")
        .contains("\"truncation\"")
        .contains("\"compressionRatio\" : 0.64")
        .contains("\"permissionFilter\"")
        .contains("\"crossWorkspaceLeaks\" : 0");
    assertThat(VectorSearchBenchmark.formatAnnLine(ann))
        .contains("MULTI_WORKSPACE_BENCH")
        .contains("ef_search=40")
        .contains("leaks=0");
    assertThat(VectorSearchBenchmark.formatTruncationLine(trunc))
        .contains("MULTI_WORKSPACE_TRUNC")
        .contains("dims=512/800");
  }

  private static float[] randomUnit(Random random, int dims) {
    float[] v = new float[dims];
    double sum = 0.0;
    for (int i = 0; i < dims; i++) {
      v[i] = (float) random.nextGaussian();
      sum += (double) v[i] * v[i];
    }
    float norm = (float) Math.sqrt(sum);
    for (int i = 0; i < dims; i++) {
      v[i] /= norm;
    }
    return v;
  }
}
