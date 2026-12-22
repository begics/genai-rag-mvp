package com.begics.rag.preparation;

import com.begics.rag.service.WorkspaceAccessService;

import com.begics.rag.cache.RagQueryCache;
import com.begics.rag.contract.ApiModels.PaperSourceResponse;
import com.begics.rag.contract.ApiModels.StorageFileResponse;
import com.begics.rag.contract.ApiModels.StorageUsageResponse;
import com.begics.rag.contract.FileWorkflowDocumentAccess;
import com.begics.rag.domain.StorageLimits;
import com.begics.rag.failure.DocumentLimits;
import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.store.IndexingJobStore;
import com.begics.rag.store.QueryDiagnosticsStore;
import com.begics.rag.store.ScholarlySourceStore;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@Service
public class StorageQuotaService {
  private final JdbcTemplate jdbc;
  private final S3ObjectWriter objects;
  private final FileWorkflowDocumentAccess documents;
  private final IndexingJobStore jobs;
  private final SpeechTranscription transcription;
  private final DocumentLimits limits;
  private final ScholarlySourceStore paperSources;
  private final QueryDiagnosticsStore diagnostics;
  private final RagQueryCache queryCache;

  @org.springframework.beans.factory.annotation.Autowired
  public StorageQuotaService(
      JdbcTemplate jdbc, S3ObjectWriter objects, FileWorkflowDocumentAccess documents, IndexingJobStore jobs,
      SpeechTranscription transcription, DocumentLimits limits, ScholarlySourceStore paperSources,
      QueryDiagnosticsStore diagnostics, RagQueryCache queryCache) {
    this.jdbc = jdbc;
    this.objects = objects;
    this.documents = documents;
    this.jobs = jobs;
    this.transcription = transcription;
    this.limits = limits;
    this.paperSources = paperSources;
    this.diagnostics = diagnostics;
    this.queryCache = queryCache;
  }

  public StorageQuotaService(
      JdbcTemplate jdbc, S3ObjectWriter objects, FileWorkflowDocumentAccess documents, IndexingJobStore jobs,
      SpeechTranscription transcription, DocumentLimits limits, ScholarlySourceStore paperSources) {
    this(jdbc, objects, documents, jobs, transcription, limits, paperSources, null, null);
  }

  public StorageQuotaService(
      JdbcTemplate jdbc, S3ObjectWriter objects, FileWorkflowDocumentAccess documents, IndexingJobStore jobs,
      SpeechTranscription transcription, DocumentLimits limits) {
    this(jdbc, objects, documents, jobs, transcription, limits, null);
  }

  public StorageQuotaService(
      JdbcTemplate jdbc, S3ObjectWriter objects, FileWorkflowDocumentAccess documents, IndexingJobStore jobs,
      SpeechTranscription transcription) {
    this(jdbc, objects, documents, jobs, transcription, DocumentLimits.defaults());
  }

  @Transactional
  public void checkS3Upload(String subject, UUID workspaceId, long incomingBytes) {
    lockUser(subject);
    requireOwnedWorkspace(subject, workspaceId);
    long used = s3Usage(ownedWorkspaces(subject));
    if (incomingBytes > limits.storageBytes() - used) {
      throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,
          "Your S3 storage limit is " + StorageLimits.formatBytes(limits.storageBytes())
              + ". Current usage is " + StorageLimits.formatBytes(used)
              + "; this upload needs " + StorageLimits.formatBytes(incomingBytes)
              + ". Delete old files to make room.");
    }
  }

  public StorageUsageResponse usage(String subject, UUID workspaceId) {
    List<UUID> workspaceIds = ownedWorkspaces(subject);
    requireOwnedWorkspace(subject, workspaceId);
    // List each owned prefix once: the selected workspace's listing serves both the quota and the file rows.
    Map<UUID, List<S3ObjectWriter.StoredObject>> listings = new java.util.LinkedHashMap<>();
    for (UUID id : workspaceIds) {
      listings.put(id, objects.list("uploads/" + id + "/"));
    }
    long s3Bytes = sizeOf(listings.values());
    long indexBytes = indexedUsage(subject);
    Map<String, FileWorkflowDocumentAccess.IndexedDocument> indexed = new HashMap<>();
    for (FileWorkflowDocumentAccess.IndexedDocument document : documents.listDocuments(workspaceId)) {
      indexed.put(document.source(), document);
    }
    Map<String, IndexingJobStore.FileIndexingStatus> latestStatuses = new HashMap<>();
    for (IndexingJobStore.FileIndexingStatus status : jobs.latestFileStatuses(workspaceId)) {
      latestStatuses.put(status.source(), status);
    }
    List<StorageFileResponse> files = listings.get(workspaceId).stream()
        .map(object -> {
          FileWorkflowDocumentAccess.IndexedDocument document = indexed.get(object.key());
          IndexingJobStore.FileIndexingStatus status = latestStatuses.get(object.key());
          String name = object.key().substring(object.key().lastIndexOf('/') + 1);
          String indexingStatus = status != null ? status.status() : document != null ? "COMPLETED" : "UPLOADED";
          String stage = status != null ? status.stage().name() : document != null ? "COMPLETED" : null;
          return new StorageFileResponse(object.key(), name, object.sizeBytes(), document != null,
              document != null || isIndexable(name),
              document == null ? 0 : document.chunks(),
              document == null ? 0 : document.indexedBytes(),
              indexingStatus, stage,
              status == null ? null : status.errorMessage());
        })
        .sorted(java.util.Comparator.comparing(StorageFileResponse::filename, String.CASE_INSENSITIVE_ORDER))
        .toList();
    return new StorageUsageResponse(s3Bytes, limits.storageBytes(),
        indexBytes, limits.indexBytes(), files, paperSourcesOf(workspaceId, listings.get(workspaceId)));
  }

  /** Only for objects that still exist, so a listing never describes a file that is gone. */
  private List<PaperSourceResponse> paperSourcesOf(UUID workspaceId, List<S3ObjectWriter.StoredObject> stored) {
    if (paperSources == null) return List.of();
    java.util.Set<String> keys = new java.util.HashSet<>();
    stored.forEach(object -> keys.add(object.key()));
    return paperSources.importedSources(workspaceId).stream()
        .filter(source -> keys.contains(source.objectKey()))
        .map(source -> new PaperSourceResponse(source.objectKey(), source.sourceType(), source.externalId(),
            source.title(), source.authors(), source.publishedYear(), licenseCode(source.license()),
            source.canonicalUrl()))
        .toList();
  }

  /** The short code the import accepted the paper under, such as {@code cc-by}; the reported text if it has none. */
  private static String licenseCode(String reported) {
    String code = com.begics.rag.preparation.scholarly.LicensePolicy.code(reported);
    return code != null ? code : reported;
  }

  private boolean isIndexable(String filename) {
    String lower = filename.toLowerCase(java.util.Locale.ROOT);
    return lower.matches(".*\\.(txt|md|csv|pdf)$")
        || (transcription.available() && transcription.supports(filename));
  }

  @Transactional
  public void delete(String subject, UUID workspaceId, String key) {
    WorkspaceAccessService.requireObjectKey(key, workspaceId);
    lockUser(subject);
    requireOwnedWorkspace(subject, workspaceId);
    // The same lock as screening takes: either screening committed its job first (seen below), or it waits for this
    // delete and then finds the pending deletion.
    jobs.lockObjectKey(key);
    if (jobs.hasActiveObjectKey(workspaceId, key)) {
      throw new ResponseStatusException(HttpStatus.CONFLICT,
          "This file is currently being indexed. Wait for the job to finish, then delete it.");
    }
    if (diagnostics != null) {
      List<String> documentIds = jdbc.queryForList(
          "select id::text from documents where workspace_id=? and source=?", String.class, workspaceId, key);
      diagnostics.deleteByDocumentIds(workspaceId, documentIds);
    }
    documents.deleteBySource(workspaceId, key);
    jdbc.update("delete from uploaded_objects where workspace_id=? and object_key=?", workspaceId, key);
    jdbc.update("insert into pending_object_deletions(object_key) values (?) on conflict do nothing", key);
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        @Override
        public void afterCommit() {
          if (queryCache != null) {
            queryCache.invalidateWorkspaceAnswers(workspaceId);
          }
          objects.delete(key);
          jdbc.update("delete from pending_object_deletions where object_key=?", key);
        }
      });
    } else {
      if (queryCache != null) {
        queryCache.invalidateWorkspaceAnswers(workspaceId);
      }
      objects.delete(key);
      jdbc.update("delete from pending_object_deletions where object_key=?", key);
    }
  }

  @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 30000)
  public void retryObjectDeletions() {
    var keys = jdbc.queryForList("""
        update pending_object_deletions set attempts=attempts+1, retry_at=now()+interval '2 minutes'
        where object_key in (select p.object_key from pending_object_deletions p
          where p.retry_at <= now()
            and not exists (select 1 from uploaded_objects u where u.object_key=p.object_key)
          order by p.retry_at limit 50 for update of p skip locked)
        returning object_key
        """, String.class);
    for (String key : keys) {
      try {
        objects.delete(key);
        jdbc.update("delete from pending_object_deletions where object_key=?", key);
      } catch (RuntimeException failure) {
        org.slf4j.LoggerFactory.getLogger(StorageQuotaService.class)
            .warn("Object deletion deferred ({})", failure.getClass().getSimpleName());
      }
    }
  }

  private long s3Usage(List<UUID> workspaceIds) {
    List<List<S3ObjectWriter.StoredObject>> listings = new java.util.ArrayList<>();
    for (UUID workspaceId : workspaceIds) {
      listings.add(objects.list("uploads/" + workspaceId + "/"));
    }
    return sizeOf(listings);
  }

  private static long sizeOf(java.util.Collection<List<S3ObjectWriter.StoredObject>> listings) {
    long total = 0;
    for (List<S3ObjectWriter.StoredObject> listing : listings) {
      for (S3ObjectWriter.StoredObject object : listing) {
        total = Math.addExact(total, object.sizeBytes());
      }
    }
    return total;
  }

  private long indexedUsage(String subject) {
    return documents.indexedUsage(subject);
  }

  private List<UUID> ownedWorkspaces(String subject) {
    return jdbc.query("""
        select workspace_id from workspace_members
         where subject = ? and role = 'OWNER'
         order by workspace_id
        """, (rs, row) -> rs.getObject(1, UUID.class), subject);
  }

  private void requireOwnedWorkspace(String subject, UUID workspaceId) {
    boolean owned = Boolean.TRUE.equals(jdbc.queryForObject("""
        select exists (select 1 from workspace_members
                        where subject = ? and workspace_id = ? and role = 'OWNER')
        """, Boolean.class, subject, workspaceId));
    if (!owned) {
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Workspace access denied");
    }
  }

  private void lockUser(String subject) {
    jdbc.queryForObject("select pg_advisory_xact_lock(hashtextextended(?, 0))::text", String.class, subject);
  }
}
