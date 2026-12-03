package com.begics.rag.contract;

import java.util.List;

public final class FileWorkflowModelApi {
  public static final int MAX_EMBED_BATCH_SIZE = 100;

  private FileWorkflowModelApi() {}

  public record TextRequest(String text) {}

  public record AvailabilityResponse(boolean available) {}

  public record EmbedRequest(List<String> texts) {}

  public record EmbedResponse(String modelId, List<float[]> vectors) {}

  public record EmbeddingModelResponse(String modelId) {}
}
