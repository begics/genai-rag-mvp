package com.begics.rag.generation;

import com.begics.rag.contract.ApiModels;

public record GenerationResult(ApiModels.QueryResponse response, Outcome outcome) {
  public enum Outcome {
    ANSWERED, CACHED, UNGROUNDED
  }
}
