package com.begics.rag.preparation;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;

class IndexingJobRecoveryTest {
  @Test
  void resumesPendingJobsWhenTheApplicationIsReady() {
    IndexingJobService jobs = mock(IndexingJobService.class);

    new IndexingJobRecovery(jobs).resumePendingJobs();

    verify(jobs).recoverPendingJobs();
  }
}
