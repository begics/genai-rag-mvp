package com.begics.rag.service;

import com.begics.rag.contract.ApiModels;
import org.springframework.stereotype.Service;

/** Routes direct queries and planned searches into the common retrieval-and-answer operation. */
@Service
public class QueryCoordinator {
  private final RagService rag;

  public QueryCoordinator(RagService rag) {
    this.rag = rag;
  }

  public QueryExecutionResult execute(QueryCommand command) {
    return rag.execute(command);
  }

  public ApiModels.QueryResponse answer(QueryCommand command) {
    return execute(command).response();
  }

  public void validateQuestion(String question) {
    rag.validateQuestion(question);
  }

}