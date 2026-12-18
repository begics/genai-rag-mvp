package com.begics.rag.store;

import com.begics.rag.domain.IdempotencyConflictException;
import com.begics.rag.domain.IdempotencyKeys;
import com.begics.rag.domain.DocumentLayout;
import com.begics.rag.observability.UsageContext;
import com.begics.rag.observability.BudgetUserContext;
import com.begics.rag.observability.JobContext;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class IndexingJobStore {
  /** Processing attempts a job gets before it is dead-lettered; the recovery SQL below uses the same number. */
  public static final int MAX_PROCESSING_ATTEMPTS = 4;
  private static final tools.jackson.databind.ObjectMapper JSON = new tools.jackson.databind.ObjectMapper();
  private static final tools.jackson.core.type.TypeReference<List<DocumentLayout.PageSpan>> PAGE_SPANS =
      new tools.jackson.core.type.TypeReference<>() {};
  private static final String SELECT_JOB = """
      select j.id, j.source, j.object_key, j.content, j.status, j.stage, j.chunk_count,
             j.error_message, j.job_type, j.workspace_id, j.review_findings::text,
             j.screened_at, j.submitted_by, j.reviewed_by, j.reviewed_at,
             j.indexed_document_id, j.indexed_at, u.uploaded_by, u.uploaded_at, j.traceparent,
             j.attempt_count, j.next_attempt_at, j.content_ref, j.chunks_ref,
             case when j.status = 'PROCESSING' then j.progress_done end,
             case when j.status = 'PROCESSING' then j.progress_total end,
             case when j.status = 'PROCESSING' and j.stage_started_at is not null
                  then (extract(epoch from clock_timestamp() - j.stage_started_at) * 1000)::bigint end
        from indexing_jobs j
        left join uploaded_objects u on u.object_key = j.source and u.workspace_id = j.workspace_id
      """;
  static final Duration DEFAULT_LEASE_DURATION = Duration.ofMinutes(2);
  private final JdbcTemplate jdbc;
  private final Duration leaseDuration;

  public IndexingJobStore(JdbcTemplate jdbc) {
    this(jdbc, DEFAULT_LEASE_DURATION);
  }

  @Autowired
  public IndexingJobStore(
      JdbcTemplate jdbc, @Value("${rag.indexing.lease-duration:2m}") Duration leaseDuration) {
    if (leaseDuration == null || leaseDuration.isNegative() || leaseDuration.isZero()) {
      throw new IllegalArgumentException("Indexing lease duration must be positive");
    }
    this.jdbc = jdbc;
    this.leaseDuration = leaseDuration;
  }

  public Duration leaseDuration() {
    return leaseDuration;
  }

  /**
   * Holds the stored object's lock until the current transaction ends. Deleting a file takes the same lock, so a
   * screening request and a delete of the same file cannot interleave whoever made them.
   */
  public void lockObjectKey(String objectKey) {
    jdbc.queryForObject("select pg_advisory_xact_lock(hashtextextended(?, 1))::text", String.class,
        "object:" + objectKey);
  }

  /**
   * Creates a screening job for a stored file under the file's lock. A delete that committed first has left a
   * pending deletion behind (the object itself is removed after commit), so the request is refused instead of
   * creating a job that would fail on a missing file; {@code requireStored} then checks the object itself. A delete
   * that comes second waits for this commit and then sees the active job. The job is dispatched after commit.
   */
  public IndexingJob createForStoredObject(UUID workspaceId, String objectKey, String submittedBy,
      String traceparent, String idempotencyKey, Runnable requireStored) {
    var transactions = new org.springframework.transaction.support.TransactionTemplate(
        new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
    return transactions.execute(status -> {
      lockObjectKey(objectKey);
      Boolean pending = jdbc.queryForObject(
          "select exists(select 1 from pending_object_deletions where object_key = ?)", Boolean.class, objectKey);
      if (Boolean.TRUE.equals(pending)) {
        throw new org.springframework.web.server.ResponseStatusException(
            org.springframework.http.HttpStatus.CONFLICT,
            "This file is being deleted or is still uploading. Refresh the file list, then try again.");
      }
      requireStored.run();
      return create(workspaceId, objectKey, objectKey, null, submittedBy, traceparent, idempotencyKey);
    });
  }

  public IndexingJob create(UUID workspaceId, String source, String objectKey, String content) {
    return create(workspaceId, source, objectKey, content, "system");
  }

  public IndexingJob create(
      UUID workspaceId, String source, String objectKey, String content, String submittedBy) {
    return create(workspaceId, source, objectKey, content, submittedBy, null, null);
  }

  public IndexingJob create(
      UUID workspaceId, String source, String objectKey, String content,
      String submittedBy, String traceparent, String idempotencyKey) {
    String keyHash = IdempotencyKeys.hash(idempotencyKey);
    String fingerprint = requestFingerprint(source, objectKey, content, keyHash);
    UUID id = UUID.randomUUID();
    UsageContext usage = UsageContext.current();
    int inserted = jdbc.update("""
        insert into indexing_jobs(
          id, source, object_key, content, status, stage, workspace_id, submitted_by,
          review_required, traceparent, idempotency_key_hash, request_fingerprint, usage_run_id, usage_suite,
          budget_user_subject)
        values (?, ?, ?, ?, 'QUEUED', 'QUEUED', ?, ?, true, ?, ?, ?, ?, ?, ?)
        on conflict (workspace_id, submitted_by, idempotency_key_hash)
          where idempotency_key_hash is not null do nothing
        """, id, source, objectKey, content, workspaceId, submittedBy, traceparent, keyHash, fingerprint,
        usage == null ? null : usage.runId(), usage == null ? null : usage.suite(), BudgetUserContext.current());
    if (inserted == 0) {
      var existing = jdbc.query("""
          select id, request_fingerprint from indexing_jobs
           where workspace_id = ? and submitted_by = ? and idempotency_key_hash = ?
          """, (rs, row) -> new IdempotentJob(
              rs.getObject("id", UUID.class), rs.getString("request_fingerprint")),
          workspaceId, submittedBy, keyHash).stream().findFirst()
          .orElseThrow(() -> new IllegalStateException("Idempotent indexing job could not be loaded"));
      if (!fingerprint.equals(existing.fingerprint())) {
        throw new IdempotencyConflictException();
      }
      id = existing.id();
    }
    return get(id).orElseThrow(() -> new IllegalStateException("Created indexing job could not be loaded"));
  }

  public Optional<IndexingJob> findIdempotent(
      UUID workspaceId, String submittedBy, String idempotencyKey,
      String source, String objectKey, String content) {
    String keyHash = IdempotencyKeys.hash(idempotencyKey);
    if (keyHash == null) {
      return Optional.empty();
    }
    String fingerprint = requestFingerprint(source, objectKey, content, keyHash);
    return jdbc.query("""
        select id, request_fingerprint from indexing_jobs
         where workspace_id = ? and submitted_by = ? and idempotency_key_hash = ?
        """, (rs, row) -> new IdempotentJob(
            rs.getObject("id", UUID.class), rs.getString("request_fingerprint")),
        workspaceId, submittedBy, keyHash).stream().findFirst().map(existing -> {
          if (!fingerprint.equals(existing.fingerprint())) {
            throw new IdempotencyConflictException();
          }
          return get(existing.id()).orElseThrow(
              () -> new IllegalStateException("Idempotent indexing job could not be loaded"));
        });
  }

  private static String requestFingerprint(String source, String objectKey, String content, String keyHash) {
    return keyHash == null ? null : IdempotencyKeys.fingerprint("INDEX", source, objectKey, content);
  }

  public IndexingJob createReembed(UUID workspaceId) {
    return createReembed(workspaceId, null);
  }

  public IndexingJob createReembed(UUID workspaceId, String traceparent) {
    UUID id = UUID.randomUUID();
    UsageContext usage = UsageContext.current();
    jdbc.update("""
        insert into indexing_jobs(id, source, job_type, status, stage, workspace_id, traceparent,
                                  usage_run_id, usage_suite, budget_user_subject)
        values (?, 'embedding-reindex', 'REEMBED', 'QUEUED', 'QUEUED', ?, ?, ?, ?, ?)
        """, id, workspaceId, traceparent,
        usage == null ? null : usage.runId(), usage == null ? null : usage.suite(), BudgetUserContext.current());
    return get(id).orElseThrow(() -> new IllegalStateException("Created re-embedding job could not be loaded"));
  }

  public Optional<IndexingJob> get(UUID id) {
    return jdbc.query(SELECT_JOB + " where j.id = ?", IndexingJobStore::mapJob, id).stream().findFirst();
  }

  public Optional<JobContext> context(UUID id) {
    return jdbc.query("""
        select traceparent, budget_user_subject, usage_run_id, usage_suite from indexing_jobs where id = ?
        """, (rs, row) -> {
          UUID usageRun = rs.getObject("usage_run_id", UUID.class);
          return new JobContext(rs.getString("traceparent"), rs.getString("budget_user_subject"),
              usageRun == null ? null : new UsageContext(usageRun, rs.getString("usage_suite")));
        }, id).stream().findFirst();
  }

  public Optional<IndexingJob> get(UUID id, UUID workspaceId) {
    return jdbc.query(SELECT_JOB + " where j.id = ? and j.workspace_id = ?",
        IndexingJobStore::mapJob, id, workspaceId).stream().findFirst();
  }

  public List<IndexingJob> recent(UUID workspaceId) {
    return jdbc.query(SELECT_JOB + """
         where j.workspace_id = ?
           and (j.status = 'AWAITING_APPROVAL'
                or j.id in (select recent.id from indexing_jobs recent
                             where recent.workspace_id = j.workspace_id
                             order by recent.updated_at desc, recent.created_at desc limit 20))
         order by j.updated_at desc, j.created_at desc
        """, IndexingJobStore::mapJob, workspaceId);
  }

  public List<FileIndexingStatus> latestFileStatuses(UUID workspaceId) {
    return jdbc.query("""
         select source, status, stage, error_message
           from indexing_jobs
          where id in (
           select distinct on (source) id
             from indexing_jobs
            where workspace_id = ? and job_type = 'INDEX'
            order by source, created_at desc, id desc
         )
         order by source
        """, (rs, row) -> new FileIndexingStatus(
            rs.getString("source"), rs.getString("status"), Stage.valueOf(rs.getString("stage")),
            rs.getString("error_message")), workspaceId);
  }

  public boolean hasActiveObjectKey(UUID workspaceId, String objectKey) {
    return Boolean.TRUE.equals(jdbc.queryForObject("""
        select exists (select 1 from indexing_jobs
                        where workspace_id = ? and source = ?
                          and status in ('QUEUED', 'PROCESSING', 'RETRY_WAIT', 'AWAITING_APPROVAL'))
        """, Boolean.class, workspaceId, objectKey));
  }

  public List<UUID> queuedPage(List<UUID> excludedIds, int limit) {
    if (excludedIds == null || limit < 1) {
      throw new IllegalArgumentException("Queued-job exclusions must be provided and page size must be positive");
    }
    StringBuilder sql = new StringBuilder(
        "select id from indexing_jobs where (status = 'QUEUED' "
            + "or (status = 'RETRY_WAIT' and next_attempt_at <= now())) ");
    List<Object> parameters = new java.util.ArrayList<>();
    if (!excludedIds.isEmpty()) {
      sql.append("and id not in (")
          .append(String.join(",", java.util.Collections.nCopies(excludedIds.size(), "?")))
          .append(") ");
      parameters.addAll(excludedIds);
    }
    sql.append("order by created_at, id limit ?");
    parameters.add(limit);
    return jdbc.query(sql.toString(), (rs, row) -> rs.getObject(1, UUID.class), parameters.toArray());
  }

  /**
   * Requeues (or fails, for interrupted transcriptions) PROCESSING jobs whose lease has expired, so a
   * running instance's in-flight jobs are never taken over during a rolling restart.
   */
  public int recoverExpiredLeases() {
    int failed = jdbc.update("""
        update indexing_jobs
           set status = 'FAILED',
               error_message = 'Application restarted during Whisper transcription. Re-index the file to retry.',
               object_key = null, content = null, content_ref = null, chunks_ref = null,
               lease_expires_at = null, updated_at = now()
         where id in (select id from indexing_jobs
           where status = 'PROCESSING' and stage = 'TRANSCRIBING'
             and (lease_expires_at is null or lease_expires_at < now())
           for update skip locked)
        """);
    int requeued = jdbc.update("""
        update indexing_jobs
           set status = case when attempt_count >= 4 then 'DEAD_LETTER' else 'QUEUED' end,
               stage = case when attempt_count >= 4 then 'DEAD_LETTER' else 'QUEUED' end,
               error_message = case when attempt_count >= 4
                 then 'Processing was interrupted too many times; job moved to the dead-letter queue.'
                 else error_message end,
               object_key = case when attempt_count >= 4 then null else object_key end,
               content = case when attempt_count >= 4 then null else content end,
               content_ref = case when attempt_count >= 4 then null else content_ref end,
               chunks_ref = case when attempt_count >= 4 then null else chunks_ref end,
               lease_expires_at = null, updated_at = now()
         where id in (select id from indexing_jobs
           where status = 'PROCESSING' and stage <> 'TRANSCRIBING'
             and (lease_expires_at is null or lease_expires_at < now())
           for update skip locked)
        """);
    return failed + requeued;
  }

  /** Claims a dispatchable job; the returned attempt number fences every later write of this run. */
  public Optional<Claim> claim(UUID id) {
    List<Integer> attempts = jdbc.query("""
        update indexing_jobs
           set status = 'PROCESSING', stage = 'READING', attempt_count = attempt_count + 1,
               progress_done = null, progress_total = null, stage_started_at = now(),
               next_attempt_at = null, updated_at = now(), error_message = null,
               lease_expires_at = now() + ?::interval
         where id = ? and status in ('QUEUED', 'RETRY_WAIT')
           and attempt_count < 4
           and (status = 'QUEUED' or next_attempt_at <= now())
           and (not review_required or screened_at is null or reviewed_at is not null)
        returning attempt_count
        """, (rs, row) -> rs.getInt(1), leaseInterval(), id);
    return attempts.isEmpty() ? Optional.empty() : Optional.of(new Claim(id, attempts.getFirst()));
  }

  /** Keep tracking a busy claim; only a missing or superseded claim should be dropped. */
  public boolean renewLease(Claim claim) {
    int renewed = jdbc.update("""
        update indexing_jobs set lease_expires_at = clock_timestamp() + ?::interval
         where id in (select id from indexing_jobs
           where id=? and status='PROCESSING' and attempt_count=? for update skip locked)
        """, leaseInterval(), claim.jobId(), claim.attempt());
    return renewed == 1 || ownsClaim(claim);
  }

  public void updateStage(Claim claim, Stage stage) {
    requireActiveStage(stage);
    writeStep(claim, stage, null, null);
  }

  /**
   * Records how far the running step has got ({@code done} of {@code total} parts) under the same lease guard as
   * {@link #updateStage}. The step's clock restarts only when the step changes.
   */
  public void updateProgress(Claim claim, Stage stage, int done, int total) {
    requireActiveStage(stage);
    if (total < 1 || done < 0 || done > total) {
      throw new IllegalArgumentException("Progress " + done + " of " + total + " is not valid");
    }
    writeStep(claim, stage, done, total);
  }

  private static void requireActiveStage(Stage stage) {
    if (stage == Stage.QUEUED || stage == Stage.RETRY_WAIT || stage == Stage.REVIEW_PENDING
        || stage == Stage.REJECTED || stage == Stage.COMPLETED || stage == Stage.FAILED
        || stage == Stage.DEAD_LETTER || stage == Stage.CANCELLED) {
      throw new IllegalArgumentException("Stage is not an active processing stage: " + stage);
    }
  }

  private void writeStep(Claim claim, Stage stage, Integer done, Integer total) {
    int updated = jdbc.update("""
        update indexing_jobs
           set stage_started_at = case when stage is distinct from ? then now() else stage_started_at end,
               progress_done = coalesce(?::integer, case when stage is distinct from ? then null else progress_done end),
               progress_total = coalesce(?::integer, case when stage is distinct from ? then null else progress_total end),
               stage = ?, updated_at = now()
         where id = ? and status = 'PROCESSING' and attempt_count = ?
        """, stage.name(), done, stage.name(), total, stage.name(), stage.name(), claim.jobId(), claim.attempt());
    if (updated != 1) {
      throw new LeaseLostException(claim);
    }
  }

  public void saveScreeningText(Claim claim, String contentRef) {
    saveScreeningText(claim, contentRef, null);
  }

  public void saveScreeningText(Claim claim, String contentRef, DocumentLayout layout) {
    String spans = layout == null || layout.pageSpans().isEmpty()
        ? null : JSON.writeValueAsString(layout.pageSpans());
    int updated = jdbc.update("""
        update indexing_jobs set content = null, content_ref = ?, extracted_physical_pages = ?,
               extracted_detected_pictures = ?, extracted_detected_tables = ?, extracted_slide_count = ?,
               extracted_page_spans = ?::jsonb, extracted_page_text_hash = ?, updated_at = now()
         where id = ? and status = 'PROCESSING' and attempt_count = ?
        """, contentRef, layout == null ? null : layout.physicalPages(),
        layout == null ? null : layout.detectedPictures(), layout == null ? null : layout.detectedTables(),
        layout == null ? null : layout.slideCount(),
        spans, layout == null ? null : layout.pageTextHash(), claim.jobId(), claim.attempt());
    if (updated != 1) {
      requireLease(claim);
      throw new IllegalStateException("Could not save screening text for job " + claim.jobId());
    }
  }

  public java.util.Optional<DocumentLayout> documentLayout(UUID id, UUID workspaceId) {
    return jdbc.query("""
        select extracted_physical_pages, extracted_detected_pictures, extracted_detected_tables,
               extracted_page_spans::text, extracted_page_text_hash, extracted_slide_count
          from indexing_jobs where id = ? and workspace_id = ?
        """, rs -> {
          if (!rs.next()) return java.util.Optional.empty();
          Integer pages = rs.getObject(1, Integer.class);
          Integer pictures = rs.getObject(2, Integer.class);
          Integer tables = rs.getObject(3, Integer.class);
          String serialized = rs.getString(4);
          Integer slides = rs.getObject(6, Integer.class);
          List<DocumentLayout.PageSpan> spans = serialized == null ? List.of() : JSON.readValue(serialized, PAGE_SPANS);
          return pages == null && pictures == null && tables == null && slides == null ? java.util.Optional.empty()
              : java.util.Optional.of(new DocumentLayout(pages, pictures, tables, spans, rs.getString(5), slides));
        }, id, workspaceId);
  }

  public void saveChunksReference(Claim claim, String chunksRef) {
    int updated = jdbc.update("""
        update indexing_jobs set chunks_ref = ?, updated_at = now()
         where id = ? and status = 'PROCESSING' and attempt_count = ? and reviewed_at is not null
        """, chunksRef, claim.jobId(), claim.attempt());
    if (updated != 1) {
      requireLease(claim);
      throw new IllegalStateException("Could not save approved chunks for job " + claim.jobId());
    }
  }

  public void awaitApproval(Claim claim, String contentRef, String findingsJson) {
    int updated = jdbc.update("""
        update indexing_jobs
           set status = 'AWAITING_APPROVAL', stage = 'REVIEW_PENDING', object_key = null,
               content = null, content_ref = ?,
               review_findings = ?::jsonb, screened_at = now(),
               lease_expires_at = null, updated_at = now()
         where id = ? and status = 'PROCESSING' and attempt_count = ?
           and screened_at is null and reviewed_at is null
           and review_required
        """, contentRef, findingsJson, claim.jobId(), claim.attempt());
    if (updated != 1) {
      requireLease(claim);
      throw new IllegalStateException("Could not place job into approval review: " + claim.jobId());
    }
  }

  public boolean approve(UUID id, UUID workspaceId, String reviewer) {
    return jdbc.update("""
        update indexing_jobs
           set status = 'QUEUED', stage = 'QUEUED', reviewed_by = ?, reviewed_at = now(),
               updated_at = now()
         where id = ? and workspace_id = ? and status = 'AWAITING_APPROVAL'
        """, reviewer, id, workspaceId) == 1;
  }

  public boolean reject(UUID id, UUID workspaceId, String reviewer) {
    return jdbc.update("""
        update indexing_jobs
           set status = 'REJECTED', stage = 'REJECTED', content = null, content_ref = null,
               chunks_ref = null, object_key = null,
               reviewed_by = ?, reviewed_at = now(), updated_at = now()
         where id = ? and workspace_id = ? and status = 'AWAITING_APPROVAL'
        """, reviewer, id, workspaceId) == 1;
  }

  public boolean cancel(UUID id, UUID workspaceId) {
    return jdbc.update("""
        update indexing_jobs
           set status = 'CANCELLED', stage = 'CANCELLED', content = null, content_ref = null,
               chunks_ref = null, object_key = null, next_attempt_at = null,
               lease_expires_at = null, error_message = 'Stopped by user.', updated_at = now()
         where id = ? and workspace_id = ? and job_type = 'INDEX'
           and status in ('QUEUED', 'PROCESSING', 'RETRY_WAIT', 'AWAITING_APPROVAL')
           and stage <> 'SAVING'
        """, id, workspaceId) == 1;
  }

  public void complete(Claim claim, String documentId, int chunks) {
    int updated = jdbc.update("""
        update indexing_jobs
           set status = 'COMPLETED', stage = 'COMPLETED', chunk_count = ?,
               object_key = null, content = null, content_ref = null, chunks_ref = null,
               indexed_document_id = case when review_required then ? else null end,
               indexed_at = case when review_required then now() else null end,
               lease_expires_at = null, updated_at = now()
         where id = ? and status = 'PROCESSING' and attempt_count = ?
           and (not review_required or (screened_at is not null and reviewed_at is not null))
        """, chunks, documentId, claim.jobId(), claim.attempt());
    if (updated != 1) {
      requireLease(claim);
      throw new IllegalStateException("Cannot complete an unapproved or inactive indexing job: " + claim.jobId());
    }
  }

  public void complete(Claim claim, int chunks) {
    complete(claim, null, chunks);
  }

  /** Records a failed run; returns false without changing the job when this claim's lease was lost. */
  public boolean handleFailure(Claim claim, String message, boolean retryable) {
    return jdbc.update("""
        update indexing_jobs
           set status = case
                 when ? and attempt_count < 4 then 'RETRY_WAIT'
                 when ? then 'DEAD_LETTER'
                 else 'FAILED'
               end,
               stage = case
                 when ? and attempt_count < 4 then 'RETRY_WAIT'
                 when ? then 'DEAD_LETTER'
                 else stage
               end,
               next_attempt_at = case
                 when ? and attempt_count < 4
                   then now() + make_interval(secs => least(300, 5 * power(2, attempt_count - 1))::integer)
                 else null
               end,
               error_message = ?,
               object_key = case when ? and attempt_count < 4 then object_key else null end,
               content = case when ? and attempt_count < 4 then content else null end,
               content_ref = case when ? and attempt_count < 4 then content_ref else null end,
               chunks_ref = case when ? and attempt_count < 4 then chunks_ref else null end,
               lease_expires_at = null, updated_at = now()
         where id = ? and status = 'PROCESSING' and attempt_count = ?
        """, retryable, retryable, retryable, retryable, retryable, safeMessage(message),
        retryable, retryable, retryable, retryable, claim.jobId(), claim.attempt()) == 1;
  }

  public boolean failQueued(UUID id, String message) {
    return jdbc.update("""
        update indexing_jobs
           set status = 'FAILED', stage = 'FAILED', error_message = ?,
               object_key = null, content = null, content_ref = null, chunks_ref = null, updated_at = now()
         where id = ? and status = 'QUEUED'
        """, safeMessage(message), id) == 1;
  }

  // Serialize the physical PUT with cancellation, recovery and workspace deletion.
  @org.springframework.transaction.annotation.Transactional(
      propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
  public void lockArtifactWrite(Claim claim) {
    if (jdbc.queryForList("""
        select id from indexing_jobs where id=? and status='PROCESSING'
          and attempt_count=? and lease_expires_at > clock_timestamp() for update
        """, UUID.class, claim.jobId(), claim.attempt()).isEmpty()) {
      throw new LeaseLostException(claim);
    }
  }

  public void requireLease(Claim claim) {
    if (!ownsClaim(claim)) {
      throw new LeaseLostException(claim);
    }
  }

  private boolean ownsClaim(Claim claim) {
    return Boolean.TRUE.equals(jdbc.queryForObject("""
        select exists (select 1 from indexing_jobs
                        where id = ? and status = 'PROCESSING' and attempt_count = ?)
        """, Boolean.class, claim.jobId(), claim.attempt()));
  }

  private String leaseInterval() {
    return leaseDuration.toMillis() + " milliseconds";
  }

  private static String safeMessage(String message) {
    if (message == null || message.isBlank()) {
      return "Indexing failed; check application logs.";
    }
    String sanitized = message.replaceAll("[\\r\\n\\t]", " ");
    return sanitized.substring(0, Math.min(sanitized.length(), 1_000));
  }

  private static IndexingJob mapJob(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
    return new IndexingJob(
        rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
        rs.getString(5), Stage.valueOf(rs.getString(6)), rs.getInt(7), rs.getString(8), rs.getString(9),
        rs.getObject(10, UUID.class), rs.getString(11), instant(rs.getTimestamp(12)),
        rs.getString(13), rs.getString(14), instant(rs.getTimestamp(15)),
        rs.getString(16), instant(rs.getTimestamp(17)), rs.getString(18), instant(rs.getTimestamp(19)),
        rs.getString(20), rs.getInt(21), instant(rs.getTimestamp(22)), rs.getString(23), rs.getString(24),
        rs.getObject(25, Integer.class), rs.getObject(26, Integer.class), rs.getObject(27, Long.class));
  }

  private static Instant instant(Timestamp timestamp) {
    return timestamp == null ? null : timestamp.toInstant();
  }

  /** A worker's ownership of one processing attempt; {@code attempt} is the fencing token. */
  public record Claim(UUID jobId, int attempt) {}

  /** Thrown when a newer attempt or recovery has taken over the job, so this worker must stop. */
  public static final class LeaseLostException extends RuntimeException {
    public LeaseLostException(Claim claim) {
      super("Indexing job " + claim.jobId() + " attempt " + claim.attempt() + " no longer holds its lease");
    }
  }

  public record IndexingJob(
      UUID id, String source, String objectKey, String content, String status, Stage stage, int chunks,
      String errorMessage, String jobType, UUID workspaceId, String reviewFindings, Instant screenedAt,
      String submittedBy, String reviewedBy, Instant reviewedAt,
      String indexedDocumentId, Instant indexedAt, String uploadedBy, Instant uploadedAt, String traceparent,
      int attemptCount, Instant nextAttemptAt, String contentRef, String chunksRef,
      Integer progressDone, Integer progressTotal, Long stageElapsedMillis) {
    public IndexingJob(
        UUID id, String source, String objectKey, String content, String status, Stage stage, int chunks,
        String errorMessage, String jobType, UUID workspaceId, String reviewFindings, Instant screenedAt,
        String submittedBy, String reviewedBy, Instant reviewedAt,
        String indexedDocumentId, Instant indexedAt, String uploadedBy, Instant uploadedAt, String traceparent,
        int attemptCount, Instant nextAttemptAt, String contentRef, String chunksRef) {
      this(id, source, objectKey, content, status, stage, chunks, errorMessage, jobType, workspaceId,
          reviewFindings, screenedAt, submittedBy, reviewedBy, reviewedAt, indexedDocumentId, indexedAt,
          uploadedBy, uploadedAt, traceparent, attemptCount, nextAttemptAt, contentRef, chunksRef,
          null, null, null);
    }

    public IndexingJob(
        UUID id, String source, String objectKey, String content, String status, Stage stage, int chunks,
        String errorMessage, String jobType, UUID workspaceId, String reviewFindings, Instant screenedAt,
        String submittedBy, String reviewedBy, Instant reviewedAt,
        String indexedDocumentId, Instant indexedAt, String uploadedBy, Instant uploadedAt, String traceparent,
        int attemptCount, Instant nextAttemptAt, String contentRef) {
      this(id, source, objectKey, content, status, stage, chunks, errorMessage, jobType, workspaceId,
          reviewFindings, screenedAt, submittedBy, reviewedBy, reviewedAt,
          indexedDocumentId, indexedAt, uploadedBy, uploadedAt, traceparent, attemptCount, nextAttemptAt,
          contentRef, null);
    }

    public IndexingJob(
        UUID id, String source, String objectKey, String content, String status, Stage stage, int chunks,
        String errorMessage, String jobType, UUID workspaceId, String reviewFindings, Instant screenedAt,
        String submittedBy, String reviewedBy, Instant reviewedAt,
        String indexedDocumentId, Instant indexedAt, String uploadedBy, Instant uploadedAt, String traceparent,
        int attemptCount, Instant nextAttemptAt) {
      this(id, source, objectKey, content, status, stage, chunks, errorMessage, jobType, workspaceId,
          reviewFindings, screenedAt, submittedBy, reviewedBy, reviewedAt,
          indexedDocumentId, indexedAt, uploadedBy, uploadedAt, traceparent, attemptCount, nextAttemptAt, null, null);
    }

    public IndexingJob(
        UUID id, String source, String objectKey, String content, String status, Stage stage, int chunks,
        String errorMessage, String jobType, UUID workspaceId, String reviewFindings, Instant screenedAt,
        String submittedBy, String reviewedBy, Instant reviewedAt,
        String indexedDocumentId, Instant indexedAt, String uploadedBy, Instant uploadedAt) {
      this(id, source, objectKey, content, status, stage, chunks, errorMessage, jobType, workspaceId,
          reviewFindings, screenedAt, submittedBy, reviewedBy, reviewedAt,
          indexedDocumentId, indexedAt, uploadedBy, uploadedAt, null, 0, null);
    }

    public IndexingJob(
        UUID id, String source, String objectKey, String content, String status, Stage stage, int chunks,
        String errorMessage, String jobType, UUID workspaceId, String reviewFindings, Instant screenedAt,
        String submittedBy, String reviewedBy, Instant reviewedAt,
        String indexedDocumentId, Instant indexedAt, String uploadedBy, Instant uploadedAt, String traceparent) {
      this(id, source, objectKey, content, status, stage, chunks, errorMessage, jobType, workspaceId,
          reviewFindings, screenedAt, submittedBy, reviewedBy, reviewedAt,
          indexedDocumentId, indexedAt, uploadedBy, uploadedAt, traceparent, 0, null, null, null);
    }

    public IndexingJob(
        UUID id, String source, String objectKey, String content, String status, Stage stage, int chunks,
        String errorMessage, String jobType, UUID workspaceId) {
      this(id, source, objectKey, content, status, stage, chunks, errorMessage, jobType, workspaceId,
          "[]", null, null, null, null, null, null, null, null, null);
    }
  }

  private record IdempotentJob(UUID id, String fingerprint) {}

  public record FileIndexingStatus(String source, String status, Stage stage, String errorMessage) {}

  public enum Stage {
    QUEUED, READING, SCANNING, TRANSCRIBING, OCR, VISUAL_ANALYSIS, ORIGINAL_REVIEW, SCREENING, REVIEW_PENDING,
    CHUNKING, EMBEDDING, SAVING, REINDEXING, RETRY_WAIT, COMPLETED, FAILED, DEAD_LETTER, REJECTED, CANCELLED
  }
}
