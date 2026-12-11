package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class QualityAssessmentParserTest {
  private final tools.jackson.databind.ObjectMapper mapper = JsonMapper.builder().build();

  @Test
  void parsesOnlyBoundedScoresAndAggregateTokenUsage() {
    var response = mapper.readTree("""
        {"choices":[{"message":{"content":"{\\"relevance\\":4,\\"groundedness\\":3,\\"citation_support\\":2,\\"concern\\":\\"CITATION_MISMATCH\\"}"}}],"usage":{"prompt_tokens":120,"completion_tokens":24}}
        """);

    QualityAssessment assessment = QualityAssessmentParser.parse(response, mapper);

    assertThat(assessment.relevance()).isEqualTo(4);
    assertThat(assessment.groundedness()).isEqualTo(3);
    assertThat(assessment.citationSupport()).isEqualTo(2);
    assertThat(assessment.concern()).isEqualTo("CITATION_MISMATCH");
    assertThat(assessment.inputTokens()).isEqualTo(120);
    assertThat(assessment.outputTokens()).isEqualTo(24);
  }

  @Test
  void rejectsOutOfRangeScoresAndUnrecognizedCategories() {
    var response = mapper.readTree("""
        {"choices":[{"message":{"content":"{\\"relevance\\":5,\\"groundedness\\":3,\\"citation_support\\":2,\\"concern\\":\\"UNKNOWN\\"}"}}]}
        """);

    assertThatThrownBy(() -> QualityAssessmentParser.parse(response, mapper))
        .isInstanceOf(IllegalArgumentException.class);
  }
}