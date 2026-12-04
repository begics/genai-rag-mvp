package com.begics.extractor.extraction;

import com.begics.rag.domain.DocumentLayout;

public record ExtractionResult(String key, String outputKey, int characters, String markdown, DocumentLayout layout) {
  public ExtractionResult(String key, String outputKey, int characters, String markdown) {
    this(key, outputKey, characters, markdown, null);
  }
}
