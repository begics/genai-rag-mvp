package com.begics.rag.preparation.scholarly;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.springframework.web.multipart.MultipartFile;

/**
 * A downloaded PDF in a temporary file, presented as an upload so it takes the same path as a file a user picks:
 * name cleaning, signature check, quota, storage and screening.
 */
final class DownloadedPdf implements MultipartFile {
  private final Path path;
  private final String filename;
  private final long size;

  DownloadedPdf(Path path, String filename, long size) {
    this.path = path;
    this.filename = filename;
    this.size = size;
  }

  @Override
  public String getName() {
    return "file";
  }

  @Override
  public String getOriginalFilename() {
    return filename;
  }

  @Override
  public String getContentType() {
    return "application/pdf";
  }

  @Override
  public boolean isEmpty() {
    return size == 0;
  }

  @Override
  public long getSize() {
    return size;
  }

  @Override
  public byte[] getBytes() throws IOException {
    return Files.readAllBytes(path);
  }

  @Override
  public InputStream getInputStream() throws IOException {
    return Files.newInputStream(path);
  }

  @Override
  public void transferTo(File destination) throws IOException {
    Files.copy(path, destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
  }
}
