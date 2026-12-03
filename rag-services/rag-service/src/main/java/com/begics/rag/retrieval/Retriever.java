package com.begics.rag.retrieval;

/** Retrieval stage: turns a question into the most relevant indexed chunks. */
public interface Retriever {
  RetrievalResult retrieve(RetrievalRequest request);
}
