package com.begics.rag.storage;

import java.io.InputStream;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;

/** Streams a stored upload back to its owner, for example to open an original PDF. */
@Component
public class StoredObjectReader {
  private final S3Client s3;
  private final String bucket;

  public StoredObjectReader(S3Client s3, @Value("${app.s3.bucket}") String bucket) {
    this.s3 = s3;
    this.bucket = bucket;
  }

  /** The object, or empty when it does not exist. The caller closes the returned stream. */
  public Optional<StoredObject> open(String key) {
    try {
      ResponseInputStream<GetObjectResponse> object =
          s3.getObject(GetObjectRequest.builder().bucket(bucket).key(key).build());
      Long length = object.response().contentLength();
      return Optional.of(new StoredObject(length == null ? -1 : length, object));
    } catch (NoSuchKeyException exception) {
      return Optional.empty();
    } catch (S3Exception exception) {
      if (exception.statusCode() == 404) {
        return Optional.empty();
      }
      throw exception;
    }
  }

  /** {@code length} is -1 when storage did not report it. */
  public record StoredObject(long length, InputStream content) {}
}
