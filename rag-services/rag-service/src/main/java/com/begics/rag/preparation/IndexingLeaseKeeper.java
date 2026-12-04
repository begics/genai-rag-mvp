package com.begics.rag.preparation;

import com.begics.rag.store.IndexingJobStore;
import com.begics.rag.store.IndexingJobStore.Claim;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Renews the leases of indexing jobs this instance is processing, so other instances do not reclaim them. */
@Component
public class IndexingLeaseKeeper {
  private static final Logger logger = LoggerFactory.getLogger(IndexingLeaseKeeper.class);
  private final IndexingJobStore jobs;
  private final Set<Claim> active = ConcurrentHashMap.newKeySet();

  public IndexingLeaseKeeper(IndexingJobStore jobs) {
    this.jobs = jobs;
  }

  void hold(Claim claim) {
    active.add(claim);
  }

  void release(Claim claim) {
    active.remove(claim);
  }

  @Scheduled(fixedDelayString = "${rag.indexing.lease-renewal-interval:30s}")
  public void renewLeases() {
    for (Claim claim : active) {
      try {
        if (!jobs.renewLease(claim)) {
          active.remove(claim);
          logger.warn("Indexing job {} attempt {} lost its lease; its remaining writes will be rejected",
              claim.jobId(), claim.attempt());
        }
      } catch (RuntimeException exception) {
        logger.warn("Lease renewal for indexing job {} failed ({})",
            claim.jobId(), exception.getClass().getSimpleName());
      }
    }
  }

  int activeCount() {
    return active.size();
  }
}
