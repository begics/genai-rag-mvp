package com.begics.rag.model;

import com.begics.rag.domain.RetrievedChunk;
import java.util.List;

/** A model that grades each retrieved passage against the question; one call for all passages. */
public interface RetrievalGrader {
  Grading grade(String question, List<RetrievedChunk> passages);

  default String modelId() {
    return "";
  }

  /** One grade per passage, in order, and an optional short description of what the evidence lacks. */
  record Grading(List<EvidenceGrade> grades, String missing) {
    public Grading {
      grades = List.copyOf(grades);
    }
  }
}
