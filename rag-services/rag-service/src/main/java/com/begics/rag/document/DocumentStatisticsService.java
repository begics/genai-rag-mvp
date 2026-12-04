package com.begics.rag.document;

import com.begics.rag.store.DocumentStatisticsStore;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class DocumentStatisticsService {
  private final DocumentStatisticsStore store;

  public DocumentStatisticsService(DocumentStatisticsStore store) {
    this.store = store;
  }

  public Statistics get(UUID workspaceId, UUID documentId) {
    var result = store.find(workspaceId, documentId)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document not found"));
    return new Statistics(result.characters(), result.letters(), result.words(),
        result.physicalPages(), result.detectedPictures(), result.detectedTables(), result.slideCount(),
        "approved extracted text", result.characters() != null);
  }

  public record Statistics(Long characters, Long letters, Long words, Integer physicalPages,
                           Integer detectedPictures, Integer detectedTables, Integer slideCount,
                           String basis, boolean available) {}
}
