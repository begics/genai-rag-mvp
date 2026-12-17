package com.begics.rag.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import com.begics.rag.contract.IndexingTarget.IndexingChunkArtifact;
import com.begics.rag.domain.TextStatistics;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Storage failures, size limits and validation of approved text and chunk artifacts. */
class S3ObjectWriterFailureTest {
  private static final UUID WORKSPACE = UUID.randomUUID();
  private static final UUID JOB = UUID.randomUUID();

  private final S3Client s3 = mock(S3Client.class);
  private final S3ObjectWriter writer = new S3ObjectWriter(s3, "bucket");

  private static ResponseInputStream<GetObjectResponse> stream(InputStream input) {
    return new ResponseInputStream<>(GetObjectResponse.builder().build(), AbortableInputStream.create(input));
  }

  private static InputStream failing() {
    return new InputStream() {
      @Override
      public int read() throws IOException {
        throw new IOException("connection reset");
      }
    };
  }

  private static InputStream zeros(int length) {
    return new ByteArrayInputStream(new byte[length]);
  }

  private static S3Exception s3Error(int status) {
    return (S3Exception) S3Exception.builder().statusCode(status).message("s3").build();
  }

  private static IndexingChunkArtifact artifact(List<IndexingChunk> chunks, TextStatistics statistics) {
    return new IndexingChunkArtifact(WORKSPACE, JOB, chunks, statistics);
  }

  private static void assertStatus(Throwable error, HttpStatus status) {
    assertThat(error).isInstanceOfSatisfying(ResponseStatusException.class,
        e -> assertThat(e.getStatusCode()).isEqualTo(status));
  }

  @Test
  void rejectsBlankKeysAndReportsUnreadableUploads() throws IOException {
    var file = new MockMultipartFile("file", "a.txt", "text/plain", "x".getBytes(StandardCharsets.UTF_8));
    assertThatThrownBy(() -> writer.write(" ", "text/plain", file)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> writer.write(null, "text/plain", file)).isInstanceOf(IllegalArgumentException.class);

    MultipartFile broken = mock(MultipartFile.class);
    when(broken.getInputStream()).thenThrow(new IOException("disk"));
    assertThatThrownBy(() -> writer.write("uploads/a.txt", "text/plain", broken))
        .isInstanceOf(IllegalStateException.class).hasMessage("Failed to upload file to S3");
    verify(s3, never()).putObject(any(PutObjectRequest.class), any(RequestBody.class));
  }

  @Test
  void rejectsBlankOrOversizedApprovedTextAndOversizedChunkArtifacts() {
    assertStatus(catchThrowable(() -> writer.writeApprovedText(WORKSPACE, JOB, null)), HttpStatus.BAD_REQUEST);
    assertStatus(catchThrowable(() -> writer.writeApprovedText(WORKSPACE, JOB, "  ")), HttpStatus.BAD_REQUEST);

    ObjectMapper mapper = mock(ObjectMapper.class);
    when(mapper.writeValueAsBytes(any())).thenReturn(new byte[32 * 1024 * 1024 + 1]);
    var big = new S3ObjectWriter(s3, "bucket", mapper);
    assertStatus(catchThrowable(() -> big.writeApprovedChunks(artifact(List.of(new IndexingChunk(0, "c")), null))),
        HttpStatus.CONTENT_TOO_LARGE);
  }

  @Test
  void reportsAChunkArtifactThatCannotBeSerialized() {
    ObjectMapper mapper = mock(ObjectMapper.class);
    when(mapper.writeValueAsBytes(any())).thenThrow(new JacksonException("boom") { });
    var failing = new S3ObjectWriter(s3, "bucket", mapper);

    assertThatThrownBy(() -> failing.writeApprovedChunks(artifact(List.of(new IndexingChunk(0, "c")), null)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Could not serialize approved document chunks");
  }

  @Test
  void validatesChunkArtifactsBeforeWriting() {
    IndexingChunk ok = new IndexingChunk(0, "chunk");
    List<IndexingChunkArtifact> invalid = List.of(
        artifact(List.of(ok), new TextStatistics(-1, 0, 0)),
        artifact(List.of(ok), new TextStatistics(5_000_001, 0, 0)),
        artifact(List.of(ok), new TextStatistics(10, -1, 0)),
        artifact(List.of(ok), new TextStatistics(10, 0, -1)),
        artifact(List.of(ok), new TextStatistics(10, 11, 0)),
        artifact(List.of(ok), new TextStatistics(10, 0, 11)),
        artifact(List.of(), null),
        artifact(List.of(new IndexingChunk(1, "chunk")), null),
        artifact(List.of(new IndexingChunk(0, " ")), null),
        artifact(List.of(new IndexingChunk(0, "c", 0, null, null)), null),
        artifact(List.of(new IndexingChunk(0, "c", null, -1L, null)), null),
        artifact(List.of(new IndexingChunk(0, "c", null, null, -1L)), null),
        artifact(List.of(new IndexingChunk(0, "c", null, 9L, 3L)), null),
        new IndexingChunkArtifact(null, JOB, List.of(ok)),
        new IndexingChunkArtifact(WORKSPACE, null, List.of(ok)),
        new IndexingChunkArtifact(WORKSPACE, JOB, null));
    for (IndexingChunkArtifact candidate : invalid) {
      assertThatThrownBy(() -> writer.writeApprovedChunks(candidate))
          .as(String.valueOf(candidate)).isInstanceOf(IllegalArgumentException.class);
    }
    assertThatThrownBy(() -> writer.writeApprovedChunks(null)).isInstanceOf(IllegalArgumentException.class);
    verify(s3, never()).putObject(any(PutObjectRequest.class), any(RequestBody.class));
  }

  @Test
  void acceptsSourceLocationsAtTheirBoundaries() {
    var chunk = new IndexingChunk(0, "c", 1, 0L, 0L);

    assertThat(writer.writeApprovedChunks(artifact(List.of(chunk), new TextStatistics(10, 10, 10))))
        .isEqualTo(S3ObjectWriter.chunkKey(WORKSPACE, JOB));
  }

  @Test
  void rejectsChunksThatTogetherExceedTheDocumentCharacterLimit() {
    String large = "a".repeat(6_000_000);

    assertStatus(catchThrowable(() -> writer.writeApprovedChunks(
        artifact(List.of(new IndexingChunk(0, large), new IndexingChunk(1, large)), null))),
        HttpStatus.CONTENT_TOO_LARGE);
  }

  @Test
  void mapsMissingChunkArtifactsToNotFoundAndKeepsOtherStorageErrors() {
    when(s3.getObject(any(GetObjectRequest.class))).thenThrow(NoSuchKeyException.builder().message("m").build());
    assertStatus(catchThrowable(() -> writer.readApprovedChunks("k", WORKSPACE, JOB)), HttpStatus.NOT_FOUND);

    when(s3.getObject(any(GetObjectRequest.class))).thenThrow(s3Error(404));
    assertStatus(catchThrowable(() -> writer.readApprovedChunks("k", WORKSPACE, JOB)), HttpStatus.NOT_FOUND);

    when(s3.getObject(any(GetObjectRequest.class))).thenThrow(s3Error(500));
    assertThatThrownBy(() -> writer.readApprovedChunks("k", WORKSPACE, JOB)).isInstanceOf(S3Exception.class);
  }

  @Test
  void rejectsUnreadableOversizedAndMalformedChunkArtifacts() {
    when(s3.getObject(any(GetObjectRequest.class))).thenAnswer(call -> stream(failing()));
    assertThatThrownBy(() -> writer.readApprovedChunks("k", WORKSPACE, JOB))
        .isInstanceOf(IllegalStateException.class).hasMessage("Failed to read approved chunk artifact");

    when(s3.getObject(any(GetObjectRequest.class))).thenAnswer(call -> stream(zeros(32 * 1024 * 1024 + 1)));
    assertStatus(catchThrowable(() -> writer.readApprovedChunks("k", WORKSPACE, JOB)),
        HttpStatus.CONTENT_TOO_LARGE);

    when(s3.getObject(any(GetObjectRequest.class))).thenAnswer(call ->
        stream(new ByteArrayInputStream("not json".getBytes(StandardCharsets.UTF_8))));
    assertThatThrownBy(() -> writer.readApprovedChunks("k", WORKSPACE, JOB))
        .isInstanceOf(IllegalStateException.class).hasMessage("Approved chunk artifact is not valid JSON");
  }

  @Test
  void mapsMissingApprovedTextToNotFoundAndKeepsOtherStorageErrors() {
    when(s3.getObject(any(GetObjectRequest.class))).thenThrow(NoSuchKeyException.builder().message("m").build());
    assertStatus(catchThrowable(() -> writer.readApprovedText("k")), HttpStatus.NOT_FOUND);

    when(s3.getObject(any(GetObjectRequest.class))).thenThrow(s3Error(404));
    assertStatus(catchThrowable(() -> writer.readApprovedText("k")), HttpStatus.NOT_FOUND);

    when(s3.getObject(any(GetObjectRequest.class))).thenThrow(s3Error(503));
    assertThatThrownBy(() -> writer.readApprovedText("k")).isInstanceOf(S3Exception.class);
  }

  @Test
  void rejectsUnreadableOversizedAndInvalidApprovedText() {
    when(s3.getObject(any(GetObjectRequest.class))).thenAnswer(call -> stream(failing()));
    assertThatThrownBy(() -> writer.readApprovedText("k"))
        .isInstanceOf(IllegalStateException.class).hasMessage("Failed to read approved text artifact");

    when(s3.getObject(any(GetObjectRequest.class))).thenAnswer(call ->
        stream(zeros(S3ObjectWriter.MAX_APPROVED_TEXT_CHARACTERS * 4 + 1)));
    assertStatus(catchThrowable(() -> writer.readApprovedText("k")), HttpStatus.CONTENT_TOO_LARGE);

    byte[] manyCharacters = new byte[S3ObjectWriter.MAX_APPROVED_TEXT_CHARACTERS + 1];
    Arrays.fill(manyCharacters, (byte) 'a');
    when(s3.getObject(any(GetObjectRequest.class))).thenAnswer(call ->
        stream(new ByteArrayInputStream(manyCharacters)));
    assertStatus(catchThrowable(() -> writer.readApprovedText("k")), HttpStatus.CONTENT_TOO_LARGE);

    when(s3.getObject(any(GetObjectRequest.class))).thenAnswer(call ->
        stream(new ByteArrayInputStream(new byte[] {(byte) 0xc3, 0x28})));
    assertThatThrownBy(() -> writer.readApprovedText("k"))
        .isInstanceOf(IllegalStateException.class).hasMessage("Approved text artifact is not valid UTF-8");
  }

  private static Throwable catchThrowable(org.assertj.core.api.ThrowableAssert.ThrowingCallable callable) {
    return org.assertj.core.api.Assertions.catchThrowable(callable);
  }
}
