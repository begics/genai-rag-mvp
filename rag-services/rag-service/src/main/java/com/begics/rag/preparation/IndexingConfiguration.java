package com.begics.rag.preparation;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.RejectedExecutionException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
@EnableAsync
@EnableScheduling
public class IndexingConfiguration {
  @Bean("indexingTaskExecutor")
  // A bounded platform pool (not virtual threads) caps concurrent DB and provider load and exposes queue metrics.
  ThreadPoolTaskExecutor indexingTaskExecutor(MeterRegistry meters,
      @Value("${rag.indexing.worker-threads:2}") int workerThreads,
      @Value("${rag.indexing.queue-capacity:100}") int queueCapacity,
      @Value("${spring.datasource.hikari.maximum-pool-size:20}") int poolSize) {
    if (poolSize <= workerThreads) {
      throw new IllegalStateException("RAG_DB_POOL_MAX_SIZE must exceed RAG_INDEXING_WORKER_THREADS");
    }
    if (workerThreads < 1 || queueCapacity < 1) {
      throw new IllegalStateException("Indexing worker-threads and queue-capacity must be positive");
    }
    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(workerThreads);
    executor.setMaxPoolSize(workerThreads);
    executor.setQueueCapacity(queueCapacity);
    executor.setThreadNamePrefix("document-index-");
    executor.setWaitForTasksToCompleteOnShutdown(true);
    executor.setAwaitTerminationSeconds(30);
    executor.setRejectedExecutionHandler((task, threadPool) -> {
      Counter.builder("rag.indexing.executor.rejected").register(meters).increment();
      throw new RejectedExecutionException("Indexing worker queue is full or shutting down");
    });
    Gauge.builder("rag.indexing.executor.active", executor,
        pool -> pool.getThreadPoolExecutor().getActiveCount()).register(meters);
    Gauge.builder("rag.indexing.executor.queued", executor,
        pool -> pool.getThreadPoolExecutor().getQueue().size()).register(meters);
    Gauge.builder("rag.indexing.executor.queue.capacity", executor,
        pool -> pool.getThreadPoolExecutor().getQueue().remainingCapacity()).register(meters);
    return executor;
  }
}
