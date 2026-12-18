package com.begics.rag.preparation.scholarly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class PaperIdsTest {
  @ParameterizedTest
  @CsvSource({
      "1706.03762, 1706.03762, 2017",
      "1706.03762v7, 1706.03762, 2017",
      "arXiv:1706.03762, 1706.03762, 2017",
      "  ARXIV:2401.01234v2 , 2401.01234, 2024",
      "https://arxiv.org/abs/2401.01234, 2401.01234, 2024",
      "https://arxiv.org/pdf/2401.01234v3.pdf, 2401.01234, 2024",
      "http://export.arxiv.org/abs/0704.0001, 0704.0001, 2007",
      "1412.9999, 1412.9999, 2014",
      "hep-th/9901001, hep-th/9901001, 1999",
      "hep-th/9901001v2, hep-th/9901001, 1999",
      "math.GT/0309136, math.GT/0309136, 2003",
      "cond-mat/0102536v1, cond-mat/0102536, 2001",
      "astro-ph/0703999, astro-ph/0703999, 2007"})
  void normalisesArxivIdentifiersToTheVersionlessId(String input, String id, int year) {
    assertThat(PaperIds.arxiv(input)).isEqualTo(new PaperIds.ArxivId(id, year));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "", "   ", "1706.0376", "1713.03762", "0703.0001", "1501.0001", "1412.00001", "2401.01234v",
      "hep-th/9913001", "hep-th/0801001", "HEP-TH/9901001", "../../etc/passwd", "1706.03762?x=1",
      "1706.03762/../x", "https://evil.example/abs/1706.03762", "1706.03762 1706.03763"})
  void refusesAnythingElse(String input) {
    assertThatThrownBy(() -> PaperIds.arxiv(input))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
  }

  @ParameterizedTest
  @CsvSource({
      "10.1038/nature12373, 10.1038/nature12373",
      "  DOI:10.1038/NATURE12373 , 10.1038/nature12373",
      "https://doi.org/10.1371/journal.pone.0000308, 10.1371/journal.pone.0000308",
      "http://dx.doi.org/10.1002/(SICI)1097-4571(199806)49:8<693::AID-ASI4>3.0.CO;2-0, "
          + "10.1002/(sici)1097-4571(199806)49:8<693::aid-asi4>3.0.co;2-0"})
  void normalisesDois(String input, String doi) {
    assertThat(PaperIds.doi(input)).isEqualTo(doi);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "nature12373", "10.12/x", "10.1038/", "10.1038/has space", "10.1038/x\ny",
      "https://evil.example/10.1038/x"})
  void refusesInvalidDois(String input) {
    assertThatThrownBy(() -> PaperIds.doi(input)).isInstanceOf(ResponseStatusException.class);
  }

  @org.junit.jupiter.api.Test
  void refusesOverlongDois() {
    assertThatThrownBy(() -> PaperIds.doi("10.1038/" + "a".repeat(281))).isInstanceOf(ResponseStatusException.class);
  }

  @org.junit.jupiter.api.Test
  void recognisesArxivDoisSoThePaperIsImportedFromArxiv() {
    assertThat(PaperIds.arxivFromDoi(PaperIds.doi("https://doi.org/10.48550/arXiv.1706.03762")))
        .contains(new PaperIds.ArxivId("1706.03762", 2017));
    assertThat(PaperIds.arxivFromDoi("10.48550/arxiv.not-an-id")).isEmpty();
    assertThat(PaperIds.arxivFromDoi("10.1038/nature12373")).isEmpty();
  }
}
