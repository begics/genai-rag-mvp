package com.begics.rag.preparation;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class IndexingConfigurationTest {
  @Test
  void reservesDatabaseCapacityOutsideIndexing() {
    new ApplicationContextRunner()
        .withUserConfiguration(IndexingConfiguration.class)
        .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
        .withPropertyValues("rag.indexing.worker-threads=3", "spring.datasource.hikari.maximum-pool-size=3")
        .run(context -> assertThat(context.getStartupFailure()).hasRootCauseMessage(
            "RAG_DB_POOL_MAX_SIZE must exceed RAG_INDEXING_WORKER_THREADS"));
  }

  @Test
  void executorUsesConfiguredWorkerAndQueueLimits() {
    new ApplicationContextRunner()
        .withUserConfiguration(IndexingConfiguration.class)
        .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
        .withPropertyValues("rag.indexing.worker-threads=3", "rag.indexing.queue-capacity=7")
        .run(context -> {
          ThreadPoolTaskExecutor executor = context.getBean("indexingTaskExecutor", ThreadPoolTaskExecutor.class);
          assertThat(executor.getMaxPoolSize()).isEqualTo(3);
          assertThat(executor.getThreadPoolExecutor().getQueue().remainingCapacity()).isEqualTo(7);
        });
  }

  @Test
  void environmentVariablesOverrideApplicationDefaults() throws Exception {
    MockEnvironment environment = new MockEnvironment();
    for (var source : new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))) {
      environment.getPropertySources().addLast(source);
    }
    environment.setProperty("RAG_INDEXING_WORKER_THREADS", "3");
    environment.setProperty("RAG_INDEXING_QUEUE_CAPACITY", "7");
    assertThat(environment.getProperty("rag.indexing.worker-threads", Integer.class)).isEqualTo(3);
    assertThat(environment.getProperty("rag.indexing.queue-capacity", Integer.class)).isEqualTo(7);
  }
}
