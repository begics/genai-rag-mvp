package com.begics.rag.domain;

public interface DocumentParser {
  boolean available();

  /** Extracts searchable Markdown from a document that has already passed malware scanning. */
  String extract(String filename, String mediaType, byte[] content);
}
