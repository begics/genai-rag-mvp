package com.begics.rag.improvement;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Extracts a short, stable topic label from an unhelpful question so that
 * related questions can be clustered into a knowledge gap. Deterministic and
 * offline-safe: it strips stopwords and keeps the most significant terms.
 */
@Component
public class KnowledgeGapDetector {

  private static final Set<String> STOPWORDS = Set.of(
      "the", "a", "an", "is", "are", "was", "were", "be", "been", "being", "do", "does", "did",
      "have", "has", "had", "what", "which", "who", "whom", "whose", "when", "where", "why", "how",
      "can", "could", "should", "would", "will", "shall", "may", "might", "must", "of", "to", "in",
      "on", "at", "for", "with", "about", "and", "or", "but", "not", "no", "yes", "this", "that",
      "these", "those", "it", "its", "i", "you", "we", "they", "he", "she", "me", "my", "your",
      "der", "die", "das", "ein", "eine", "und", "oder", "ist", "sind", "war", "nicht",
      "wie", "wo", "wann", "warum", "wer", "ich", "du", "wir", "sie", "es", "mit", "für", "auf");

  public String topic(String question) {
    if (question == null || question.isBlank()) {
      return "unknown";
    }
    String[] words = question.toLowerCase(Locale.ROOT).split("[^a-zäöüß0-9]+");
    List<String> significant = new ArrayList<>();
    for (String word : words) {
      if (word.length() >= 3 && !STOPWORDS.contains(word)) {
        significant.add(word);
      }
    }
    if (significant.isEmpty()) {
      return "unknown";
    }
    int keep = Math.min(4, significant.size());
    return String.join("-", significant.subList(0, keep));
  }
}
