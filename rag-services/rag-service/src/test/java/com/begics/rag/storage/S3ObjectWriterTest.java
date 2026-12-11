package com.begics.rag.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import com.begics.rag.contract.IndexingTarget.IndexingChunkArtifact;
import com.begics.rag.domain.TextStatistics;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.core.sync.RequestBody;
import tools.jackson.databind.json.JsonMapper;

class S3ObjectWriterTest {
  @Test
  void storesAndReadsWorkspaceAndJobBoundChunkArtifacts() throws Exception {
    S3Client s3 = org.mockito.Mockito.mock(S3Client.class);
    var mapper = JsonMapper.builder().build();
    var writer = new S3ObjectWriter(s3, "rag-documents", mapper);
    UUID workspaceId = UUID.randomUUID();
    UUID jobId = UUID.randomUUID();
    var artifact = new IndexingChunkArtifact(
        workspaceId, jobId, List.of(new IndexingChunk(0, "chunk one"), new IndexingChunk(1, "chunk two")),
        new TextStatistics(17, 14, 4));
    when(s3.getObject(any(GetObjectRequest.class))).thenAnswer(invocation ->
        stream(mapper.writeValueAsBytes(artifact)));

    String key = writer.writeApprovedChunks(artifact);
    var retrieved = writer.readApprovedChunks(key, workspaceId, jobId);

    assertThat(key).isEqualTo(S3ObjectWriter.chunkKey(workspaceId, jobId));
    assertThat(retrieved).isEqualTo(artifact);
    verify(s3).putObject(any(PutObjectRequest.class), any(RequestBody.class));
  }

  @Test
  void readsLegacyChunkArtifactsWithoutStatistics() throws Exception {
    S3Client s3 = org.mockito.Mockito.mock(S3Client.class);
    UUID workspaceId = UUID.randomUUID();
    UUID jobId = UUID.randomUUID();
    String json = """
        {"workspaceId":"%s","indexingJobId":"%s","chunks":[{"sequence":0,"content":"chunk"}]}
        """.formatted(workspaceId, jobId);
    when(s3.getObject(any(GetObjectRequest.class))).thenAnswer(invocation ->
        stream(json.getBytes(StandardCharsets.UTF_8)));

    var artifact = new S3ObjectWriter(s3, "rag-documents").readApprovedChunks("legacy", workspaceId, jobId);

    assertThat(artifact.textStatistics()).isNull();
    assertThat(artifact.chunks()).containsExactly(new IndexingChunk(0, "chunk"));
  }

  @Test
  void rejectsInvalidChunkArtifactStatistics() {
    S3Client s3 = org.mockito.Mockito.mock(S3Client.class);
    var artifact = new IndexingChunkArtifact(UUID.randomUUID(), UUID.randomUUID(),
        List.of(new IndexingChunk(0, "chunk")), new TextStatistics(1, 2, 1));

    assertThatThrownBy(() -> new S3ObjectWriter(s3, "rag-documents").writeApprovedChunks(artifact))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("statistics");
    org.mockito.Mockito.verifyNoInteractions(s3);
  }

  @Test
  void refusesAChunkArtifactBelongingToDifferentWorkspaceOrJob() throws Exception {
    S3Client s3 = org.mockito.Mockito.mock(S3Client.class);
    var mapper = JsonMapper.builder().build();
    var writer = new S3ObjectWriter(s3, "rag-documents", mapper);
    UUID workspaceId = UUID.randomUUID();
    UUID jobId = UUID.randomUUID();
    var artifact = new IndexingChunkArtifact(workspaceId, jobId, List.of(new IndexingChunk(0, "chunk")));
    when(s3.getObject(any(GetObjectRequest.class))).thenAnswer(invocation ->
        stream(mapper.writeValueAsBytes(artifact)));

    org.assertj.core.api.Assertions.assertThatThrownBy(
        () -> writer.readApprovedChunks("approved-chunks/other/job.json", UUID.randomUUID(), jobId))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("does not match");
  }

  @Test
  void storesApprovedTextUnderTheWorkspaceAndJobAndReadsItBack() {
    S3Client s3 = org.mockito.Mockito.mock(S3Client.class);
    var writer = new S3ObjectWriter(s3, "rag-documents");
    UUID workspaceId = UUID.randomUUID();
    UUID jobId = UUID.randomUUID();
    when(s3.getObject(any(GetObjectRequest.class))).thenAnswer(invocation ->
        stream("Grüezi approved text".getBytes(StandardCharsets.UTF_8)));

    String key = writer.writeApprovedText(workspaceId, jobId, "Grüezi approved text");

    assertThat(key).isEqualTo("approved-text/" + workspaceId + "/" + jobId + ".txt");
    assertThat(writer.readApprovedText(key)).isEqualTo("Grüezi approved text");
    ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
    verify(s3).putObject(request.capture(), any(RequestBody.class));
    assertThat(request.getValue().bucket()).isEqualTo("rag-documents");
    assertThat(request.getValue().contentType()).isEqualTo("text/plain; charset=utf-8");
  }

  @Test
  void rejectsBlankAndOversizedApprovedTextBeforeWriting() {
    S3Client s3 = org.mockito.Mockito.mock(S3Client.class);
    var writer = new S3ObjectWriter(s3, "rag-documents");

    assertThatThrownBy(() -> writer.writeApprovedText(UUID.randomUUID(), UUID.randomUUID(), " "))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    assertThatThrownBy(() -> writer.writeApprovedText(UUID.randomUUID(), UUID.randomUUID(),
        "x".repeat(S3ObjectWriter.MAX_APPROVED_TEXT_CHARACTERS + 1)))
        .isInstanceOfSatisfying(ResponseStatusException.class,
            exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE));
    org.mockito.Mockito.verifyNoInteractions(s3);
  }

  @Test
  void reportsMissingArtifactsAsNotFoundAndPropagatesOtherStorageErrors() {
    S3Client s3 = org.mockito.Mockito.mock(S3Client.class);
    var writer = new S3ObjectWriter(s3, "rag-documents");
    when(s3.getObject(any(GetObjectRequest.class)))
        .thenThrow(NoSuchKeyException.builder().message("missing").build())
        .thenThrow(S3Exception.builder().statusCode(404).message("missing").build())
        .thenThrow(S3Exception.builder().statusCode(503).message("unavailable").build())
        .thenThrow(NoSuchKeyException.builder().message("missing").build())
        .thenThrow(S3Exception.builder().statusCode(404).message("missing").build())
        .thenThrow(S3Exception.builder().statusCode(503).message("unavailable").build());

    for (int i = 0; i < 2; i++) {
      assertThatThrownBy(() -> writer.readApprovedText("approved-text/x.txt"))
          .isInstanceOfSatisfying(ResponseStatusException.class,
              exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }
    assertThatThrownBy(() -> writer.readApprovedText("approved-text/x.txt")).isInstanceOf(S3Exception.class);
    for (int i = 0; i < 2; i++) {
      assertThatThrownBy(() -> writer.readApprovedChunks("approved-chunks/x.json", UUID.randomUUID(), UUID.randomUUID()))
          .isInstanceOfSatisfying(ResponseStatusException.class,
              exception -> assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }
    assertThatThrownBy(() -> writer.readApprovedChunks("approved-chunks/x.json", UUID.randomUUID(), UUID.randomUUID()))
        .isInstanceOf(S3Exception.class);
  }

  @Test
  void refusesCorruptArtifacts() {
    S3Client s3 = org.mockito.Mockito.mock(S3Client.class);
    var writer = new S3ObjectWriter(s3, "rag-documents");
    when(s3.getObject(any(GetObjectRequest.class)))
        .thenAnswer(invocation -> stream(new byte[] {(byte) 0xC3, (byte) 0x28}))
        .thenAnswer(invocation -> stream("{not json".getBytes(StandardCharsets.UTF_8)));

    assertThatThrownBy(() -> writer.readApprovedText("approved-text/x.txt"))
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("not valid UTF-8");
    assertThatThrownBy(() -> writer.readApprovedChunks("approved-chunks/x.json", UUID.randomUUID(), UUID.randomUUID()))
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("not valid JSON");
  }

  @Test
  void rejectsChunkArtifactsWithGapsBlankChunksOrInvalidLocations() {
    S3Client s3 = org.mockito.Mockito.mock(S3Client.class);
    var writer = new S3ObjectWriter(s3, "rag-documents");
    UUID workspaceId = UUID.randomUUID();
    UUID jobId = UUID.randomUUID();

    assertThatThrownBy(() -> writer.writeApprovedChunks(new IndexingChunkArtifact(workspaceId, jobId, List.of())))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> writer.writeApprovedChunks(
        new IndexingChunkArtifact(workspaceId, jobId, List.of(new IndexingChunk(1, "out of order")))))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("invalid sequence");
    assertThatThrownBy(() -> writer.writeApprovedChunks(
        new IndexingChunkArtifact(workspaceId, jobId, List.of(new IndexingChunk(0, " ")))))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("empty chunk");
    org.mockito.Mockito.verifyNoInteractions(s3);
  }

  @Test
  void listsAllPagesOfAPrefixAndDeletesByKey() {
    S3Client s3 = org.mockito.Mockito.mock(S3Client.class);
    var writer = new S3ObjectWriter(s3, "rag-documents");
    when(s3.listObjectsV2(any(ListObjectsV2Request.class)))
        .thenReturn(ListObjectsV2Response.builder()
            .contents(S3Object.builder().key("uploads/w/a.txt").size(3L).build())
            .nextContinuationToken("next").build())
        .thenReturn(ListObjectsV2Response.builder()
            .contents(S3Object.builder().key("uploads/w/b.txt").size(5L).build()).build());

    assertThat(writer.list("uploads/w/")).containsExactly(
        new S3ObjectWriter.StoredObject("uploads/w/a.txt", 3), new S3ObjectWriter.StoredObject("uploads/w/b.txt", 5));
    ArgumentCaptor<ListObjectsV2Request> requests = ArgumentCaptor.forClass(ListObjectsV2Request.class);
    verify(s3, org.mockito.Mockito.times(2)).listObjectsV2(requests.capture());
    assertThat(requests.getAllValues()).extracting(ListObjectsV2Request::continuationToken)
        .containsExactly(null, "next");
    assertThat(requests.getAllValues()).allSatisfy(request -> assertThat(request.prefix()).isEqualTo("uploads/w/"));

    writer.delete("uploads/w/a.txt");

    ArgumentCaptor<DeleteObjectRequest> delete = ArgumentCaptor.forClass(DeleteObjectRequest.class);
    verify(s3).deleteObject(delete.capture());
    assertThat(delete.getValue().key()).isEqualTo("uploads/w/a.txt");
    assertThat(delete.getValue().bucket()).isEqualTo("rag-documents");
  }

  @Test
  void uploadsMultipartFilesWithTheirContentType() {
    S3Client s3 = org.mockito.Mockito.mock(S3Client.class);
    var writer = new S3ObjectWriter(s3, "rag-documents");

    writer.write("uploads/w/a.txt", "text/plain",
        new MockMultipartFile("file", "a.txt", "text/plain", "hello".getBytes(StandardCharsets.UTF_8)));

    ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
    verify(s3).putObject(request.capture(), any(RequestBody.class));
    assertThat(request.getValue().key()).isEqualTo("uploads/w/a.txt");
    assertThat(request.getValue().contentType()).isEqualTo("text/plain");
  }

  private static ResponseInputStream<GetObjectResponse> stream(byte[] bytes) {
    return new ResponseInputStream<>(
        GetObjectResponse.builder().build(),
        AbortableInputStream.create(new ByteArrayInputStream(bytes)));
  }
}
