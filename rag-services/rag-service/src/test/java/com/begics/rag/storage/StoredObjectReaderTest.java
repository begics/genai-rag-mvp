package com.begics.rag.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;

class StoredObjectReaderTest {
  private final S3Client s3 = mock(S3Client.class);
  private final StoredObjectReader reader = new StoredObjectReader(s3, "rag-documents");

  @Test
  void streamsTheObjectFromTheConfiguredBucket() throws IOException {
    when(s3.getObject(GetObjectRequest.builder().bucket("rag-documents").key("uploads/w/a.pdf").build()))
        .thenReturn(new ResponseInputStream<>(GetObjectResponse.builder().contentLength(3L).build(),
            AbortableInputStream.create(new ByteArrayInputStream(new byte[] {1, 2, 3}))));

    StoredObjectReader.StoredObject object = reader.open("uploads/w/a.pdf").orElseThrow();

    assertThat(object.length()).isEqualTo(3);
    assertThat(object.content().readAllBytes()).containsExactly(1, 2, 3);
  }

  @Test
  void aMissingObjectIsEmptyAndOtherFailuresPropagate() {
    when(s3.getObject(any(GetObjectRequest.class))).thenThrow(NoSuchKeyException.builder().build());
    assertThat(reader.open("k")).isEmpty();

    S3Exception notFound = (S3Exception) S3Exception.builder().statusCode(404).build();
    when(s3.getObject(any(GetObjectRequest.class))).thenThrow(notFound);
    assertThat(reader.open("k")).isEmpty();

    S3Exception unavailable = (S3Exception) S3Exception.builder().statusCode(503).build();
    when(s3.getObject(any(GetObjectRequest.class))).thenThrow(unavailable);
    assertThatThrownBy(() -> reader.open("k")).isSameAs(unavailable);
  }
}
