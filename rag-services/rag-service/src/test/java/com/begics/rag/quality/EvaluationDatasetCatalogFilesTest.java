package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/** Dataset discovery and loading against synthetic dataset folders. */
class EvaluationDatasetCatalogFilesTest {
  private static final String GOLDEN = "rag-evaluation/src/test/resources/golden/grounding-v1.json";

  @TempDir
  Path root;

  private EvaluationDatasetCatalog catalog() {
    return new EvaluationDatasetCatalog(root, JsonMapper.builder().build());
  }

  private void write(String relative, String content) throws IOException {
    Path path = root.resolve(relative);
    Files.createDirectories(path.getParent());
    Files.writeString(path, content);
  }

  private Map<String, EvaluationDatasetCatalog.DatasetSummary> summaries() {
    return catalog().list().stream().collect(Collectors.toMap(
        EvaluationDatasetCatalog.DatasetSummary::id, Function.identity()));
  }

  @Test
  void marksEveryDatasetUnavailableWhenItsFilesAreMissing() {
    assertThat(catalog().list()).isNotEmpty().noneMatch(EvaluationDatasetCatalog.DatasetSummary::available);
    assertThat(summaries().get("all").available()).isFalse();
    assertThatThrownBy(() -> catalog().load("golden-grounding"))
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("golden-grounding");
  }

  @Test
  void rejectsUnknownDatasets() {
    assertThatThrownBy(() -> catalog().load("nope"))
        .isInstanceOf(IllegalArgumentException.class).hasMessage("Unknown evaluation dataset");
  }

  @Test
  void countsPreparedRecordsAndSumsAvailableDatasetsForAll() throws IOException {
    write("evaluation-cases/synthetic-ragas-records.json", "[{\"a\":1},{\"a\":2},{\"a\":3}]");
    write(GOLDEN, "{\"documents\":[],\"cases\":[{\"id\":\"c1\",\"question\":\"q\",\"rationale\":\"r\"}]}");

    assertThat(summaries().get("synthetic-ragas").questionCount()).isEqualTo(3);
    assertThat(summaries().get("golden-grounding").questionCount()).isEqualTo(1);
    assertThat(summaries().get("all").available()).isTrue();
    assertThat(summaries().get("all").questionCount()).isEqualTo(4);
    assertThat(summaries().get("golden-doj").questionCount()).isEqualTo(-1);
  }

  @Test
  void reportsAnUnreadableQuestionsFileAsUnknown() throws IOException {
    write("evaluation-cases/synthetic-planner-seed.txt", "seed");
    write("evaluation-cases/synthetic-planner-ragas.json", "{ not json");

    assertThat(summaries().get("synthetic-planner").available()).isTrue();
    assertThat(summaries().get("synthetic-planner").questionCount()).isEqualTo(-1);
  }

  @Test
  void loadsRagasQuestionsAndGeneratesIdsForCasesWithoutOne() throws IOException {
    write("evaluation-cases/synthetic-planner-seed.txt", "seed document");
    write("evaluation-cases/synthetic-planner-ragas.json", """
        [{"user_input":"first?","reference":"one","source":"seed.txt"},
         {"id":"  ","user_input":"second?","reference":"two"},
         {"id":"named","user_input":"third?","reference":"three"}]
        """);

    var dataset = catalog().load("synthetic-planner");

    assertThat(dataset.documents()).extracting(EvaluationDatasetCatalog.Document::filename)
        .containsExactly("synthetic-planner-seed.txt");
    assertThat(dataset.questions()).extracting(EvaluationDatasetCatalog.Question::id)
        .containsExactly("case-1", "case-2", "named");
    assertThat(dataset.questions().get(0).expectedSource()).isEqualTo("seed.txt");
    assertThat(dataset.questions().get(1).expectedSource()).isNull();
    assertThat(dataset.sha256()).hasSize(64);
    assertThat(summaries().get("synthetic-planner").questionCount()).isEqualTo(3);
  }

  @Test
  void loadsGoldenCorporaFromTheCorpusWrapperOrTheTopLevel() throws IOException {
    write(GOLDEN, """
        {"corpus":{"documents":[{"id":"doc-1","content":"alpha"}],
                   "cases":[{"id":"c1","question":"q1","rationale":"r1","negative":true,"required":["x","y"]},
                            {"id":"c2","question":"q2","rationale":"r2"}]}}
        """);
    var wrapped = catalog().load("golden-grounding");
    assertThat(wrapped.documents()).extracting(EvaluationDatasetCatalog.Document::filename)
        .containsExactly("doc-1.txt");
    assertThat(wrapped.documents().get(0).contentType()).isEqualTo("text/plain");
    assertThat(wrapped.questions().get(0).negative()).isTrue();
    assertThat(wrapped.questions().get(0).required()).containsExactly("x", "y");
    assertThat(wrapped.questions().get(1).negative()).isFalse();

    write(GOLDEN, """
        {"documents":[{"id":"doc-2","content":"beta"}],
         "cases":[{"id":"c3","question":"q3","rationale":"r3"}]}
        """);
    var flat = catalog().load("golden-grounding");
    assertThat(flat.documents()).extracting(EvaluationDatasetCatalog.Document::filename)
        .containsExactly("doc-2.txt");
    assertThat(flat.questions()).extracting(EvaluationDatasetCatalog.Question::id).containsExactly("c3");
  }

  @Test
  void loadsPreparedRecordsIntoTheChecksum() throws IOException {
    write("evaluation-cases/synthetic-ragas-records.json", "[{\"a\":1}]");
    String first = catalog().load("synthetic-ragas").sha256();
    write("evaluation-cases/synthetic-ragas-records.json", "[{\"a\":2}]");

    assertThat(catalog().load("synthetic-ragas").sha256()).isNotEqualTo(first);
  }

  @Test
  void loadsTheBundledHsluDatasetTogetherWithItsErrorCases() {
    var bundled = new EvaluationDatasetCatalog(Path.of("..", "..", "tests"), JsonMapper.builder().build());

    var dataset = bundled.load("hslu-rag");

    assertThat(dataset.documents()).hasSize(9);
    assertThat(dataset.questions()).isNotEmpty();
    assertThat(bundled.load("golden-doj").questions()).isNotEmpty();
    assertThat(bundled.load("golden-hslu-cas").questions()).isNotEmpty();
    assertThat(bundled.list()).filteredOn(EvaluationDatasetCatalog.DatasetSummary::available)
        .allSatisfy(summary -> assertThat(summary.questionCount()).as(summary.id()).isPositive());
  }
}
