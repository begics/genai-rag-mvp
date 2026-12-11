package com.begics.rag.preparation;

import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import java.util.List;

/** Adds model-derived retrieval text without changing the source passage shown to users. */
public interface ChunkEnricher {
  List<IndexingChunk> enrich(List<IndexingChunk> chunks);

  static ChunkEnricher disabled() {
    return List::copyOf;
  }
}
