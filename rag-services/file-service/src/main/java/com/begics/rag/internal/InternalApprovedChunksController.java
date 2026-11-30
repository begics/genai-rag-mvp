package com.begics.rag.internal;

import com.begics.rag.contract.IndexingTarget.IndexingChunkArtifact;
import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.store.IndexingJobStore;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ConditionalOnProperty(name = "app.internal-service.enabled", havingValue = "true")
@RequestMapping("/internal/indexing/jobs")
public class InternalApprovedChunksController {
  private final IndexingJobStore jobs;
  private final S3ObjectWriter objects;

  public InternalApprovedChunksController(IndexingJobStore jobs, S3ObjectWriter objects) {
    this.jobs = jobs;
    this.objects = objects;
  }

  @GetMapping(value = "/{jobId}/approved-chunks", produces = MediaType.APPLICATION_JSON_VALUE)
  public IndexingChunkArtifact approvedChunks(@PathVariable UUID jobId, @RequestParam UUID workspaceId) {
    var job = jobs.get(jobId, workspaceId)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Indexing job not found"));
    if (!"PROCESSING".equals(job.status()) || job.reviewedAt() == null
        || job.chunksRef() == null || job.chunksRef().isBlank()) {
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Approved chunks are not available for this job");
    }
    return objects.readApprovedChunks(job.chunksRef(), workspaceId, jobId);
  }
}
