package com.begics.rag.improvement;

import com.begics.rag.domain.FailureMode;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Deterministic, offline-safe failure-mode classifier. Maps an unhelpful
 * answer to a root-cause category using keyword heuristics on the question,
 * answer, and optional user comment. No model call is required, so the loop
 * works with the offline provider.
 */
@Component
public class FailureModeClassifier {

  public Classification classify(String question, String answer, String comment) {
    String q = lower(question);
    String a = lower(answer);
    String c = lower(comment);

    if (containsAny(c, "not found", "missing", "doesn't exist", "no information", "not in the",
        "couldn't find", "keine information", "nicht gefunden", "fehlt")
        || containsAny(a, "i don't have", "no information", "not found", "not available",
            "i cannot find", "keine information", "nicht gefunden")) {
      return new Classification(FailureMode.KNOWLEDGE_GAP, 0.9);
    }
    if (containsAny(c, "wrong", "incorrect", "made up", "hallucinat", "not true", "falsch",
        "erfunden", "stimmt nicht")
        || containsAny(a, "i'm not sure", "i think", "probably", "might be", "ich bin nicht sicher",
            "vermutlich", "wahrscheinlich")) {
      return new Classification(FailureMode.HALLUCINATION, 0.8);
    }
    if (containsAny(c, "unclear", "confusing", "too long", "too verbose", "hard to read",
        "not helpful", "doesn't answer", "unverständlich", "zu lang", "verwirrend")
        || containsAny(a, "as an ai", "i am an ai", "i cannot", "i can't")) {
      return new Classification(FailureMode.PRESENTATION, 0.7);
    }
    if (containsAny(q, "weather", "news", "stock", "price of", "current", "today", "wetter",
        "nachrichten", "aktien")) {
      return new Classification(FailureMode.OUT_OF_SCOPE, 0.7);
    }
    return new Classification(FailureMode.UNCLASSIFIED, 0.4);
  }

  private static String lower(String s) {
    return s == null ? "" : s.toLowerCase(Locale.ROOT);
  }

  private static boolean containsAny(String haystack, String... needles) {
    for (String needle : needles) {
      if (haystack.contains(needle)) {
        return true;
      }
    }
    return false;
  }

  public record Classification(FailureMode mode, double confidence) {}
}
