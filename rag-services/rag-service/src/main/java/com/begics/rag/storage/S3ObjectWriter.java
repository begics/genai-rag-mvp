package com.begics.rag.storage;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import com.begics.rag.contract.IndexingTarget.IndexingChunkArtifact;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;

@Component
public class S3ObjectWriter {
  public static final int MAX_APPROVED_TEXT_CHARACTERS = 5_000_000;
  private static final int MAX_APPROVED_TEXT_BYTES = MAX_APPROVED_TEXT_CHARACTERS * 4;
  private static final int MAX_APPROVED_CHUNKS_BYTES = 32 * 1024 * 1024;
  private final S3Client s3;
  private final String bucket;
  private final ObjectMapper objectMapper;

  @Autowired
  public S3ObjectWriter(S3Client s3, @Value("${app.s3.bucket}") String bucket, ObjectMapper objectMapper) {
    this.s3 = s3;
    this.bucket = bucket;
    this.objectMapper = objectMapper;
  }

  public S3ObjectWriter(S3Client s3, @Value("${app.s3.bucket}") String bucket) {
    this(s3, bucket, tools.jackson.databind.json.JsonMapper.builder().build());
  }

  public void write(String key, String contentType, MultipartFile file) {
    if (key == null || key.isBlank()) {
      throw new IllegalArgumentException("S3 object key must not be blank");
    }
    try (var input = file.getInputStream()) {
      s3.putObject(PutObjectRequest.builder()
              .bucket(bucket)
              .key(key)
              .contentType(contentType)
              .build(),
          RequestBody.fromInputStream(input, file.getSize()));
    } catch (IOException e) {
      throw new IllegalStateException("Failed to upload file to S3", e);
    }
  }

  public String writeApprovedText(UUID workspaceId, UUID jobId, String text) {
    if (text == null || text.isBlank()) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Document contains no extractable text");
    }
    if (text.length() > MAX_APPROVED_TEXT_CHARACTERS) {
      throw new ResponseStatusException(
          HttpStatus.CONTENT_TOO_LARGE, "Document exceeds the 5,000,000 character extraction limit");
    }
    String key = "approved-text/" + workspaceId + "/" + jobId + ".txt";
    byte[] content = text.getBytes(StandardCharsets.UTF_8);
    s3.putObject(PutObjectRequest.builder()
            .bucket(bucket)
            .key(key)
            .contentType("text/plain; charset=utf-8")
            .build(),
        RequestBody.fromBytes(content));
    return key;
  }

  public String writeApprovedChunks(IndexingChunkArtifact artifact) {
    validateChunkArtifact(artifact);
    byte[] content;
    try {
      content = objectMapper.writeValueAsBytes(artifact);
    } catch (JacksonException exception) {
      throw new IllegalStateException("Could not serialize approved document chunks", exception);
    }
    if (content.length > MAX_APPROVED_CHUNKS_BYTES) {
      throw new ResponseStatusException(
          HttpStatus.CONTENT_TOO_LARGE, "Approved chunk artifact exceeds the configured size limit");
    }
    String key = chunkKey(artifact.workspaceId(), artifact.indexingJobId());
    s3.putObject(PutObjectRequest.builder()
            .bucket(bucket)
            .key(key)
            .contentType("application/json")
            .build(),
        RequestBody.fromBytes(content));
    return key;
  }

  public IndexingChunkArtifact readApprovedChunks(String key, UUID workspaceId, UUID jobId) {
    byte[] content;
    try (ResponseInputStream<GetObjectResponse> object = s3.getObject(GetObjectRequest.builder()
        .bucket(bucket)
        .key(key)
        .build())) {
      content = object.readNBytes(MAX_APPROVED_CHUNKS_BYTES + 1);
      if (content.length > MAX_APPROVED_CHUNKS_BYTES) {
        throw new ResponseStatusException(
            HttpStatus.CONTENT_TOO_LARGE, "Approved chunk artifact exceeds the configured size limit");
      }
    } catch (NoSuchKeyException exception) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Approved chunk artifact not found", exception);
    } catch (IOException exception) {
      throw new IllegalStateException("Failed to read approved chunk artifact", exception);
    } catch (S3Exception exception) {
      if (exception.statusCode() == 404) {
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Approved chunk artifact not found", exception);
      }
      throw exception;
    }
    try {
      IndexingChunkArtifact artifact = objectMapper.readValue(content, IndexingChunkArtifact.class);
      validateChunkArtifact(artifact);
      if (!workspaceId.equals(artifact.workspaceId()) || !jobId.equals(artifact.indexingJobId())) {
        throw new IllegalStateException("Approved chunk artifact does not match the requested workspace and job");
      }
      return artifact;
    } catch (JacksonException exception) {
      throw new IllegalStateException("Approved chunk artifact is not valid JSON", exception);
    }
  }

  private static void validateChunkArtifact(IndexingChunkArtifact artifact) {
    if (artifact == null || artifact.workspaceId() == null || artifact.indexingJobId() == null
        || artifact.chunks() == null || artifact.chunks().isEmpty()) {
      throw new IllegalArgumentException("Approved chunk artifact must identify a job and contain chunks");
    }
    var statistics = artifact.textStatistics();
    if (statistics != null && (statistics.characters() < 0
        || statistics.characters() > MAX_APPROVED_TEXT_CHARACTERS || statistics.letters() < 0
        || statistics.words() < 0 || statistics.letters() > statistics.characters()
        || statistics.words() > statistics.characters())) {
      throw new IllegalArgumentException("Approved chunk artifact has invalid text statistics");
    }
    int totalCharacters = 0;
    for (int i = 0; i < artifact.chunks().size(); i++) {
      IndexingChunk chunk = artifact.chunks().get(i);
      if (chunk == null || chunk.sequence() != i || chunk.content() == null || chunk.content().isBlank()) {
        throw new IllegalArgumentException("Approved chunk artifact has an invalid sequence or empty chunk");
      }
      if (chunk.pageNumber() != null && chunk.pageNumber() < 1
          || chunk.startTimeMillis() != null && chunk.startTimeMillis() < 0
          || chunk.endTimeMillis() != null && chunk.endTimeMillis() < 0
          || chunk.startTimeMillis() != null && chunk.endTimeMillis() != null
              && chunk.endTimeMillis() < chunk.startTimeMillis()) {
        throw new IllegalArgumentException("Approved chunk artifact has invalid source-location metadata");
      }
      totalCharacters = Math.addExact(totalCharacters, chunk.content().length());
      if (totalCharacters > MAX_APPROVED_TEXT_CHARACTERS * 2) {
        throw new ResponseStatusException(
            HttpStatus.CONTENT_TOO_LARGE, "Approved chunks exceed the configured document character limit");
      }
    }
  }

  public static String chunkKey(UUID workspaceId, UUID jobId) {
    return "approved-chunks/" + workspaceId + "/" + jobId + ".json";
  }

  public String readApprovedText(String key) {
    byte[] content;
    try (ResponseInputStream<GetObjectResponse> object = s3.getObject(GetObjectRequest.builder()
        .bucket(bucket)
        .key(key)
        .build())) {
      content = object.readNBytes(MAX_APPROVED_TEXT_BYTES + 1);
      if (content.length > MAX_APPROVED_TEXT_BYTES) {
        throw new ResponseStatusException(
            HttpStatus.CONTENT_TOO_LARGE, "Approved text artifact exceeds the configured size limit");
      }
    } catch (NoSuchKeyException exception) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Approved text artifact not found", exception);
    } catch (IOException exception) {
      throw new IllegalStateException("Failed to read approved text artifact", exception);
    } catch (S3Exception exception) {
      if (exception.statusCode() == 404) {
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Approved text artifact not found", exception);
      }
      throw exception;
    }
    try {
      String text = StandardCharsets.UTF_8.newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(content))
          .toString();
      if (text.length() > MAX_APPROVED_TEXT_CHARACTERS) {
        throw new ResponseStatusException(
            HttpStatus.CONTENT_TOO_LARGE, "Approved text artifact exceeds the configured character limit");
      }
      return text;
    } catch (CharacterCodingException exception) {
      throw new IllegalStateException("Approved text artifact is not valid UTF-8", exception);
    }
  }

  public java.util.List<StoredObject> list(String prefix) {
    var objects = new java.util.ArrayList<StoredObject>();
    String continuationToken = null;
    do {
      var request = ListObjectsV2Request.builder()
          .bucket(bucket)
          .prefix(prefix)
          .continuationToken(continuationToken)
          .build();
      var response = s3.listObjectsV2(request);
      response.contents().stream()
          .map(object -> new StoredObject(object.key(), object.size()))
          .forEach(objects::add);
      continuationToken = response.nextContinuationToken();
    } while (continuationToken != null);
    return java.util.List.copyOf(objects);
  }

  public void delete(String key) {
    s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
  }

  public record StoredObject(String key, long sizeBytes) {}
}
