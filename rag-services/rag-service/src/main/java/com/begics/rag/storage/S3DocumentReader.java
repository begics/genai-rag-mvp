package com.begics.rag.storage;

import com.begics.docling.DoclingDocumentParser;
import com.begics.rag.domain.DocumentParser;
import com.begics.rag.domain.SpeechTranscription;
import com.begics.rag.domain.TranscriptionFormats;
import com.begics.rag.failure.DemoLimits;
import com.begics.rag.observability.TraceOperations;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Locale;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;

@Component
public class S3DocumentReader {
  public static final int MAX_INDEX_DOCUMENT_BYTES = 50 * 1024 * 1024;
  public static final int MAX_EXTRACTED_CHARACTERS = 2_500_000;
  private static final long MAX_IMAGE_PIXELS = 20_000_000;
  private static final byte[] PDF_SIGNATURE = "%PDF-".getBytes(StandardCharsets.US_ASCII);

  private final S3Client s3;
  private final String bucket;
  private final SpeechTranscription transcription;
  private final FileMalwareScanner malwareScanner;
  private final DocumentParser documentParser;
  private final ExtractorClient extractor;
  private final TraceOperations tracing;
  private final DemoLimits limits;

  @org.springframework.beans.factory.annotation.Autowired
  public S3DocumentReader(
      S3Client s3,
      @Value("${app.s3.bucket}") String bucket,
      SpeechTranscription transcription,
      FileMalwareScanner malwareScanner,
      DocumentParser documentParser,
      ExtractorClient extractor,
      TraceOperations tracing,
      DemoLimits limits) {
    this.s3 = s3;
    this.bucket = bucket;
    this.transcription = transcription;
    this.malwareScanner = malwareScanner;
    this.documentParser = documentParser;
    this.extractor = extractor;
    this.tracing = tracing;
    this.limits = limits;
  }

  public S3DocumentReader(
      S3Client s3, String bucket, SpeechTranscription transcription, FileMalwareScanner malwareScanner,
      DocumentParser documentParser, ExtractorClient extractor, TraceOperations tracing) {
    this(s3, bucket, transcription, malwareScanner, documentParser, extractor, tracing, DemoLimits.defaults());
  }

  S3DocumentReader(
      S3Client s3,
      String bucket,
      SpeechTranscription transcription,
      FileMalwareScanner malwareScanner,
      DocumentParser documentParser) {
    this(s3, bucket, transcription, malwareScanner, documentParser, null);
  }

  S3DocumentReader(
      S3Client s3,
      String bucket,
      SpeechTranscription transcription,
      FileMalwareScanner malwareScanner,
      DocumentParser documentParser,
      ExtractorClient extractor) {
    this(s3, bucket, transcription, malwareScanner, documentParser, extractor, TraceOperations.noop());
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
          throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Transcription returned no text");
        }
        if (text.length() > limits.extractedCharacters()) {
          throw new ResponseStatusException(
              HttpStatus.PAYLOAD_TOO_LARGE, extractionLimitMessage());
        }
        return new DocumentParser.Result(text, null);
      });
    }
    if (isDoclingDocument(key, content)) {
      String filename = key.substring(key.lastIndexOf('/') + 1);
      String mediaType = DoclingDocumentParser.mediaTypeFor(filename, isPdf(content));
      if (mediaType.startsWith("image/")) {
        validateImage(content);
      }
      boolean delegated = extractor != null && extractor.configured();
      if (!delegated && !documentParser.available()) {
        throw new ResponseStatusException(
            HttpStatus.SERVICE_UNAVAILABLE, "PDF, image, and Office extraction requires the local Docling service");
      }
      stageUpdater.accept(ReadStage.DOCLING);
      if (delegated && (etag == null || etag.isBlank())) {
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Cannot pin scanned object for extraction");
      }
      return tracing.span("document.docling.extraction", span -> {
        span.setAttribute("document.extraction_route", delegated ? "extractor-service" : "docling");
        // The ETag pins the extractor to the exact object version that was scanned above.
        DocumentParser.Result result = delegated
            ? extractor.extractWithLayout(key, etag)
            : documentParser.extractWithLayout(filename, mediaType, content);
        if (result == null) {
          throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Document extractor returned no result");
        }
        String text = result.markdown();
        if (text == null || text.isBlank()) {
          throw new ResponseStatusException(
              HttpStatus.UNPROCESSABLE_ENTITY, "Docling returned no readable document text");
        }
        if (text.length() > limits.extractedCharacters()) {
          throw new ResponseStatusException(
              HttpStatus.PAYLOAD_TOO_LARGE, extractionLimitMessage());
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
      if (text.length() > limits.extractedCharacters()) {
        throw new ResponseStatusException(
            HttpStatus.PAYLOAD_TOO_LARGE, extractionLimitMessage());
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
        || lower.endsWith(".docx") || lower.endsWith(".pptx") || lower.endsWith(".xlsx");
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
              HttpStatus.PAYLOAD_TOO_LARGE, "Image exceeds the 20-megapixel processing limit");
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
        HttpStatus.PAYLOAD_TOO_LARGE, "Only files up to 50 MiB can be indexed.");
  }

  private static ResponseStatusException invalidImage() {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Upload must be a readable PNG or JPEG image");
  }

  public static boolean isTranscribable(String filename) {
    return TranscriptionFormats.supports(filename);
  }

  public enum ReadStage {
    DOCLING
  }
}
