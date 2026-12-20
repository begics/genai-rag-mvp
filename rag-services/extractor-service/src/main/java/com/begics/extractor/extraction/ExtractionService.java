package com.begics.extractor.extraction;

import com.begics.docling.DoclingDocumentParser;
import com.begics.rag.domain.DocumentParser;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * Reads a stored object from RustFS, converts it with Docling, and stores the Markdown next to it.
 * Callers must only submit objects that already passed malware scanning in rag-service.
 */
@Service
public class ExtractionService {
  static final long MAX_OBJECT_BYTES = 50L * 1024 * 1024;
  static final int MAX_KEY_BYTES = 1024;
  private static final byte[] PDF_SIGNATURE = "%PDF-".getBytes(StandardCharsets.US_ASCII);

  private final S3Client s3;
  private final DocumentParser parser;
  private final String bucket;
  private final String outputPrefix;
  private final Semaphore permits;

  public ExtractionService(
      S3Client s3,
      DocumentParser parser,
      @Value("${app.s3.bucket}") String bucket,
      @Value("${app.extractor.output-prefix:extracted/}") String outputPrefix,
      @Value("${app.extractor.max-concurrent:2}") int maxConcurrent) {
    if (maxConcurrent < 1) {
      throw new IllegalArgumentException("app.extractor.max-concurrent must be at least 1");
    }
    if (bucket == null || bucket.isBlank()) {
      throw new IllegalArgumentException("app.s3.bucket must be set");
    }
    String prefix = outputPrefix == null ? "" : outputPrefix.strip();
    if (prefix.isEmpty() || prefix.startsWith("/") || prefix.contains("..")) {
      throw new IllegalArgumentException("app.extractor.output-prefix must be a relative, non-empty prefix");
    }
    this.s3 = s3;
    this.parser = parser;
    this.bucket = bucket;
    this.outputPrefix = prefix.endsWith("/") ? prefix : prefix + "/";
    this.permits = new Semaphore(maxConcurrent);
  }

  public ExtractionResult extract(String key) {
    return extract(key, true, null);
  }

  /**
   * Rejects work beyond the configured limit so concurrent 50 MiB buffers cannot exhaust the heap.
   * With {@code store} false the Markdown is only returned; {@code etag} pins the object version the caller scanned.
   */
  public ExtractionResult extract(String key, boolean store, String etag) {
    if (key.startsWith(outputPrefix)) {
      throw new IllegalArgumentException("Extraction output objects cannot be extracted again");
    }
    String outputKey = store ? outputPrefix + key + ".md" : null;
    if (outputKey != null && outputKey.getBytes(StandardCharsets.UTF_8).length > MAX_KEY_BYTES) {
      throw new IllegalArgumentException("Object key is too long for an extraction output key");
    }
    if (!permits.tryAcquire()) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Extractor is busy; retry later");
    }
    try {
      return extractPermitted(key, outputKey, etag == null || etag.isBlank() ? null : etag);
    } finally {
      permits.release();
    }
  }

  private ExtractionResult extractPermitted(String key, String outputKey, String etag) {
    long size = objectSize(key);
    if (size > MAX_OBJECT_BYTES) {
      throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "Object exceeds the 50 MiB extraction limit");
    }
    byte[] content = read(key, etag);
    if (content.length == 0) {
      throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Object is empty");
    }
    String filename = filenameFor(key);
    DocumentParser.Result result = convert(filename, content);
    String markdown = result.markdown();
    if (outputKey != null) {
      try {
        s3.putObject(
            PutObjectRequest.builder().bucket(bucket).key(outputKey).contentType("text/markdown; charset=utf-8").build(),
            RequestBody.fromString(markdown, StandardCharsets.UTF_8));
      } catch (S3Exception exception) {
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not store the extracted Markdown", exception);
      }
    }
    return new ExtractionResult(key, outputKey, markdown.length(), markdown, result.layout());
  }

  /** EPUB goes to Docling as one HTML document; RTF is read here, as Docling has no RTF reader. */
  private DocumentParser.Result convert(String filename, byte[] content) {
    String lower = filename.toLowerCase(Locale.ROOT);
    boolean pdf = startsWithPdfSignature(content);
    try {
      if (!pdf && lower.endsWith(".rtf")) {
        return new DocumentParser.Result(BookFormats.rtfToText(content), null);
      }
      if (!pdf && lower.endsWith(".epub")) {
        String html = BookFormats.epubToHtml(content);
        String name = filename.substring(0, filename.length() - ".epub".length()) + ".html";
        return parser.extractWithLayout(name, "text/html", html.getBytes(StandardCharsets.UTF_8));
      }
    } catch (IllegalArgumentException exception) {
      throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, exception.getMessage(), exception);
    }
    String mediaType;
    try {
      mediaType = mediaTypeFor(filename, pdf);
    } catch (IllegalArgumentException exception) {
      throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported document format", exception);
    }
    return parser.extractWithLayout(filename, mediaType, content);
  }

  private long objectSize(String key) {
    try {
      Long length = s3.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build()).contentLength();
      return length == null ? 0 : length;
    } catch (NoSuchKeyException exception) {
      throw notFound(exception);
    } catch (S3Exception exception) {
      if (exception.statusCode() == 404) {
        throw notFound(exception);
      }
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Object storage is unavailable", exception);
    }
  }

  private byte[] read(String key, String etag) {
    try (InputStream stream = s3.getObject(GetObjectRequest.builder().bucket(bucket).key(key).ifMatch(etag).build())) {
      byte[] content = stream.readNBytes((int) MAX_OBJECT_BYTES + 1);
      if (content.length > MAX_OBJECT_BYTES) {
        throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "Object exceeds the 50 MiB extraction limit");
      }
      return content;
    } catch (NoSuchKeyException exception) {
      throw notFound(exception);
    } catch (S3Exception exception) {
      if (exception.statusCode() == 412) {
        throw new ResponseStatusException(HttpStatus.CONFLICT, "Object changed since it was scanned", exception);
      }
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not read the object from storage", exception);
    } catch (IOException exception) {
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not read the object from storage", exception);
    }
  }

  private static ResponseStatusException notFound(Exception cause) {
    return new ResponseStatusException(HttpStatus.NOT_FOUND, "Object not found", cause);
  }

  static String filenameFor(String key) {
    String name = key.substring(key.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9._ -]", "_").strip();
    if (name.length() > 255) {
      int dot = name.lastIndexOf('.');
      String extension = dot > 0 && name.length() - dot <= 10 ? name.substring(dot) : "";
      name = name.substring(0, 255 - extension.length()) + extension;
    }
    if (name.isEmpty() || name.chars().allMatch(c -> c == '.')) {
      throw new IllegalArgumentException("Object key must end with a file name");
    }
    return name;
  }

  static boolean startsWithPdfSignature(byte[] content) {
    return content.length >= PDF_SIGNATURE.length
        && Arrays.equals(content, 0, PDF_SIGNATURE.length, PDF_SIGNATURE, 0, PDF_SIGNATURE.length);
  }

  static String mediaTypeFor(String filename, boolean pdfSignature) {
    return DoclingDocumentParser.mediaTypeFor(filename, pdfSignature);
  }
}
