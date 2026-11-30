package com.begics.rag.internal;

import com.begics.rag.contract.IndexingTarget;
import com.begics.rag.service.RagService;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "app.internal-service.enabled", havingValue = "true")
@RequestMapping("/internal/indexing")
public class InternalIndexingController {
  private final RagService rag;

  public InternalIndexingController(RagService rag) {
    this.rag = rag;
  }

  @PostMapping("/document")
  public IndexingTarget.IndexingResult indexDocument(
      @Valid @RequestBody IndexingTarget.IndexDocumentRequest request) {
    return rag.indexDocument(request);
  }

  @PostMapping("/reindex")
  public IndexingTarget.ReindexResult reindexMissingEmbeddings(
      @Valid @RequestBody IndexingTarget.ReindexRequest request) {
    return rag.reindexMissingEmbeddings(request);
  }
}
