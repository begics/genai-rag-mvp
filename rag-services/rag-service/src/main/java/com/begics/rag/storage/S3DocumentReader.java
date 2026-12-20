package com.begics.rag.storage;

import com.begics.rag.domain.DocumentParser;
import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.domain.TranscriptionFormats;
import com.begics.rag.failure.DocumentLimits;
import com.begics.rag.observability.TraceOperations;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Locale;
import java.util.function.Consumer;

@Component
public class S3DocumentReader {
  public static final int MAX_INDEX_DOCUMENT_BYTES = 50 * 1024 * 1024;
  public static final int MAX_EXTRACTED_CHARACTERS = 2_500_000;
  private static final long MAX_IMAGE_PIXELS = 20_000_000;
  private static final byte[] PDF_SIGNATURE = "%PDF-".getBytes(StandardCharsets.US_ASCII);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final S3Client s3;
  private final String bucket;
  private final SpeechTranscription transcription;
  private final FileMalwareScanner malwareScanner;
  private final ExtractorClient extractor;
  private final TraceOperations tracing;
  private final DocumentLimits limits;

  @org.springframework.beans.factory.annotation.Autowired
  public S3DocumentReader(
      S3Client s3,
      @Value("${app.s3.bucket}") String bucket,
      SpeechTranscription transcription,
      FileMalwareScanner malwareScanner,
      ExtractorClient extractor,
      TraceOperations tracing,
      DocumentLimits limits) {
    this.s3 = s3;
    this.bucket = bucket;
    this.transcription = transcription;
    this.malwareScanner = malwareScanner;
    this.extractor = java.util.Objects.requireNonNull(extractor, "Extractor client is required");
    this.tracing = tracing;
    this.limits = limits;
  }

  public S3DocumentReader(
      S3Client s3, String bucket, SpeechTranscription transcription, FileMalwareScanner malwareScanner,
      ExtractorClient extractor, TraceOperations tracing) {
    this(s3, bucket, transcription, malwareScanner, extractor, tracing, DocumentLimits.defaults());
  }

  S3DocumentReader(
      S3Client s3,
      String bucket,
      SpeechTranscription transcription,
      FileMalwareScanner malwareScanner,
      ExtractorClient extractor) {
    this(s3, bucket, transcription, malwareScanner, extractor, TraceOperations.noop());
  }

  public String read(String key) {
    return read(key, ignored -> {});
  }

  public String read(String key, Consumer<ReadStage> stageUpdater) {
    return readWithLayout(key, stageUpdater).markdown();
  }

  public DocumentParser.Result readWithLayout(String key, Consumer<ReadStage> stageUpdater) {
    byte[] content;
    String etag;
    try (ResponseInputStream<GetObjectResponse> object = s3.getObject(GetObjectRequest.builder()
        .bucket(bucket)
        .key(key)
        .build())) {
      etag = object.response().eTag();
      Long declaredLength = object.response().contentLength();
      if (declaredLength != null && declaredLength > MAX_INDEX_DOCUMENT_BYTES) {
        object.abort();
        throw tooLargeToIndex();
      }
      content = object.readNBytes(MAX_INDEX_DOCUMENT_BYTES + 1);
      if (content.length > MAX_INDEX_DOCUMENT_BYTES) {
        throw tooLargeToIndex();
      }
    } catch (NoSuchKeyException e) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "S3 object not found", e);
    } catch (IOException e) {
      throw new IllegalStateException("Failed to read S3 object", e);
    } catch (S3Exception e) {
      if (e.statusCode() == 404) {
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "S3 object not found", e);
      }
      throw e;
    }

    stageUpdater.accept(ReadStage.SCANNING);
    tracing.span("document.malware_scan", () -> malwareScanner.scan(content));
    if (TranscriptionFormats.supports(key)) {
      if (!transcription.available()) {
        throw new ResponseStatusException(
            HttpStatus.BAD_REQUEST, "Audio/video transcription is not configured for this application");
      }
      return tracing.span("document.transcription", span -> {
        span.setAttribute("document.media_type", "audio_video");
        String text = transcription.transcribe(key.substring(key.lastIndexOf('/') + 1), content);
        if (text == null || text.isBlank()) {
          throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Transcription returned no text");
        }
        if (text.length() > limits.extractedCharacters()) {
          throw new ResponseStatusException(
              HttpStatus.CONTENT_TOO_LARGE, extractionLimitMessage());
        }
        return new DocumentParser.Result(text, null);
      });
    }
    if (isDoclingDocument(key, content)) {
      String filename = key.substring(key.lastIndexOf('/') + 1);
      if (filename.toLowerCase(Locale.ROOT).endsWith(".png")
          || filename.toLowerCase(Locale.ROOT).endsWith(".jpg")
          || filename.toLowerCase(Locale.ROOT).endsWith(".jpeg")) {
        validateImage(content);
      }
      stageUpdater.accept(ReadStage.DOCLING);
      if (etag == null || etag.isBlank()) {
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Cannot pin scanned object for extraction");
      }
      return tracing.span("document.docling.extraction", span -> {
        span.setAttribute("document.extraction_route", "extractor-service");
        // The ETag pins the extractor to the exact object version that was scanned above.
        DocumentParser.Result result = extractor.extractWithLayout(key, etag);
        if (result == null) {
          throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Document extractor returned no result");
        }
        String text = result.markdown();
        if (text == null || text.isBlank()) {
          throw new ResponseStatusException(
              HttpStatus.UNPROCESSABLE_CONTENT, "Docling returned no readable document text");
        }
        if (text.length() > limits.extractedCharacters()) {
          throw new ResponseStatusException(
              HttpStatus.CONTENT_TOO_LARGE, extractionLimitMessage());
        }
        span.setAttribute("document.extracted_character_count", text.length());
        return result;
      });
    }

    try {
      String text = StandardCharsets.UTF_8.newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(content))
          .toString();
      if (key.toLowerCase(Locale.ROOT).endsWith(".json")) {
        text = indentedJson(text);
      }
      if (text.length() > limits.extractedCharacters()) {
        throw new ResponseStatusException(
            HttpStatus.CONTENT_TOO_LARGE, extractionLimitMessage());
      }
      return new DocumentParser.Result(text, null);
    } catch (CharacterCodingException e) {
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "S3 object must be UTF-8 text or a supported Docling document", e);
    }
  }

  private String extractionLimitMessage() {
    return "Document exceeds the " + limits.extractedCharacters()
        + " character extraction limit. Split or shorten it, then submit it again.";
  }

  public void validateIndexableSize(String key) {
    try {
      long size = s3.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build()).contentLength();
      if (size > MAX_INDEX_DOCUMENT_BYTES) {
        throw tooLargeToIndex();
      }
    } catch (NoSuchKeyException exception) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "S3 object not found", exception);
    } catch (S3Exception exception) {
      if (exception.statusCode() == 404) {
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "S3 object not found", exception);
      }
      throw exception;
    }
  }

  private static boolean isDoclingDocument(String key, byte[] content) {
    String lower = key.toLowerCase(Locale.ROOT);
    return isPdf(content) || lower.endsWith(".pdf")
        || lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
        || lower.endsWith(".docx") || lower.endsWith(".pptx") || lower.endsWith(".xlsx")
        || lower.endsWith(".epub") || lower.endsWith(".rtf") || lower.endsWith(".html") || lower.endsWith(".htm");
  }

  /** JSON is indexed indented, one value per line, so chunks split between values instead of inside a long line. */
  private static String indentedJson(String json) {
    try {
      return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(JSON.readTree(json));
    } catch (JacksonException exception) {
      throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "The JSON file could not be parsed", exception);
    }
  }

  private static boolean isPdf(byte[] content) {
    if (content.length < PDF_SIGNATURE.length) return false;
    for (int i = 0; i < PDF_SIGNATURE.length; i++) {
      if (content[i] != PDF_SIGNATURE[i]) return false;
    }
    return true;
  }

  private static void validateImage(byte[] content) {
    try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(content))) {
      if (input == null) {
        throw invalidImage();
      }
      Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
      if (!readers.hasNext()) {
        throw invalidImage();
      }
      ImageReader reader = readers.next();
      try {
        reader.setInput(input, true, true);
        int width = reader.getWidth(0);
        int height = reader.getHeight(0);
        if (width < 1 || height < 1 || (long) width * height > MAX_IMAGE_PIXELS) {
          throw new ResponseStatusException(
              HttpStatus.CONTENT_TOO_LARGE, "Image exceeds the 20-megapixel processing limit");
        }
        String format = reader.getFormatName().toLowerCase(Locale.ROOT);
        if (!format.equals("png") && !format.equals("jpeg") && !format.equals("jpg")) {
          throw invalidImage();
        }
      } finally {
        reader.dispose();
      }
    } catch (IOException exception) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Uploaded image is not readable", exception);
    }
  }

  private static ResponseStatusException tooLargeToIndex() {
    return new ResponseStatusException(
        HttpStatus.CONTENT_TOO_LARGE, "Only files up to 50 MiB can be indexed.");
  }

  private static ResponseStatusException invalidImage() {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Upload must be a readable PNG or JPEG image");
  }

  public static boolean isTranscribable(String filename) {
    return TranscriptionFormats.supports(filename);
  }

  public enum ReadStage {
    SCANNING, DOCLING
  }
}
