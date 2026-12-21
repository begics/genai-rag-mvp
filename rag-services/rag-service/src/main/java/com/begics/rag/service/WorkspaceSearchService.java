package com.begics.rag.service;

import com.begics.rag.retrieval.RetrievalRequest;
import com.begics.rag.retrieval.Retriever;
import com.begics.rag.store.DocumentStore;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Retrieval without an answer: the best passages of a workspace for a query. */
@Service
public class WorkspaceSearchService {
  private final Retriever retriever;

  public WorkspaceSearchService(Retriever retriever) {
    this.retriever = retriever;
  }

  /** {@code source} is the file name only; {@code page} is null when the passage has no page. */
  public record Hit(String documentId, String source, int passage, Integer page, double score, String text) {}

  public List<Hit> search(UUID workspaceId, String query, int limit) {
    var result = retriever.retrieve(new RetrievalRequest(query, List.of(query), workspaceId,
        new DocumentStore.DocumentFilter(null, null), null));
    return result.chunks().stream().limit(limit)
        .map(chunk -> new Hit(chunk.documentId(), chunk.source().substring(chunk.source().lastIndexOf('/') + 1),
            chunk.chunk() + 1, chunk.pageNumber(), chunk.score(), chunk.content()))
        .toList();
  }
}
