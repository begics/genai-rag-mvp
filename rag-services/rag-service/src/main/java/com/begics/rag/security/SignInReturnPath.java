package com.begics.rag.security;

import java.util.Map;

public final class SignInReturnPath {
  public static final String SESSION_ATTRIBUTE = "applicationLoginReturn";

  private static final Map<String, String> PATHS = Map.of(
      "assistant", "/assistant",
      "files", "/files",
      "ops", "/ops",
      "how-it-works", "/how-it-works");

  private SignInReturnPath() {}

  public static String pathFor(String key) {
    return PATHS.getOrDefault(key, PATHS.get("how-it-works"));
  }
}
