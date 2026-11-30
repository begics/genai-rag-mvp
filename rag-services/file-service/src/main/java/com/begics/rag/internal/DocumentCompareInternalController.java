package com.begics.rag.internal;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.contract.FileWorkflowDocumentComparison;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "app.internal-service.enabled", havingValue = "true")
@RequestMapping("/internal/documents/compare")
public class DocumentCompareInternalController {
  private final FileWorkflowDocumentComparison comparison;

  public DocumentCompareInternalController(FileWorkflowDocumentComparison comparison) {
    this.comparison = comparison;
  }

  @PostMapping
  public ApiModels.DocumentCompareResponse compare(@RequestBody CompareRequest request) {
    return comparison.compare(request.request(), request.workspaceId());
  }

  public record CompareRequest(ApiModels.DocumentCompareRequest request, UUID workspaceId) {}
}
