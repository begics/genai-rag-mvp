package com.begics.rag.preparation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.ApiModels.StorageFileResponse;
import com.begics.rag.contract.FileWorkflowDocumentAccess;
import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.domain.StorageLimits;
import com.begics.rag.failure.DocumentLimits;
import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.storage.S3ObjectWriter.StoredObject;
import com.begics.rag.store.IndexingJobStore;
import com.begics.rag.store.UploadedObjectStore;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.mock.web.MockMultipartFile;
import com.begics.rag.MigratedDatabase;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;

class StorageQuotaServiceIT {
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();

  private final S3ObjectWriter objects = mock(S3ObjectWriter.class);
  private final FileWorkflowDocumentAccess documents = mock(FileWorkflowDocumentAccess.class);
  private final IndexingJobStore jobs = mock(IndexingJobStore.class);
  private final SpeechTranscription transcription = mock(SpeechTranscription.class);
  private JdbcTemplate jdbc;
  private StorageQuotaService quota;
  private UUID workspaceId;

  @BeforeEach
  void createDatabaseSchema() {
    jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    quota = new StorageQuotaService(jdbc, objects, documents, jobs, transcription);
    workspaceId = createWorkspace("owner");
  }

  @Test
  void listsEachOwnedPrefixOnceForAUsageReadAndAQuotaCheck() {
    UUID second = createWorkspace("owner");
    when(objects.list(prefix(workspaceId))).thenReturn(List.of(new StoredObject(key("a.txt"), 40)));
    when(objects.list(prefix(second))).thenReturn(
        List.of(new StoredObject("uploads/" + second + "/b.txt", 60)));

    var usage = quota.usage("owner", workspaceId);

    assertThat(usage.s3UsedBytes()).isEqualTo(100);
    assertThat(usage.files()).extracting(file -> file.filename()).containsExactly("a.txt");
    verify(objects, org.mockito.Mockito.times(1)).list(prefix(workspaceId));
    verify(objects, org.mockito.Mockito.times(1)).list(prefix(second));

    quota.checkS3Upload("owner", workspaceId, 1);
    verify(objects, org.mockito.Mockito.times(2)).list(prefix(workspaceId));
    verify(objects, org.mockito.Mockito.times(2)).list(prefix(second));
  }

  @Test
  void allowsUploadsThatFitAndRejectsUploadsBeyondTheUserLimit() {
    UUID second = createWorkspace("owner");
    when(objects.list(prefix(workspaceId))).thenReturn(List.of(new StoredObject(key("a.txt"), 400_000_000L)));
    when(objects.list(prefix(second))).thenReturn(
        List.of(new StoredObject("uploads/" + second + "/b.txt", 500_000_000L)));

    quota.checkS3Upload("owner", workspaceId, 100_000_000L);

    assertThatThrownBy(() -> quota.checkS3Upload("owner", workspaceId, 100_000_001L))
        .isInstanceOfSatisfying(ResponseStatusException.class, exception -> {
          assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
          assertThat(exception.getReason()).contains("Delete old files");
        });
  }

  @Test
  void usesConfiguredQuotasForChecksAndUsageResponses() {
    quota = new StorageQuotaService(jdbc, objects, documents, jobs, transcription,
        new DocumentLimits(10, 2, 20, 100, 80, 5));
    when(objects.list(prefix(workspaceId))).thenReturn(List.of(new StoredObject(key("a.txt"), 90)));
    quota.checkS3Upload("owner", workspaceId, 10);
    assertThatThrownBy(() -> quota.checkS3Upload("owner", workspaceId, 11))
        .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Delete old files");
    var usage = quota.usage("owner", workspaceId);
    assertThat(usage.s3LimitBytes()).isEqualTo(100);
    assertThat(usage.indexLimitBytes()).isEqualTo(80);
  }

  @Test
  void deniesQuotaChecksUsageAndDeletesForWorkspacesTheUserDoesNotOwn() {
    assertThatThrownBy(() -> quota.checkS3Upload("intruder", workspaceId, 1))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
    assertThatThrownBy(() -> quota.usage("intruder", workspaceId))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
    assertThatThrownBy(() -> quota.delete("intruder", workspaceId, key("a.txt")))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
    verify(objects, never()).delete(key("a.txt"));
  }

  @Test
  void reportsUsageWithIndexingStateForEachStoredFile() {
    when(objects.list(prefix(workspaceId))).thenReturn(List.of(
        new StoredObject(key("zeta.pdf"), 30),
        new StoredObject(key("Alpha.txt"), 10),
        new StoredObject(key("clip.mp3"), 5),
        new StoredObject(key("archive.zip"), 7),
        new StoredObject(key("broken.md"), 3)));
    when(documents.listDocuments(workspaceId)).thenReturn(List.of(
        new FileWorkflowDocumentAccess.IndexedDocument("doc-1", key("Alpha.txt"), 4, 2_000)));
    when(documents.indexedUsage("owner")).thenReturn(2_000L);
    when(jobs.latestFileStatuses(workspaceId)).thenReturn(List.of(new IndexingJobStore.FileIndexingStatus(
        key("broken.md"), "FAILED", IndexingJobStore.Stage.SCREENING, "screening failed")));
    when(transcription.available()).thenReturn(true);
    when(transcription.supports("clip.mp3")).thenReturn(true);

    var usage = quota.usage("owner", workspaceId);

    assertThat(usage.s3UsedBytes()).isEqualTo(55);
    assertThat(usage.s3LimitBytes()).isEqualTo(StorageLimits.USER_LIMIT_BYTES);
    assertThat(usage.indexUsedBytes()).isEqualTo(2_000);
    assertThat(usage.files()).extracting(StorageFileResponse::filename)
        .containsExactly("Alpha.txt", "archive.zip", "broken.md", "clip.mp3", "zeta.pdf");
    assertThat(usage.files().get(0)).isEqualTo(new StorageFileResponse(
        key("Alpha.txt"), "Alpha.txt", 10, true, true, 4, 2_000, "COMPLETED", "COMPLETED", null));
    assertThat(usage.files().get(1)).isEqualTo(new StorageFileResponse(
        key("archive.zip"), "archive.zip", 7, false, false, 0, 0, "UPLOADED", null, null));
    assertThat(usage.files().get(2)).isEqualTo(new StorageFileResponse(
        key("broken.md"), "broken.md", 3, false, true, 0, 0, "FAILED", "SCREENING", "screening failed"));
    assertThat(usage.files().get(3).indexable()).isTrue();
  }

  @Test
  void rejectedBatchLeavesNoReservations() {
    var tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    var service = new DocumentUploadService(objects, new UploadedObjectStore(jdbc), quota, transcription, tx);
    var file = new MockMultipartFile("file", "a.txt", "text/plain", new byte[] {65});
    assertThatThrownBy(() -> service.uploadBatch(List.of(file, file), null, workspaceId, "other", null))
        .isInstanceOf(ResponseStatusException.class);
    assertThat(jdbc.queryForList("select object_key from pending_object_deletions", String.class)).isEmpty();
  }

  @Test
  void failedBatchRetainsOnlyAttemptedWrites() {
    var tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    var service = new DocumentUploadService(objects, new UploadedObjectStore(jdbc), quota, transcription, tx);
    // Three different files: the same bytes twice in one batch would be stored once.
    var files = List.<org.springframework.web.multipart.MultipartFile>of(
        new MockMultipartFile("file", "a.txt", "text/plain", new byte[] {65}),
        new MockMultipartFile("file", "b.txt", "text/plain", new byte[] {66}),
        new MockMultipartFile("file", "c.txt", "text/plain", new byte[] {67}));
    var attempted = org.mockito.ArgumentCaptor.forClass(String.class);
    org.mockito.Mockito.doNothing().doThrow(new IllegalStateException("Lost response"))
        .when(objects).write(attempted.capture(), org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.any(org.springframework.web.multipart.MultipartFile.class));
    assertThatThrownBy(() -> service.uploadBatch(files, null, workspaceId, "owner", null))
        .hasMessage("Lost response");
    assertThat(attempted.getAllValues()).hasSize(2);
    assertThat(jdbc.queryForList("select object_key from pending_object_deletions", String.class))
        .containsExactlyInAnyOrderElementsOf(attempted.getAllValues());
    assertThat(jdbc.queryForList("select object_key from uploaded_objects", String.class)).isEmpty();
  }

  @Test
  void cleanupSkipsLockedUploadsAndRegisteredFiles() {
    var store = new UploadedObjectStore(jdbc);
    var tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    String active = key("active.txt");
    String abandoned = key("abandoned.txt");
    store.reserveUploads(List.of(active, abandoned));
    jdbc.update("update pending_object_deletions set retry_at=now()");
    tx.executeWithoutResult(status -> {
      store.lockUpload(active);
      java.util.concurrent.CompletableFuture.runAsync(quota::retryObjectDeletions)
          .orTimeout(5, java.util.concurrent.TimeUnit.SECONDS).join();
      verify(objects).delete(abandoned);
      verify(objects, never()).delete(active);
      assertThatThrownBy(() -> store.lockUpload(abandoned)).isInstanceOf(IllegalStateException.class);
      store.record(active, workspaceId, "owner");
      store.finishUpload(active);
    });
    assertThat(jdbc.queryForList("select object_key from pending_object_deletions", String.class)).isEmpty();
    jdbc.update("insert into pending_object_deletions(object_key) values (?)", active);
    quota.retryObjectDeletions();
    verify(objects, never()).delete(active);
  }

  @Test
  void failedPutKeepsDurableCleanupEvenWithoutARollbackCallback() {
    var tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    var service = new DocumentUploadService(objects, new UploadedObjectStore(jdbc), quota, transcription, tx);
    var file = new MockMultipartFile("file", "test.txt", "text/plain", new byte[] {65});
    var written = org.mockito.ArgumentCaptor.forClass(String.class);
    org.mockito.Mockito.doThrow(new IllegalStateException("PUT accepted but response lost"))
        .when(objects).write(written.capture(), org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.eq(file));
    assertThatThrownBy(() -> service.upload(file, workspaceId, "owner")).hasMessageContaining("PUT accepted");
    jdbc.update("delete from workspaces where id=?", workspaceId);
    assertThat(jdbc.queryForList("select object_key from pending_object_deletions", String.class))
        .containsExactly(written.getValue());
    jdbc.update("update pending_object_deletions set retry_at=now()");
    quota.retryObjectDeletions();
    verify(objects).delete(written.getValue());
  }

  @Test
  void retriesFailedDeletionWithoutLosingTheKey() {
    String key = key("retry.txt");
    org.mockito.Mockito.doThrow(new IllegalStateException("unavailable")).doNothing().when(objects).delete(key);
    assertThatThrownBy(() -> quota.delete("owner", workspaceId, key)).isInstanceOf(IllegalStateException.class);
    assertThat(jdbc.queryForList("select object_key from pending_object_deletions", String.class)).contains(key);
    quota.retryObjectDeletions();
    verify(objects, org.mockito.Mockito.times(2)).delete(key);
    assertThat(jdbc.queryForList("select object_key from pending_object_deletions", String.class)).isEmpty();
  }

  @Test
  void deletesTheIndexedDocumentAndTheStoredObject() {
    quota.delete("owner", workspaceId, key("a.txt"));

    verify(documents).deleteBySource(workspaceId, key("a.txt"));
    verify(objects).delete(key("a.txt"));
  }

  @Test
  void erasesCachedAnswersDiagnosticsAndPendingQueueEntryWhenDeletingAFile() {
    var diagnostics = mock(com.begics.rag.store.QueryDiagnosticsStore.class);
    var cache = mock(com.begics.rag.cache.RagQueryCache.class);
    quota = new StorageQuotaService(jdbc, objects, documents, jobs, transcription, DocumentLimits.defaults(), null,
        diagnostics, cache);
    UUID documentId = UUID.randomUUID();
    String key = key("erased.txt");
    jdbc.update("insert into documents(id, workspace_id, source, document_type) values (?, ?, ?, 'txt')",
        documentId, workspaceId, key);

    quota.delete("owner", workspaceId, key);

    verify(diagnostics).deleteByDocumentIds(workspaceId, List.of(documentId.toString()));
    verify(documents).deleteBySource(workspaceId, key);
    verify(cache).invalidateWorkspaceAnswers(workspaceId);
    verify(objects).delete(key);
    assertThat(jdbc.queryForList("select object_key from pending_object_deletions", String.class)).isEmpty();
  }

  @Test
  void refusesToDeleteFilesThatAreBeingIndexedOrBelongToAnotherWorkspace() {
    when(jobs.hasActiveObjectKey(workspaceId, key("a.txt"))).thenReturn(true);

    assertThatThrownBy(() -> quota.delete("owner", workspaceId, key("a.txt")))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    assertThatThrownBy(() -> quota.delete("owner", workspaceId, "uploads/" + UUID.randomUUID() + "/a.txt"))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    verify(objects, never()).delete(key("a.txt"));
  }

  private UUID createWorkspace(String owner) {
    UUID id = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, 'Workspace')", id);
    jdbc.update("insert into workspace_members(workspace_id, subject, role) values (?, ?, 'OWNER')", id, owner);
    return id;
  }

  private String key(String filename) {
    return "uploads/" + workspaceId + "/" + filename;
  }

  private static String prefix(UUID workspace) {
    return "uploads/" + workspace + "/";
  }
}
