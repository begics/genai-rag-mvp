package com.begics.rag.security;

import java.util.Map;

public final class SignInReturnPath {
  public static final String SESSION_ATTRIBUTE = "applicationLoginReturn";

  private static final Map<String, String> PATHS = Map.of(
      "assistant", "/assistant",
      "files", "/files",
      "ops", "/ops",
      "mockup-answer-notebook", "/mockups/answer-notebook.html",
      "mockup-search-library", "/mockups/search-library.html",
      "mockup-evidence-review-desk", "/mockups/evidence-review-desk.html");

  private SignInReturnPath() {}

  public static String pathFor(String key) {
    return PATHS.getOrDefault(key, PATHS.get("assistant"));
  }
}
