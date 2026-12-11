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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
  private final ExecutorService executor = Executors.newSingleThreadExecutor(
      Thread.ofPlatform().name("evaluation-run-", 0).factory());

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
    executor.submit(() -> execute(subject, run.id(), dataset));
    return run;
  }

  public List<EvaluationRunStore.RunSummary> list(UUID workspaceId) {
    return store.list(workspaceId);
  }

  public EvaluationRunStore.RunSummary get(UUID workspaceId, UUID runId) {
    return store.get(workspaceId, runId);
  }

  private void execute(String subject, UUID runId, String datasetId) {
    UUID collectionWorkspace = null;
    List<String> uploadedKeys = new ArrayList<>();
    try {
      List<String> ids = "all".equals(datasetId)
          ? catalog.list().stream().filter(item -> !item.id().equals("all") && item.available())
              .map(EvaluationDatasetCatalog.DatasetSummary::id).toList()
          : List.of(datasetId);
      List<EvaluationDatasetCatalog.LoadedDataset> loaded = ids.stream().map(catalog::load).toList();
      int cases = loaded.stream()
          .mapToInt(item -> item.questions().size() + item.preparedRecords().size()).sum();
      String datasetHash = loaded.stream().map(EvaluationDatasetCatalog.LoadedDataset::sha256)
          .sorted().collect(java.util.stream.Collectors.joining(":"));
      store.start(runId, cases, System.getenv().getOrDefault("RAG_RELEASE_SHA", "unknown"), datasetHash);

      var workspace = workspaces.createForSubject(subject, "Evaluation run " + runId.toString().substring(0, 8));
      collectionWorkspace = workspace.id();
      List<JsonNode> ragasRecords = new ArrayList<>();
      var golden = json.createObjectNode();
      golden.put("passed", 0);
      golden.put("failed", 0);
      String answerModel = null;
      for (EvaluationDatasetCatalog.LoadedDataset dataset : loaded) {
        uploadAndIndex(dataset, collectionWorkspace, subject, uploadedKeys);
        for (int index = 0; index < dataset.preparedRecords().size(); index++) {
          JsonNode record = dataset.preparedRecords().get(index);
          store.addRecord(runId, dataset.id(), "record-" + (index + 1), "RAGAS",
              null, record, json.createObjectNode().put("prepared", true));
          ragasRecords.add(record);
        }
        for (EvaluationDatasetCatalog.Question question : dataset.questions()) {
          JsonNode response = query(question.question(), collectionWorkspace);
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
            boolean passed = goldenPassed(question, response.path("answer").asText());
            if (passed) {
              golden.put("passed", golden.path("passed").asInt() + 1);
            } else {
              golden.put("failed", golden.path("failed").asInt() + 1);
            }
            JsonNode detail = json.createObjectNode()
                .put("answer", response.path("answer").asText())
                .put("negative", question.negative())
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
      JsonNode report = json.createObjectNode().set("golden", golden);
      String evaluatorModel = null;
      if (!ragasRecords.isEmpty()) {
        JsonNode scoreJob = ragas.start(collectionWorkspace, datasetId, ragasRecords);
        JsonNode finalJob = awaitRagas(collectionWorkspace, UUID.fromString(scoreJob.path("id").asText()));
        if ("FAILED".equals(finalJob.path("status").asText())) {
          throw new IllegalStateException("RAGAS scoring failed: "
              + finalJob.path("error").asText("unknown"));
        }
        ((tools.jackson.databind.node.ObjectNode) report).set("ragas", finalJob.path("report"));
        evaluatorModel = finalJob.path("report").path("evaluator_model").asText(null);
      }
      store.complete(runId, report, evaluatorModel);
    } catch (Throwable failure) {
      logger.warn("Evaluation run {} failed ({})", runId, failure.getClass().getSimpleName());
      store.fail(runId, failure);
    } finally {
      if (collectionWorkspace != null) {
        try {
          for (String key : uploadedKeys) {
            uploads.delete(key, collectionWorkspace, subject);
          }
          store.deleteWorkspace(collectionWorkspace);
        } catch (RuntimeException failure) {
          logger.warn("Evaluation workspace cleanup failed for run {} ({})",
              runId, failure.getClass().getSimpleName());
        }
      }
    }
  }

  private void uploadAndIndex(EvaluationDatasetCatalog.LoadedDataset dataset,
      UUID workspaceId, String subject, List<String> uploadedKeys) {
    for (EvaluationDatasetCatalog.Document document : dataset.documents()) {
      String lower = document.filename().toLowerCase(Locale.ROOT);
      MultipartFile file = new EvaluationFile(document.filename(), contentType(lower, document.contentType()), document.content());
      ApiModels.UploadResponse upload = uploads.upload(file, workspaceId, subject);
      uploadedKeys.add(upload.key());
      ApiModels.IndexingJobResponse job = indexing.enqueueS3(
          new ApiModels.S3IngestRequest(upload.key()), workspaceId, subject);
      job = awaitJob(job.id(), workspaceId, "AWAITING_APPROVAL");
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

  private JsonNode query(String question, UUID workspaceId) {
    return json.valueToTree(rag.answer(
        QueryCommand.direct(new ApiModels.QueryRequest(question, null, null, null),
            workspaceId, AnswerProgress.NONE)));
  }

  private static boolean goldenPassed(EvaluationDatasetCatalog.Question question, String answer) {
    String normalized = answer.toLowerCase(Locale.ROOT);
    if (question.negative()) {
      return normalized.contains("could not")
          || normalized.contains("cannot determine")
          || normalized.contains("not stated")
          || normalized.contains("not recorded")
          || normalized.contains("do not have enough")
          || normalized.contains("indexed sources");
    }
    return question.required().stream().allMatch(required ->
        normalized.contains(required.toLowerCase(Locale.ROOT)));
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
