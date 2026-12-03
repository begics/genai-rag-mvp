package com.begics.rag.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.contract.IndexingTarget.IndexingChunk;
import com.begics.rag.contract.IndexingTarget.IndexingChunkArtifact;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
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
        workspaceId, jobId, List.of(new IndexingChunk(0, "chunk one"), new IndexingChunk(1, "chunk two")));
    when(s3.getObject(any(GetObjectRequest.class))).thenAnswer(invocation ->
        stream(mapper.writeValueAsBytes(artifact)));

    String key = writer.writeApprovedChunks(artifact);
    var retrieved = writer.readApprovedChunks(key, workspaceId, jobId);

    assertThat(key).isEqualTo(S3ObjectWriter.chunkKey(workspaceId, jobId));
    assertThat(retrieved).isEqualTo(artifact);
    verify(s3).putObject(any(PutObjectRequest.class), any(RequestBody.class));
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

  private static ResponseInputStream<GetObjectResponse> stream(byte[] bytes) {
    return new ResponseInputStream<>(
        GetObjectResponse.builder().build(),
        AbortableInputStream.create(new ByteArrayInputStream(bytes)));
  }
}
