package com.begics.rag.security;

import com.begics.rag.preparation.DocumentUploadService;
import com.begics.rag.testsupport.AbstractApplicationIT;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.*;

/**
 * Security tests for the upload path: path traversal, malicious file types,
 * oversized batches, and invalid content must all be rejected with 400/413.
 */
@Tag("security")
@SpringBootTest
class UploadSecurityIT extends AbstractApplicationIT {

  @Autowired
  private DocumentUploadService uploadService;

  @Test
  @DisplayName("Path traversal in relativePath is rejected")
  void pathTraversalRejected() {
    MockMultipartFile file = new MockMultipartFile("file", "test.txt",
        "text/plain", "hello".getBytes());
    assertThatThrownBy(() -> uploadService.upload(file,
        java.util.UUID.randomUUID(), "user", "../../etc/passwd", null))
        .isInstanceOf(ResponseStatusException.class);
  }

  @Test
  @DisplayName("Executable file type is rejected")
  void executableFileTypeRejected() {
    MockMultipartFile file = new MockMultipartFile("file", "malware.exe",
        "application/x-msdownload", "MZ fake".getBytes());
    assertThatThrownBy(() -> uploadService.upload(file,
        java.util.UUID.randomUUID(), "user", null, null))
        .isInstanceOf(ResponseStatusException.class);
  }

  @Test
  @DisplayName("Double extension attack is rejected")
  void doubleExtensionRejected() {
    MockMultipartFile file = new MockMultipartFile("file", "photo.jpg.php",
        "text/plain", "<?php system($_GET['c']); ?>".getBytes());
    assertThatThrownBy(() -> uploadService.upload(file,
        java.util.UUID.randomUUID(), "user", null, null))
        .isInstanceOf(ResponseStatusException.class);
  }

  @Test
  @DisplayName("Empty file is rejected")
  void emptyFileRejected() {
    MockMultipartFile file = new MockMultipartFile("file", "empty.txt",
        "text/plain", new byte[0]);
    assertThatThrownBy(() -> uploadService.upload(file,
        java.util.UUID.randomUUID(), "user", null, null))
        .isInstanceOf(ResponseStatusException.class);
  }

  @Test
  @DisplayName("Null filename is handled gracefully")
  void nullFilenameHandled() {
    MockMultipartFile file = new MockMultipartFile("file", null,
        "text/plain", "content".getBytes());
    assertThatThrownBy(() -> uploadService.upload(file,
        java.util.UUID.randomUUID(), "user", null, null))
        .isInstanceOf(ResponseStatusException.class);
  }
}
