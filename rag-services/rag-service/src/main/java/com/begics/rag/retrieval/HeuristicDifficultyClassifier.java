package com.begics.rag.retrieval;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Zero-cost, offline-safe multilingual (EN/DE/FR) difficulty classifier. Serves as both the default local baseline
 * and the fallback when a pluggable HTTP classifier is unavailable.
 */
public final class HeuristicDifficultyClassifier implements DifficultyClassifier {
  public static final String NAME = "heuristic";

  private static final Pattern MULTI_PART = Pattern.compile(
      "\\b(and also|as well as|in addition|furthermore|trade-?offs?|step[- ]by[- ]step|multi[- ]step"
          + "|sowie|ausserdem|außerdem|zusätzlich|darüber hinaus|vor- und nachteile|schritt für schritt"
          + "|ainsi que|de plus|en outre|avantages et inconvénients|étape par étape|et aussi)\\b",
      Pattern.UNICODE_CASE | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);

  private static final Pattern REASONING = Pattern.compile(
      "\\b(why|how does .* differ|evaluate|analy[sz]e|explain in detail|impact of|implications?"
          + "|warum|weshalb|wieso|wie unterscheidet|bewert\\w*|analysier\\w*|auswirkungen?|implikationen?"
          + "|pourquoi|comment .* diffère|évalu\\w*|analys\\w*|conséquences?|implications?)\\b",
      Pattern.UNICODE_CASE | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);

  private static final Pattern SIMPLE_LOOKUP = Pattern.compile(
      "^\\s*(what is|what's|when is|when was|when did|where is|who is|who was|which version|define|name the"
          + "|was ist|wann ist|wann war|wann wurde|wo ist|wer ist|wer war|definiere|wie heisst|wie heißt"
          + "|qu'est-ce que|quelle est|quel est|quand|où est|qui est|définis?)\\b",
      Pattern.UNICODE_CASE | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);

  @Override
  public DifficultyDecision classify(String question) {
    if (question == null || question.isBlank()) {
      return new DifficultyDecision(Difficulty.MODERATE, 0.0, NAME, "empty question");
    }
    String trimmed = question.strip();
    String lower = trimmed.toLowerCase(Locale.ROOT);
    int words = trimmed.split("\\s+").length;
    int questionMarks = (int) trimmed.chars().filter(ch -> ch == '?').count();

    if (BroadQuestions.isBroad(trimmed)) {
      return new DifficultyDecision(Difficulty.COMPLEX, 0.85, NAME, "broad or comparison question");
    }
    if (questionMarks >= 2) {
      return new DifficultyDecision(Difficulty.COMPLEX, 0.80, NAME, "multiple sub-questions");
    }
    if (MULTI_PART.matcher(lower).find()) {
      return new DifficultyDecision(Difficulty.COMPLEX, 0.78, NAME, "multi-part question");
    }
    if (words >= 28) {
      return new DifficultyDecision(Difficulty.COMPLEX, 0.72, NAME, "long question");
    }
    if (REASONING.matcher(lower).find() && words >= 10) {
      return new DifficultyDecision(Difficulty.COMPLEX, 0.70, NAME, "analytical or causal question");
    }
    if (SIMPLE_LOOKUP.matcher(lower).find() && words <= 12) {
      return new DifficultyDecision(Difficulty.SIMPLE, 0.82, NAME, "short factual lookup");
    }
    if (words <= 6 && !REASONING.matcher(lower).find()) {
      return new DifficultyDecision(Difficulty.SIMPLE, 0.65, NAME, "very short direct question");
    }
    return new DifficultyDecision(Difficulty.MODERATE, 0.60, NAME, "standard single-topic question");
  }
}
