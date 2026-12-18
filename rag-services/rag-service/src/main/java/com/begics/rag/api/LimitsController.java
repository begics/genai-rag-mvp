package com.begics.rag.api;

import com.begics.rag.storage.S3DocumentReader;
import com.begics.rag.store.IndexingJobStore;

import com.begics.rag.failure.DocumentLimits;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LimitsController {
  private final DocumentLimits limits;

  public LimitsController(DocumentLimits limits) {
    this.limits = limits;
  }

  /**
   * The configured document limits, plus two values clients used to hard-code: the largest file that can be indexed
   * and how many processing attempts a job gets before it is dead-lettered. Existing fields are unchanged.
   */
  public record LimitsResponse(long fileBytes, int batchFiles, long batchBytes, long storageBytes, long indexBytes,
                               int extractedCharacters, long indexFileBytes, int maxAttempts) {}

  @GetMapping("/api/limits")
  public LimitsResponse limits() {
    return new LimitsResponse(limits.fileBytes(), limits.batchFiles(), limits.batchBytes(), limits.storageBytes(),
        limits.indexBytes(), limits.extractedCharacters(), S3DocumentReader.MAX_INDEX_DOCUMENT_BYTES,
        IndexingJobStore.MAX_PROCESSING_ATTEMPTS);
  }
}
