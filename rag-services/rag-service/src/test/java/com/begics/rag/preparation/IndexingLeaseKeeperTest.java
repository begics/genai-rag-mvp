package com.begics.rag.preparation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.store.IndexingJobStore;
import com.begics.rag.store.IndexingJobStore.Claim;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IndexingLeaseKeeperTest {
  private final IndexingJobStore jobs = mock(IndexingJobStore.class);
  private final IndexingLeaseKeeper keeper = new IndexingLeaseKeeper(jobs);

  @Test
  void renewsHeldLeasesAndStopsRenewingReleasedOrLostOnes() {
    Claim kept = new Claim(UUID.randomUUID(), 1);
    Claim lost = new Claim(UUID.randomUUID(), 2);
    Claim released = new Claim(UUID.randomUUID(), 1);
    when(jobs.renewLease(kept)).thenReturn(true);
    when(jobs.renewLease(lost)).thenReturn(false);
    keeper.hold(kept);
    keeper.hold(lost);
    keeper.hold(released);
    keeper.release(released);

    keeper.renewLeases();
    keeper.renewLeases();

    verify(jobs, times(2)).renewLease(kept);
    verify(jobs, times(1)).renewLease(lost);
    verify(jobs, times(0)).renewLease(released);
    assertThat(keeper.activeCount()).isEqualTo(1);
  }

  @Test
  void keepsTheClaimWhenRenewalFailsTransiently() {
    Claim claim = new Claim(UUID.randomUUID(), 1);
    when(jobs.renewLease(claim)).thenThrow(new IllegalStateException("database unavailable")).thenReturn(true);
    keeper.hold(claim);

    keeper.renewLeases();
    keeper.renewLeases();

    verify(jobs, times(2)).renewLease(claim);
    assertThat(keeper.activeCount()).isEqualTo(1);
  }
}
