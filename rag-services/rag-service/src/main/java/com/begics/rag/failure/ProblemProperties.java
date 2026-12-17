package com.begics.rag.failure;

import java.util.Map;

/** Implemented by exceptions that add extra, safe-to-show properties to the problem response body. */
public interface ProblemProperties {
  Map<String, Object> problemProperties();
}
