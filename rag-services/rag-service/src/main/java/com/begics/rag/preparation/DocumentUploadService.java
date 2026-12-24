package com.begics.rag.preparation;


import com.begics.rag.contract.ApiModels;
import com.begics.rag.domain.IdempotencyConflictException;
import com.begics.rag.domain.IdempotencyKeys;
import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.failure.DocumentLimits;
import com.begics.rag.storage.S3ObjectWriter;
import com.begics.rag.store.UploadedObjectStore;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Writer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.json.JsonMapper;

import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class DocumentUploadService {
  private static final Logger logger = LoggerFactory.getLogger(DocumentUploadService.class);
  public static final long MAX_FILE_BYTES = 50L * 1024 * 1024;
  public static final int MAX_BATCH_FILES = 50;
  public static final long MAX_BATCH_BYTES = 250L * 1024 * 1024;
  private static final Map<String, FileType> ALLOWED_TYPES = Map.ofEntries(
      Map.entry("txt", new FileType("text/plain", true)),
      Map.entry("md", new FileType("text/markdown", true)),
      Map.entry("csv", new FileType("text/csv", true)),
      Map.entry("pdf", new FileType("application/pdf", true)),
      Map.entry("png", new FileType("image/png", true)),
      Map.entry("jpg", new FileType("image/jpeg", true)),
      Map.entry("jpeg", new FileType("image/jpeg", true)),
      Map.entry("docx", new FileType(
          "application/vnd.openxmlformats-officedocument.wordprocessingml.document", true)),
      Map.entry("pptx", new FileType(
          "application/vnd.openxmlformats-officedocument.presentationml.presentation", true)),
      Map.entry("xlsx", new FileType(
          "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", true)),
      Map.entry("epub", new FileType("application/epub+zip", true)),
      Map.entry("rtf", new FileType("application/rtf", true)),
      Map.entry("html", new FileType("text/html", true)),
      Map.entry("htm", new FileType("text/html", true)),
      Map.entry("json", new FileType("application/json", true)),
      Map.entry("mp4", new FileType("video/mp4", false, true)),
      Map.entry("webm", new FileType("video/webm", false, true)),
      Map.entry("mp3", new FileType("audio/mpeg", false, true)),
      Map.entry("opus", new FileType("audio/ogg", false, true)),
      Map.entry("wma", new FileType("audio/x-ms-wma", false, true)),
      Map.entry("wav", new FileType("audio/wav", false, true)),
      Map.entry("m4a", new FileType("audio/mp4", false, true)),
      Map.entry("aac", new FileType("audio/aac", false, true)),
      Map.entry("ogg", new FileType("audio/ogg", false, true)),
      Map.entry("flac", new FileType("audio/flac", false, true)));

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final S3ObjectWriter objectWriter;
  private final UploadedObjectStore uploadedObjects;
  private final StorageQuotaService storageQuota;
  private final SpeechTranscription transcription;
  private final TransactionOperations transactions;
  private final DocumentLimits limits;

  @org.springframework.beans.factory.annotation.Autowired
  public DocumentUploadService(
      S3ObjectWriter objectWriter, UploadedObjectStore uploadedObjects, StorageQuotaService storageQuota,
      SpeechTranscription transcription, TransactionOperations transactions,
      DocumentLimits limits) {
    this.objectWriter = objectWriter;
    this.uploadedObjects = uploadedObjects;
    this.storageQuota = storageQuota;
    this.transcription = transcription;
    this.transactions = transactions;
    this.limits = limits;
  }

  public DocumentUploadService(
      S3ObjectWriter objectWriter, UploadedObjectStore uploadedObjects, StorageQuotaService storageQuota,
      SpeechTranscription transcription, TransactionOperations transactions) {
    this(objectWriter, uploadedObjects, storageQuota, transcription, transactions, DocumentLimits.defaults());
  }

  public ApiModels.UploadResponse upload(MultipartFile file, UUID workspaceId, String subject) {
    return upload(file, workspaceId, subject, null);
  }

  public ApiModels.UploadResponse upload(
      MultipartFile file, UUID workspaceId, String subject, String relativePath) {
    return upload(file, workspaceId, subject, relativePath, null);
  }

  public ApiModels.UploadResponse upload(
      MultipartFile file, UUID workspaceId, String subject, String relativePath, String idempotencyKey) {
    Prepared prepared = withoutDuplicates(List.of(prepare(file, workspaceId, subject, relativePath, idempotencyKey)))
        .getFirst();
    if (prepared.existing() != null) {
      return prepared.existing();
    }
    return storePrepared(List.of(prepared)).getFirst();
  }

  public List<ApiModels.UploadResponse> uploadBatch(
      List<MultipartFile> files, List<String> relativePaths,
      UUID workspaceId, String subject, String idempotencyKey) {
    if (files == null || files.isEmpty()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose at least one file to upload");
    }
    if (files.size() > limits.batchFiles()) {
      throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,
          "An upload batch can contain at most " + limits.batchFiles() + " files. Select fewer files and retry.");
    }
    if (relativePaths != null && relativePaths.size() != files.size()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Each uploaded file must have one relative path");
    }
    try {
      IdempotencyKeys.hash(idempotencyKey);
    } catch (IllegalArgumentException exception) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage(), exception);
    }
    long totalBytes = 0;
    for (MultipartFile file : files) {
      if (file == null || file.isEmpty()) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose non-empty files to upload");
      }
      if (file.getSize() > limits.fileBytes()) {
        throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,
            "A file exceeds the " + limits.fileBytes() + " byte limit. Choose a smaller file and retry.");
      }
      totalBytes = Math.addExact(totalBytes, file.getSize());
      if (totalBytes > limits.batchBytes()) {
        throw new ResponseStatusException(
            HttpStatus.CONTENT_TOO_LARGE,
            "The batch exceeds " + limits.batchBytes() + " bytes. Select fewer or smaller files and retry.");
      }
    }

    // Validation and hashing run before the transaction so no DB connection is held while reading files.
    List<Prepared> prepared = new ArrayList<>(files.size());
    for (int i = 0; i < files.size(); i++) {
      String relativePath = relativePaths == null ? null : relativePaths.get(i);
      String fileIdempotencyKey = idempotencyKey == null
          ? null : IdempotencyKeys.fingerprint("UPLOAD_BATCH", idempotencyKey, Integer.toString(i));
      prepared.add(prepare(files.get(i), workspaceId, subject, relativePath, fileIdempotencyKey));
    }
    return storePrepared(withoutDuplicates(prepared));
  }

  /**
   * Runs once every file is validated. A file whose bytes are already in the workspace, or earlier in the same batch,
   * points at that file instead of being stored, screened and indexed a second time.
   */
  private List<Prepared> withoutDuplicates(List<Prepared> prepared) {
    List<Prepared> result = new ArrayList<>(prepared.size());
    java.util.Map<String, Prepared> firstByContent = new java.util.HashMap<>();
    for (Prepared item : prepared) {
      if (item.existing() != null) {
        result.add(item);
        continue;
      }
      var stored = uploadedObjects.findByContent(item.workspaceId(), item.contentSha256());
      Prepared first = firstByContent.putIfAbsent(item.contentSha256(), item);
      if (stored.isPresent()) {
        result.add(item.answeredBy(duplicateResponse(stored.get(), item.filename(), item.fileType(),
            item.file().getSize())));
      } else if (first != null) {
        result.add(item.answeredBy(duplicateResponse(first.key(), item.filename(), item.fileType(),
            item.file().getSize(), first.filename())));
      } else {
        result.add(item);
      }
    }
    return result;
  }

  private List<ApiModels.UploadResponse> storePrepared(List<Prepared> prepared) {
    List<String> keys = prepared.stream().filter(item -> item.existing() == null).map(Prepared::key).toList();
    var unwritten = new ArrayList<>(keys);
    if (!keys.isEmpty()) uploadedObjects.reserveUploads(keys);
    try {
      return transactions.execute(status -> {
        keys.forEach(uploadedObjects::lockUpload);
        // One quota check for every new file of the batch: it lists the owned prefixes once under the
        // user's advisory lock, and the same lock keeps usage unchanged until the writes below commit.
        long incomingBytes = prepared.stream().filter(item -> item.existing() == null)
            .mapToLong(item -> item.file().getSize()).sum();
        if (incomingBytes > 0) {
          storageQuota.checkS3Upload(prepared.get(0).subject(), prepared.get(0).workspaceId(), incomingBytes);
        }
        List<ApiModels.UploadResponse> uploads = new ArrayList<>(prepared.size());
        for (Prepared upload : prepared) {
          uploads.add(upload.existing() != null ? upload.existing() : store(upload, unwritten));
        }
        return List.copyOf(uploads);
      });
    } catch (RuntimeException failure) {
      if (!unwritten.isEmpty()) {
        try {
          uploadedObjects.releaseUnwritten(unwritten);
        } catch (org.springframework.dao.DataAccessException cleanup) {
          failure.addSuppressed(cleanup);
          logger.warn("Unused upload reservations deferred to scheduled cleanup ({})", cleanup.getClass().getSimpleName());
        }
      }
      throw failure;
    }
  }

  private Prepared prepare(
      MultipartFile file, UUID workspaceId, String subject, String relativePath, String idempotencyKey) {
    if (file.isEmpty()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a non-empty file to upload");
    }
    if (file.getSize() > limits.fileBytes()) {
      throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,
          "The file exceeds the " + limits.fileBytes() + " byte limit. Choose a smaller file and retry.");
    }

    String requestedFilename = file.getOriginalFilename() == null
        ? "" : file.getOriginalFilename().replace('\\', '/');
    String filename = StringUtils.getFilename(requestedFilename);
    filename = filename == null ? "" : FileNames.spellOutAscii(filename)
        .replaceAll("[^A-Za-z0-9._ -]", "_")
        .replaceAll("^[. ]+|[. ]+$", "");
    String extension = extensionOf(filename);
    FileType fileType = ALLOWED_TYPES.get(extension);
    if (fileType == null) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
          "Supported file types are text, PDF, DOCX/XLSX/PPTX, PNG/JPEG images, video, and audio files");
    }
    validateContent(file, extension);
    String objectPath = objectPath(relativePath, filename);
    String keyHash;
    try {
      keyHash = IdempotencyKeys.hash(idempotencyKey);
    } catch (IllegalArgumentException exception) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage(), exception);
    }
    String contentSha256 = contentHash(file);
    String fingerprint = keyHash == null ? null : IdempotencyKeys.fingerprint(
        subject, filename, fileType.contentType(), objectPath, Long.toString(file.getSize()), contentSha256);
    ApiModels.UploadResponse existingResponse = null;
    if (keyHash != null) {
      var existing = uploadedObjects.findIdempotent(workspaceId, subject, keyHash);
      if (existing.isPresent()) {
        if (!fingerprint.equals(existing.get().fingerprint())) {
          throw new ResponseStatusException(HttpStatus.CONFLICT, new IdempotencyConflictException().getMessage());
        }
        existingResponse = uploadResponse(existing.get().key(), filename, fileType, file.getSize());
      }
    }
    String key = keyHash == null
        ? "uploads/" + workspaceId + "/" + UUID.randomUUID() + "/" + objectPath
        : "uploads/" + workspaceId + "/" + IdempotencyKeys.fingerprint(subject) + "/"
            + keyHash + "/" + UUID.randomUUID() + "/" + objectPath;
    return new Prepared(file, workspaceId, subject, filename, fileType, key, keyHash, fingerprint,
        contentSha256, existingResponse);
  }

  // Runs inside the transaction after the batch quota check, which holds the user's advisory lock,
  // so the PUT must happen before that lock is released to keep concurrent uploads within quota.
  private ApiModels.UploadResponse store(Prepared prepared, List<String> unwritten) {
    MultipartFile file = prepared.file();
    UUID workspaceId = prepared.workspaceId();
    String subject = prepared.subject();
    String keyHash = prepared.keyHash();
    String fingerprint = prepared.fingerprint();
    String filename = prepared.filename();
    FileType fileType = prepared.fileType();
    String key = prepared.key();
    // Even a failed PUT can have reached RustFS.
    unwritten.remove(key);
    objectWriter.write(key, fileType.contentType(), file);
    AtomicBoolean compensationStarted = new AtomicBoolean();
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        @Override
        public void afterCompletion(int status) {
          if (status == STATUS_ROLLED_BACK) {
            compensateOnce(key, null, compensationStarted);
          }
        }
      });
    }
    try {
      if (keyHash == null) {
        uploadedObjects.record(key, workspaceId, subject, prepared.contentSha256());
      } else if (!uploadedObjects.record(key, workspaceId, subject, keyHash, fingerprint, prepared.contentSha256())) {
        var existing = uploadedObjects.findIdempotent(workspaceId, subject, keyHash)
            .orElseThrow(() -> new IllegalStateException("Idempotent upload could not be loaded"));
        if (!fingerprint.equals(existing.fingerprint())) {
          compensateOnce(key, null, compensationStarted);
          throw new ResponseStatusException(HttpStatus.CONFLICT, new IdempotencyConflictException().getMessage());
        }
        if (key.equals(existing.key())) {
          uploadedObjects.finishUpload(key);
          compensationStarted.set(true);
        } else {
          compensateOnce(key, null, compensationStarted);
        }
        return uploadResponse(existing.key(), filename, fileType, file.getSize());
      }
      uploadedObjects.finishUpload(key);
    } catch (RuntimeException exception) {
      if (!(exception instanceof ResponseStatusException statusException)
          || statusException.getStatusCode() != HttpStatus.CONFLICT) {
        compensateOnce(key, exception, compensationStarted);
      }
      throw exception;
    }
    return uploadResponse(key, filename, fileType, file.getSize());
  }

  private ApiModels.UploadResponse duplicateResponse(String existingKey, String filename, FileType fileType, long size) {
    return duplicateResponse(existingKey, filename, fileType, size, existingKey.substring(existingKey.lastIndexOf('/') + 1));
  }

  private ApiModels.UploadResponse duplicateResponse(
      String existingKey, String filename, FileType fileType, long size, String existingName) {
    return new ApiModels.UploadResponse(existingKey, filename, fileType.contentType(), size,
        fileType.indexable() || (fileType.transcribable() && transcription.available()), existingName);
  }

  private ApiModels.UploadResponse uploadResponse(String key, String filename, FileType fileType, long size) {
    return new ApiModels.UploadResponse(key, filename, fileType.contentType(), size,
        fileType.indexable() || (fileType.transcribable() && transcription.available()));
  }

  private void compensate(String key, RuntimeException originalFailure) {
    try {
      objectWriter.delete(key);
    } catch (RuntimeException cleanupFailure) {
      logger.error("Orphan S3 upload cleanup failed ({})", cleanupFailure.getClass().getSimpleName());
      if (originalFailure != null) {
        originalFailure.addSuppressed(cleanupFailure);
      }
    }
  }

  private void compensateOnce(String key, RuntimeException originalFailure, AtomicBoolean started) {
    if (started.compareAndSet(false, true)) {
      compensate(key, originalFailure);
    }
  }

  private static String contentHash(MultipartFile file) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      try (var input = file.getInputStream()) {
        byte[] buffer = new byte[8_192];
        int read;
        while ((read = input.read(buffer)) != -1) {
          digest.update(buffer, 0, read);
        }
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is not available", exception);
    } catch (IOException exception) {
      throw new IllegalStateException("Failed to fingerprint uploaded file", exception);
    }
  }

  private static String objectPath(String relativePath, String filename) {
    if (relativePath == null || relativePath.isBlank()) {
      return filename;
    }
    String normalized = relativePath.replace('\\', '/');
    if (normalized.startsWith("/") || normalized.length() > 2_000
        || normalized.chars().anyMatch(Character::isISOControl)) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid directory-relative file path");
    }
    List<String> segments = new ArrayList<>();
    for (String segment : normalized.split("/", -1)) {
      if (segment.isBlank() || segment.equals(".") || segment.equals("..")) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid directory-relative file path");
      }
      String safeSegment = FileNames.spellOutAscii(segment).replaceAll("[^A-Za-z0-9._ -]", "_")
          .replaceAll("^[. ]+|[. ]+$", "");
      if (safeSegment.isBlank()) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid directory-relative file path");
      }
      segments.add(safeSegment);
    }
    if (!segments.getLast().equals(filename)) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Relative path filename does not match upload");
    }
    return segments.size() > 1
        ? String.join("/", segments.subList(1, segments.size()))
        : filename;
  }

  public void delete(String key, UUID workspaceId, String subject) {
    storageQuota.delete(subject, workspaceId, key);
  }

  private static String extensionOf(String filename) {
    int dot = filename.lastIndexOf('.');
    return dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
  }

  private static void validateContent(MultipartFile file, String extension) {
    try (InputStream input = file.getInputStream()) {
      if (extension.equals("json")) {
        validateJson(input);
      } else if (isText(extension)) {
        validateUtf8(input);
      } else {
        byte[] signature = input.readNBytes(64);
        if (!matchesSignature(extension, signature)) {
          throw invalidContent();
        }
      }
    } catch (CharacterCodingException exception) {
      throw invalidContent();
    } catch (IOException exception) {
      throw new IllegalStateException("Failed to inspect uploaded file", exception);
    }
  }

  private static void validateUtf8(InputStream input) throws IOException {
    try (InputStreamReader reader = new InputStreamReader(input,
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT))) {
      // Read to EOF so malformed UTF-8 anywhere in the file is rejected.
      reader.transferTo(Writer.nullWriter());
    }
  }

  private static boolean isText(String extension) {
    return switch (extension) {
      case "txt", "md", "csv", "html", "htm" -> true;
      default -> false;
    };
  }

  /** One complete JSON value in UTF-8; the parser reads it as a stream, so large files are not held in memory. */
  private static void validateJson(InputStream input) throws IOException {
    try (JsonParser parser = JSON.createParser(new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)))) {
      if (parser.nextToken() == null) {
        throw invalidContent();
      }
      parser.skipChildren();
      if (parser.nextToken() != null) {
        throw invalidContent();
      }
    } catch (JacksonException exception) {
      throw invalidContent();
    }
  }

  private static boolean matchesSignature(String extension, byte[] bytes) {
    return switch (extension) {
      case "pdf" -> startsWith(bytes, "%PDF-".getBytes(StandardCharsets.US_ASCII));
      case "docx", "pptx", "xlsx" -> isZip(bytes);
      // An EPUB is a ZIP whose first, uncompressed entry is "mimetype" holding the EPUB media type.
      case "epub" -> isZip(bytes) && asciiAt(bytes, 30, "mimetypeapplication/epub+zip");
      case "rtf" -> asciiAt(bytes, 0, "{\\rtf");
      case "png" -> startsWith(bytes,
          new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a});
      case "jpg", "jpeg" -> bytes.length >= 3
          && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff;
      case "mp4", "m4a", "m4v", "mov" -> bytes.length >= 12
          && asciiAt(bytes, 4, "ftyp")
          && (!extension.equals("mov") || asciiAt(bytes, 8, "qt  "));
      case "webm" -> startsWith(bytes, new byte[] {0x1a, 0x45, (byte) 0xdf, (byte) 0xa3});
      case "wav" -> bytes.length >= 12 && asciiAt(bytes, 0, "RIFF") && asciiAt(bytes, 8, "WAVE");
      case "ogg", "opus" -> asciiAt(bytes, 0, "OggS");
      case "wma" -> startsWith(bytes, new byte[] {
          0x30, 0x26, (byte) 0xb2, 0x75, (byte) 0x8e, 0x66, (byte) 0xcf, 0x11,
          (byte) 0xa6, (byte) 0xd9, 0x00, (byte) 0xaa, 0x00, 0x62, (byte) 0xce, 0x6c
      });
      case "flac" -> asciiAt(bytes, 0, "fLaC");
      case "mp3" -> asciiAt(bytes, 0, "ID3") || hasMpegFrameSync(bytes);
      case "aac" -> hasMpegFrameSync(bytes);
      default -> false;
    };
  }

  private static boolean startsWith(byte[] bytes, byte[] prefix) {
    if (bytes.length < prefix.length) {
      return false;
    }
    for (int i = 0; i < prefix.length; i++) {
      if (bytes[i] != prefix[i]) {
        return false;
      }
    }
    return true;
  }

  private static boolean asciiAt(byte[] bytes, int offset, String value) {
    return offset + value.length() <= bytes.length
        && new String(bytes, offset, value.length(), StandardCharsets.US_ASCII).equals(value);
  }

  private static boolean hasMpegFrameSync(byte[] bytes) {
    return bytes.length >= 2 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xe0) == 0xe0;
  }

  private static boolean isZip(byte[] bytes) {
    return bytes.length >= 4
        && bytes[0] == 'P' && bytes[1] == 'K'
        && ((bytes[2] == 3 && bytes[3] == 4)
            || (bytes[2] == 5 && bytes[3] == 6)
            || (bytes[2] == 7 && bytes[3] == 8));
  }

  private static ResponseStatusException invalidContent() {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST,
        "File content does not match its supported file type");
  }

  private record Prepared(
      MultipartFile file, UUID workspaceId, String subject, String filename, FileType fileType,
      String key, String keyHash, String fingerprint, String contentSha256, ApiModels.UploadResponse existing) {
    Prepared answeredBy(ApiModels.UploadResponse response) {
      return new Prepared(file, workspaceId, subject, filename, fileType, key, keyHash, fingerprint, contentSha256,
          response);
    }
  }

  private record FileType(String contentType, boolean indexable, boolean transcribable) {
    FileType(String contentType, boolean indexable) {
      this(contentType, indexable, false);
    }
  }
}
