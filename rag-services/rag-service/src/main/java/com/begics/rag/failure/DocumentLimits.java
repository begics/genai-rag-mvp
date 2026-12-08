package com.begics.rag.failure;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public record DocumentLimits(long fileBytes, int batchFiles, long batchBytes,
                             long storageBytes, long indexBytes, int extractedCharacters) {
  public DocumentLimits(
      @Value("${rag.limits.file-bytes:52428800}") long fileBytes,
      @Value("${rag.limits.batch-files:50}") int batchFiles,
      @Value("${rag.limits.batch-bytes:262144000}") long batchBytes,
      @Value("${rag.limits.storage-bytes:1000000000}") long storageBytes,
      @Value("${rag.limits.index-bytes:1000000000}") long indexBytes,
      @Value("${rag.limits.extracted-characters:2500000}") int extractedCharacters) {
    if (fileBytes < 1 || fileBytes > 52_428_800 || batchFiles < 1 || batchFiles > 50
        || batchBytes < fileBytes || batchBytes > 262_144_000
        || storageBytes < 1 || indexBytes < 1
        || extractedCharacters < 1 || extractedCharacters > 2_500_000) {
      throw new IllegalArgumentException("Invalid document limits or limits above supported maximums");
    }
    this.fileBytes = fileBytes;
    this.batchFiles = batchFiles;
    this.batchBytes = batchBytes;
    this.storageBytes = storageBytes;
    this.indexBytes = indexBytes;
    this.extractedCharacters = extractedCharacters;
  }

  public static DocumentLimits defaults() {
    return new DocumentLimits(52_428_800, 50, 262_144_000, 1_000_000_000, 1_000_000_000, 2_500_000);
  }
}
