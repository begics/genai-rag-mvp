package com.begics.rag.model;

import java.util.List;

/** Writes new workspace search queries when the first search did not find fitting evidence. */
public interface QueryRewriter {
  /**
   * @param previousQueries the queries already searched
   * @param missing what the first evidence lacked, or null
   * @return one to three new queries; an empty list means no second search
   */
  List<String> rewrite(String question, List<String> previousQueries, String missing);

  default String modelId() {
    return "";
  }
}
