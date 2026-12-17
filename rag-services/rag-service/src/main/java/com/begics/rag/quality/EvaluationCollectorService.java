package com.begics.rag.quality;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.preparation.DocumentUploadService;
import com.begics.rag.preparation.IndexingJobService;
import com.begics.rag.service.AnswerProgress;
import com.begics.rag.service.QueryCommand;
import com.begics.rag.service.RagService;
import com.begics.rag.service.WorkspaceAccessService;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.scheduling.annotation.Scheduled;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class EvaluationCollectorService {
  private static final Logger logger = LoggerFactory.getLogger(EvaluationCollectorService.class);
  private static final Duration JOB_TIMEOUT = Duration.ofMinutes(10);

  private final EvaluationDatasetCatalog catalog;
  private final EvaluationRunStore store;
  private final RagasEvaluationClient ragas;
  private final DocumentUploadService uploads;
  private final IndexingJobService indexing;
  private final RagService rag;
  private final WorkspaceAccessService workspaces;
  private final ObjectMapper json;
  private final Set<UUID> pending = ConcurrentHashMap.newKeySet();
  private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
      new ArrayBlockingQueue<>(10),
      Thread.ofPlatform().name("evaluation-run-", 0).factory());

  @jakarta.annotation.PreDestroy
  void stop() {
    executor.shutdownNow();
  }

  @Scheduled(fixedDelay = 30000)
  public void maintainRuns() {
    for (UUID id : pending) {
      try {
        store.heartbeat(id);
      } catch (IllegalStateException ended) {
        pending.remove(id);
      }
    }
    store.expireInterrupted();
  }

  @Scheduled(fixedDelay = 60000)
  public void retryCleanup() {
    for (var workspace : store.claimCleanup()) {
      for (var job : indexing.recent(workspace.id())) {
        if ("AWAITING_APPROVAL".equals(job.status())) {
          try {
            indexing.cancel(job.id(), workspace.id());
          } catch (org.springframework.web.server.ResponseStatusException changed) {
            logger.warn("Evaluation indexing cleanup deferred for {} ({})", job.id(), changed.getStatusCode());
          }
        }
      }
      cleanup(workspace.subject(), workspace.id(), store.uploads(workspace.id()));
    }
  }

  public EvaluationCollectorService(
      EvaluationDatasetCatalog catalog, EvaluationRunStore store, RagasEvaluationClient ragas,
      DocumentUploadService uploads, IndexingJobService indexing, RagService rag,
      WorkspaceAccessService workspaces, ObjectMapper json) {
    this.catalog = catalog;
    this.store = store;
    this.ragas = ragas;
    this.uploads = uploads;
    this.indexing = indexing;
    this.rag = rag;
    this.workspaces = workspaces;
    this.json = json;
  }

  public List<EvaluationDatasetCatalog.DatasetSummary> datasets() {
    return catalog.list();
  }

  public EvaluationRunStore.RunSummary start(
      String subject, UUID requestedWorkspace, String dataset, boolean paidRunConfirmed) {
    if (!paidRunConfirmed) {
      throw new IllegalArgumentException("Paid evaluation must be explicitly confirmed");
    }
    EvaluationDatasetCatalog.Mode mode = catalog.list().stream()
        .filter(item -> item.id().equals(dataset))
        .map(EvaluationDatasetCatalog.DatasetSummary::mode)
        .findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown evaluation dataset"));
    var run = store.create(requestedWorkspace, subject, dataset, mode);
    pending.add(run.id());
    try {
      executor.execute(() -> {
        try {
          execute(subject, run.id(), dataset);
        } finally {
          pending.remove(run.id());
        }
      });
    } catch (RejectedExecutionException full) {
      pending.remove(run.id());
      store.fail(run.id(), full);
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "Evaluation queue full", full);
    }
    return run;
  }

  public List<EvaluationRunStore.RunSummary> list(UUID workspaceId) {
    return store.list(workspaceId);
  }

  public EvaluationRunStore.RunSummary get(UUID workspaceId, UUID runId) {
    return store.get(workspaceId, runId);
  }

  private void execute(String subject, UUID runId, String datasetId) {
    var workspacesToClean = new java.util.LinkedHashMap<UUID, List<String>>();
    try {
      List<String> ids = "all".equals(datasetId)
          ? catalog.list().stream().filter(item -> !item.id().equals("all") && item.available())
              .map(EvaluationDatasetCatalog.DatasetSummary::id).toList()
          : List.of(datasetId);
      List<EvaluationDatasetCatalog.LoadedDataset> loaded = ids.stream().map(catalog::load).toList();
      int cases = loaded.stream()
          .mapToInt(item -> item.questions().size() + item.preparedRecords().size()).sum();
      String datasetHash = EvaluationDatasetCatalog.runFingerprint(loaded);
      store.start(runId, cases, System.getenv().getOrDefault("RAG_RELEASE_SHA", "unknown"), datasetHash);

      List<JsonNode> ragasRecords = new ArrayList<>();
      var golden = json.createObjectNode();
      golden.put("passed", 0);
      golden.put("failed", 0);
      String answerModel = null;
      var outcomes = json.createObjectNode();
      var retrieval = new EvaluationRetrievalMetrics();
      for (EvaluationDatasetCatalog.LoadedDataset dataset : loaded) {
        UUID collectionWorkspace = store.createTemporaryWorkspace(runId, subject,
            () -> workspaces.createForSubject(subject,
                "Evaluation run " + runId.toString().substring(0, 8) + " " + dataset.id()).id());
        List<String> uploadedKeys = new ArrayList<>();
        workspacesToClean.put(collectionWorkspace, uploadedKeys);
        uploadAndIndex(runId, dataset, collectionWorkspace, subject, uploadedKeys);
        for (int index = 0; index < dataset.preparedRecords().size(); index++) {
          JsonNode record = dataset.preparedRecords().get(index);
          store.addRecord(runId, dataset.id(), "record-" + (index + 1), "RAGAS",
              null, record, json.createObjectNode().put("prepared", true));
          ragasRecords.add(record);
        }
        for (EvaluationDatasetCatalog.Question question : dataset.questions()) {
          store.heartbeat(runId);
          var result = rag.execute(QueryCommand.direct(
              new ApiModels.QueryRequest(question.question(), null, null, null),
              collectionWorkspace, AnswerProgress.NONE));
          String outcome = result.outcome().name();
          retrieval.observe(question.expectedSource(), result.response().sources());
          outcomes.put(outcome, outcomes.path(outcome).asInt(0) + 1);
          JsonNode response = json.valueToTree(result.response());
          answerModel = response.path("executionMetadata").path("answerModelId").asText(answerModel);
          if (dataset.mode() == EvaluationDatasetCatalog.Mode.RAGAS) {
            List<JsonNode> contexts = new ArrayList<>();
            response.path("sources").forEach(source -> {
              String excerpt = source.path("excerpt").asText("");
              if (!excerpt.isBlank()) contexts.add(json.stringNode(excerpt));
            });
            if (contexts.isEmpty()) {
              throw new IllegalStateException("No retrieved context for RAGAS case " + question.id());
            }
            JsonNode record = json.createObjectNode()
                .put("user_input", question.question())
                .put("response", response.path("answer").asText())
                .set("retrieved_contexts", json.createArrayNode().addAll(contexts));
            ((tools.jackson.databind.node.ObjectNode) record).put("reference", question.reference());
            store.addRecord(runId, dataset.id(), question.id(), "RAGAS", null, record,
                response.path("executionMetadata"));
            ragasRecords.add(record);
          } else {
            boolean passed = GoldenAssertionEvaluator.passed(question, result);
            if (passed) {
              golden.put("passed", golden.path("passed").asInt() + 1);
            } else {
              golden.put("failed", golden.path("failed").asInt() + 1);
            }
            JsonNode detail = json.createObjectNode()
                .put("answer", response.path("answer").asText())
                .put("negative", question.negative())
                .put("outcome", outcome)
                .set("required", json.valueToTree(question.required()));
            JsonNode record = json.createObjectNode()
                .put("user_input", question.question())
                .put("response", response.path("answer").asText())
                .put("reference", question.reference());
            ((tools.jackson.databind.node.ObjectNode) record)
                .set("retrieved_contexts", response.path("sources"));
            store.addRecord(runId, dataset.id(), question.id(), "GOLDEN", passed, record, detail);
          }
        }
      }
      store.scoring(runId, answerModel);
      var report = json.createObjectNode();
      report.set("golden", golden);
      report.set("query_outcomes", outcomes);
      report.set("source_retrieval", retrieval.report(json));
      String evaluatorModel = null;
      if (!ragasRecords.isEmpty()) {
        UUID collectionWorkspace = workspacesToClean.firstEntry().getKey();
        JsonNode scoreJob = ragas.start(collectionWorkspace, datasetId, ragasRecords);
        UUID jobId = UUID.fromString(scoreJob.path("id").asText());
        store.rememberScoringJob(runId, collectionWorkspace, jobId);
        JsonNode finalJob = awaitRagas(collectionWorkspace, jobId);
        if ("FAILED".equals(finalJob.path("status").asText())) {
          throw new IllegalStateException("RAGAS scoring failed: "
              + finalJob.path("error").asText("unknown"));
        }
        report.set("ragas", finalJob.path("report"));
        evaluatorModel = finalJob.path("report").path("evaluator_model").asText(null);
      }
      store.complete(runId, report, evaluatorModel);
    } catch (RuntimeException failure) {
      logger.warn("Evaluation run {} failed ({})", runId, failure.getClass().getSimpleName());
      store.fail(runId, failure);
    } finally {
      workspacesToClean.forEach((workspace, keys) -> cleanup(subject, workspace, keys));
    }
  }

  private void cleanup(String subject, UUID workspace, List<String> keys) {
    boolean pending = false;
    for (String key : keys) {
      try {
        uploads.delete(key, workspace, subject);
      } catch (RuntimeException failure) {
        pending = true;
        logger.warn("Evaluation upload cleanup pending for {} ({})", workspace, failure.getClass().getSimpleName());
      }
    }
    if (!pending) {
      try {
        store.deleteWorkspace(workspace);
      } catch (RuntimeException failure) {
        logger.warn("Evaluation workspace cleanup pending for {} ({})", workspace, failure.getClass().getSimpleName());
      }
    }
  }

  private void uploadAndIndex(UUID runId, EvaluationDatasetCatalog.LoadedDataset dataset,
      UUID workspaceId, String subject, List<String> uploadedKeys) {
    for (EvaluationDatasetCatalog.Document document : dataset.documents()) {
      store.heartbeat(runId);
      String lower = document.filename().toLowerCase(Locale.ROOT);
      MultipartFile file = new EvaluationFile(document.filename(), contentType(lower, document.contentType()), document.content());
      ApiModels.UploadResponse upload = uploads.upload(file, workspaceId, subject);
      uploadedKeys.add(upload.key());
      ApiModels.IndexingJobResponse job = indexing.enqueueS3(
          new ApiModels.S3IngestRequest(upload.key()), workspaceId, subject);
      job = awaitJob(job.id(), workspaceId, "AWAITING_APPROVAL");
      store.heartbeat(runId);
      indexing.approve(job.id(), workspaceId, subject);
      awaitJob(job.id(), workspaceId, "COMPLETED");
    }
  }

  private ApiModels.IndexingJobResponse awaitJob(UUID id, UUID workspaceId, String expected) {
    long deadline = System.nanoTime() + JOB_TIMEOUT.toNanos();
    while (System.nanoTime() < deadline) {
      ApiModels.IndexingJobResponse job = indexing.get(id, workspaceId);
      if (expected.equals(job.status())) return job;
      if (List.of("FAILED", "DEAD_LETTER", "REJECTED", "CANCELLED").contains(job.status())) {
        throw new IllegalStateException("Indexing job failed: " + job.status());
      }
      sleep(Duration.ofMillis(250));
    }
    throw new IllegalStateException("Indexing job timed out");
  }

  private JsonNode awaitRagas(UUID workspaceId, UUID jobId) {
    long deadline = System.nanoTime() + Duration.ofMinutes(30).toNanos();
    while (System.nanoTime() < deadline) {
      JsonNode job = ragas.get(workspaceId, jobId);
      if (List.of("COMPLETED", "FAILED").contains(job.path("status").asText())) return job;
      sleep(Duration.ofSeconds(2));
    }
    throw new IllegalStateException("RAGAS scoring timed out");
  }

  private static String contentType(String filename, String detected) {
    if (detected != null && !detected.isBlank()) return detected;
    return filename.endsWith(".pdf") ? "application/pdf"
        : filename.endsWith(".png") ? "image/png"
        : filename.endsWith(".csv") ? "text/csv"
        : "text/plain";
  }

  private static void sleep(Duration duration) {
    try {
      Thread.sleep(duration);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Evaluation interrupted", exception);
    }
  }

  private record EvaluationFile(String name, String type, byte[] bytes) implements MultipartFile {
    @Override public String getName() { return name; }
    @Override public String getOriginalFilename() { return name; }
    @Override public String getContentType() { return type; }
    @Override public boolean isEmpty() { return bytes.length == 0; }
    @Override public long getSize() { return bytes.length; }
    @Override public byte[] getBytes() { return bytes.clone(); }
    @Override public InputStream getInputStream() { return new ByteArrayInputStream(bytes); }
    @Override public void transferTo(File destination) throws IOException, IllegalStateException {
      java.nio.file.Files.write(destination.toPath(), bytes);
    }
  }
}
