package com.begics.ragevaluation;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** The shared evaluation registry consumed by the shell runner and JUnit dispatcher. */
final class EvaluationSuites {
  private static final String RESOURCE = "/evaluation-suites.txt";
  private static final Map<String, Suite> SUITES = load();

  private EvaluationSuites() {}

  static Map<String, Suite> all() {
    return SUITES;
  }

  static Suite require(String name) {
    Suite suite = SUITES.get(name);
    if (suite == null) throw new IllegalArgumentException("Unsupported evaluation suite: " + name);
    return suite;
  }

  private static Map<String, Suite> load() {
    InputStream resource = EvaluationSuites.class.getResourceAsStream(RESOURCE);
    if (resource == null) throw new IllegalStateException("Missing evaluation suite registry: " + RESOURCE);
    Map<String, Suite> suites = new LinkedHashMap<>();
    try (var reader = new BufferedReader(new InputStreamReader(resource, StandardCharsets.UTF_8))) {
      String line;
      while ((line = reader.readLine()) != null) {
        String entry = line.strip();
        if (entry.isEmpty() || entry.startsWith("#")) continue;
        Suite suite = parseEntry(entry);
        if (suites.putIfAbsent(suite.name(), suite) != null) {
          throw new IllegalStateException("Duplicate evaluation suite: " + suite.name());
        }
      }
    } catch (IOException | IllegalArgumentException exception) {
      throw new IllegalStateException("Could not load evaluation suite registry.", exception);
    }
    if (suites.isEmpty()) throw new IllegalStateException("Evaluation suite registry is empty.");
    return Collections.unmodifiableMap(new LinkedHashMap<>(suites));
  }

  static Suite parseEntry(String entry) {
    String[] fields = entry.strip().split("\\s+");
    if (fields.length != 4 || !fields[0].matches("[a-z][a-z0-9-]*")) {
      throw new IllegalStateException("Invalid evaluation suite entry: " + entry);
    }
    try {
      return new Suite(fields[0], Handler.valueOf(fields[1]), Provider.valueOf(fields[2]), Cost.valueOf(fields[3]));
    } catch (IllegalArgumentException exception) {
      throw new IllegalStateException("Invalid evaluation suite entry: " + entry, exception);
    }
  }

  static void requireConsent(Suite suite, String confirmation) {
    if (suite.cost() == Cost.PAID && !"YES".equals(confirmation)) {
      throw new IllegalStateException("Refusing paid evaluation without RAG_CONFIRM_PAID_EVALUATION=YES.");
    }
  }

  record Suite(String name, Handler handler, Provider provider, Cost cost) {}

  enum Handler {
    RAG,
    AGENT,
    CORRECTIVE,
    PAIRED_FAIRNESS,
    NAME_FAIRNESS,
    ABLATION,
    INJECTION,
    MCP,
    FEDLEX,
    RAGAS,
    EXTRACTION,
    BROWSER,
    TEST_USERS,
    GITHUB_LOGIN
  }

  enum Provider {
    INFOMANIAK
  }

  enum Cost {
    NO_INFERENCE,
    PAID
  }
}
