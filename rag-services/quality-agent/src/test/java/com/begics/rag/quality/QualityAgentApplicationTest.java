package com.begics.rag.quality;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = "RAG_QUALITY_AGENT_ENABLED=false")
class QualityAgentApplicationTest {
  @Autowired
  private ApplicationContext context;

  @Test
  void startsSafelyWithEvaluationDisabled() {
    assertThat(context.getBeansOfType(InfomaniakQualityJudge.class)).hasSize(1);
    assertThat(context.getBeansOfType(QualityEvaluationClient.class)).hasSize(1);
  }
}