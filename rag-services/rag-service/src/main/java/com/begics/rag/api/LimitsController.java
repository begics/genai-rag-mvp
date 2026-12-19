package com.begics.rag.api;

import com.begics.rag.storage.S3DocumentReader;
import com.begics.rag.store.IndexingJobStore;

import com.begics.rag.failure.DocumentLimits;
import com.begics.rag.preparation.scholarly.ScholarlyImportService;
import com.begics.rag.catalog.CatalogSearchService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LimitsController {
  private static final ScholarlyImportService.Availability NO_IMPORT =
      new ScholarlyImportService.Availability(false, false);

  private final DocumentLimits limits;
  private final ObjectProvider<ScholarlyImportService> imports;
  private final ObjectProvider<CatalogSearchService> catalog;

  public LimitsController(DocumentLimits limits, ObjectProvider<ScholarlyImportService> imports,
      ObjectProvider<CatalogSearchService> catalog) {
    this.limits = limits;
    this.imports = imports;
    this.catalog = catalog;
  }

  /**
   * The configured document limits, plus two values clients used to hard-code: the largest file that can be indexed
   * and how many processing attempts a job gets before it is dead-lettered, which paper imports are turned on, and
   * whether catalog search is. Existing fields are unchanged.
   */
  public record LimitsResponse(long fileBytes, int batchFiles, long batchBytes, long storageBytes, long indexBytes,
                               int extractedCharacters, long indexFileBytes, int maxAttempts,
                               ScholarlyImportService.Availability paperImport, boolean catalogSearch) {}

  @GetMapping("/api/limits")
  public LimitsResponse limits() {
    ScholarlyImportService service = imports.getIfAvailable();
    return new LimitsResponse(limits.fileBytes(), limits.batchFiles(), limits.batchBytes(), limits.storageBytes(),
        limits.indexBytes(), limits.extractedCharacters(), S3DocumentReader.MAX_INDEX_DOCUMENT_BYTES,
        IndexingJobStore.MAX_PROCESSING_ATTEMPTS, service == null ? NO_IMPORT : service.availability(),
        catalog.getIfAvailable() != null);
  }
}
