package com.begics.rag.quality;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class QualityEvaluationJob {
  private static final Logger logger = LoggerFactory.getLogger(QualityEvaluationJob.class);

  private final QualityAgentProperties properties;
  private final QualityEvaluationClient client;
  private final InfomaniakQualityJudge judge;

  QualityEvaluationJob(
      QualityAgentProperties properties, QualityEvaluationClient client, InfomaniakQualityJudge judge) {
    this.properties = properties;
    this.client = client;
    this.judge = judge;
  }

  @Scheduled(fixedDelayString = "${rag.quality-agent.poll-interval-ms:60000}")
  void evaluateSamples() {
    if (!properties.enabled()) {
      return;
    }
    List<QualityEvaluationClient.WorkItem> items;
    try {
      items = client.claimBatch();
    } catch (RuntimeException failure) {
      logger.warn("Could not claim quality evaluations ({})", failure.getClass().getSimpleName());
      return;
    }
    for (QualityEvaluationClient.WorkItem item : items) {
      try {
        QualityAssessment assessment = judge.evaluate(item.detail());
        client.complete(item, assessment);
      } catch (RuntimeException failure) {
        try {
          client.fail(item);
        } catch (RuntimeException ignored) {
          logger.warn("Could not mark quality diagnostic {} failed", item.diagnosticId());
        }
        logger.warn("Quality evaluation failed for diagnostic {} ({})",
            item.diagnosticId(), failure.getClass().getSimpleName());
      }
    }
  }
}