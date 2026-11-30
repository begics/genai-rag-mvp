package com.begics.rag.contract;

public final class FileWorkflowModelApi {
  private FileWorkflowModelApi() {}

  public record TextRequest(String text) {}

  public record AvailabilityResponse(boolean available) {}
}
