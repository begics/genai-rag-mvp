package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class EvaluationDatasetCatalogTest {
  @Test
  void includesExpectedAnswersInFingerprint() {
    var catalog = new EvaluationDatasetCatalog(Path.of("."), JsonMapper.builder().build());
    var empty = java.util.List.<String>of();
    java.util.function.Function<String, String> hash = reference -> catalog.fingerprint("a",
        EvaluationDatasetCatalog.Mode.RAGAS, java.util.List.of(),
        java.util.List.of(new EvaluationDatasetCatalog.Question("1", "fee?", reference, null, false, empty)),
        java.util.List.of());
    assertThat(hash.apply("100")).isNotEqualTo(hash.apply("200"));
  }

  @Test
  void listsReusableRagasAndGoldenDatasets() {
    EvaluationDatasetCatalog catalog = new EvaluationDatasetCatalog(
        Path.of("..", "..", "tests"), JsonMapper.builder().build());

    assertThat(catalog.list())
        .extracting(EvaluationDatasetCatalog.DatasetSummary::id)
        .contains("hslu-rag", "synthetic-planner", "synthetic-epstein", "synthetic-ragas",
            "golden-grounding", "golden-doj", "golden-hslu-cas", "all");
    assertThat(catalog.list()).filteredOn(EvaluationDatasetCatalog.DatasetSummary::available)
        .extracting(EvaluationDatasetCatalog.DatasetSummary::id)
        .contains("hslu-rag", "synthetic-planner", "synthetic-ragas",
            "golden-grounding", "golden-doj", "golden-hslu-cas", "all");
  }

  @Test
  void convertsGoldenCasesIntoLiveQuestionsWithDocuments() {
    EvaluationDatasetCatalog catalog = new EvaluationDatasetCatalog(
        Path.of("..", "..", "tests"), JsonMapper.builder().build());

    EvaluationDatasetCatalog.LoadedDataset dataset = catalog.load("golden-grounding");

    assertThat(dataset.questions()).hasSizeGreaterThanOrEqualTo(200);
    assertThat(dataset.documents()).isNotEmpty();
    assertThat(dataset.sha256()).hasSize(64);
  }

  @Test
  void loadsPreparedRagasRecordsWithoutAWorkspaceCollector() {
    EvaluationDatasetCatalog catalog = new EvaluationDatasetCatalog(
        Path.of("..", "..", "tests"), JsonMapper.builder().build());

    EvaluationDatasetCatalog.LoadedDataset dataset = catalog.load("synthetic-ragas");

    assertThat(dataset.preparedRecords()).hasSize(2);
    assertThat(dataset.questions()).isEmpty();
  }
}
