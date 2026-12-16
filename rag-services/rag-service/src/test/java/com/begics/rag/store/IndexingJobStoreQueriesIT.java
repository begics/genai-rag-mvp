package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.domain.IdempotencyConflictException;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import com.begics.rag.testsupport.StoreTestData;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class IndexingJobStoreQueriesIT {
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();

  private JdbcTemplate jdbc;
  private IndexingJobStore jobs;
  private UUID workspace;

  @BeforeEach
  void freshSchema() {
    jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    jobs = new IndexingJobStore(jdbc);
    workspace = StoreTestData.workspace(jdbc, "queries");
  }

  @Test
  void validatesAndExposesTheLeaseDuration() {
    assertThat(new IndexingJobStore(jdbc, Duration.ofSeconds(90)).leaseDuration()).hasSeconds(90);
    for (Duration invalid : new Duration[] {null, Duration.ZERO, Duration.ofSeconds(-1)}) {
      assertThatThrownBy(() -> new IndexingJobStore(jdbc, invalid))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("Indexing lease duration must be positive");
    }
  }

  @Test
  void findsAnIdempotentJobByKeyAndRejectsAChangedRequest() {
    var created = jobs.create(workspace, "a.txt", "key/a.txt", null, "alice", null, "retry-key-1");

    assertThat(jobs.findIdempotent(workspace, "alice", "retry-key-1", "a.txt", "key/a.txt", null))
        .get().extracting(IndexingJobStore.IndexingJob::id).isEqualTo(created.id());
    assertThat(jobs.findIdempotent(workspace, "alice", "other-key", "a.txt", "key/a.txt", null)).isEmpty();
    assertThat(jobs.findIdempotent(workspace, "bob", "retry-key-1", "a.txt", "key/a.txt", null)).isEmpty();
    assertThat(jobs.findIdempotent(workspace, "alice", null, "a.txt", "key/a.txt", null)).isEmpty();
    assertThatThrownBy(() -> jobs.findIdempotent(workspace, "alice", "retry-key-1", "b.txt", "key/b.txt", null))
        .isInstanceOf(IdempotencyConflictException.class);
    assertThatThrownBy(() -> jobs.create(workspace, "b.txt", "key/b.txt", null, "alice", null, "retry-key-1"))
        .isInstanceOf(IdempotencyConflictException.class);
    assertThat(jobs.create(workspace, "a.txt", "key/a.txt", null, "alice", null, "retry-key-1").id())
        .isEqualTo(created.id());
    assertThatThrownBy(() -> jobs.findIdempotent(workspace, "alice", "bad key", "a.txt", "key/a.txt", null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void pagesQueuedJobsOldestFirstAndSkipsExcludedOnes() {
    var first = jobs.create(workspace, "1.txt", null, "one");
    var second = jobs.create(workspace, "2.txt", null, "two");
    var third = jobs.create(workspace, "3.txt", null, "three");
    var processing = jobs.create(workspace, "4.txt", null, "four");
    jobs.claim(processing.id());

    assertThat(jobs.queuedPage(List.of(), 10)).containsExactly(first.id(), second.id(), third.id());
    assertThat(jobs.queuedPage(List.of(first.id()), 10)).containsExactly(second.id(), third.id());
    assertThat(jobs.queuedPage(List.of(), 2)).containsExactly(first.id(), second.id());
    assertThatThrownBy(() -> jobs.queuedPage(null, 5)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> jobs.queuedPage(List.of(), 0)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void reportsTheLatestStatusPerFileAndTheRecentJobs() {
    var old = jobs.create(workspace, "report.pdf", null, "v1");
    jobs.failQueued(old.id(), "  ");
    var latest = jobs.create(workspace, "report.pdf", null, "v2");
    var other = jobs.create(workspace, "notes.txt", null, "n");
    var reembed = jobs.createReembed(workspace, "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01");

    assertThat(jobs.latestFileStatuses(workspace)).extracting(IndexingJobStore.FileIndexingStatus::source)
        .containsExactly("notes.txt", "report.pdf");
    assertThat(jobs.latestFileStatuses(workspace)).filteredOn(status -> status.source().equals("report.pdf"))
        .singleElement().satisfies(status -> assertThat(status.status()).isEqualTo("QUEUED"));
    assertThat(jobs.recent(workspace)).extracting(IndexingJobStore.IndexingJob::id)
        .containsExactlyInAnyOrder(old.id(), latest.id(), other.id(), reembed.id());
    assertThat(jobs.context(reembed.id())).get()
        .satisfies(context -> assertThat(context.traceparent()).isEqualTo("00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"));
    assertThat(jobs.get(old.id())).get().satisfies(failed -> {
      assertThat(failed.status()).isEqualTo("FAILED");
      assertThat(failed.errorMessage()).isEqualTo("Indexing failed; check application logs.");
      assertThat(failed.content()).isNull();
    });
  }

  @Test
  void tracksActiveObjectKeysAndFailsOnlyQueuedJobs() {
    var queued = jobs.create(workspace, "a.txt", "ws/a.txt", null);
    assertThat(jobs.hasActiveObjectKey(workspace, "a.txt")).isTrue();
    assertThat(jobs.hasActiveObjectKey(workspace, "missing.txt")).isFalse();

    assertThat(jobs.failQueued(queued.id(), "Storage unavailable")).isTrue();
    assertThat(jobs.get(queued.id())).get().satisfies(failed -> {
      assertThat(failed.status()).isEqualTo("FAILED");
      assertThat(failed.errorMessage()).isEqualTo("Storage unavailable");
      assertThat(failed.objectKey()).isNull();
    });
    assertThat(jobs.failQueued(queued.id(), "again")).isFalse();
    assertThat(jobs.hasActiveObjectKey(workspace, "a.txt")).isFalse();
  }

  @Test
  void rejectsOnlyJobsAwaitingApprovalWithinTheirWorkspace() {
    var job = jobs.create(workspace, "review.txt", null, "text");
    var claim = jobs.claim(job.id()).orElseThrow();
    jobs.awaitApproval(claim, "content-ref", "[]");

    assertThat(jobs.reject(job.id(), UUID.randomUUID(), "reviewer")).isFalse();
    assertThat(jobs.reject(job.id(), workspace, "reviewer")).isTrue();
    assertThat(jobs.get(job.id())).get().satisfies(rejected -> {
      assertThat(rejected.status()).isEqualTo("REJECTED");
      assertThat(rejected.contentRef()).isNull();
    });
    assertThat(jobs.reject(job.id(), workspace, "reviewer")).isFalse();
  }
}
