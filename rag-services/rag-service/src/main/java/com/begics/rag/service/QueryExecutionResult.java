package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import java.util.Locale;

record QueryExecutionResult(ApiModels.QueryResponse response, Outcome outcome) {
  enum Outcome {
    NO_EVIDENCE, UNGROUNDED, ANSWERED, CACHED;

    String label() {
      return name().toLowerCase(Locale.ROOT);
    }
  }
}
