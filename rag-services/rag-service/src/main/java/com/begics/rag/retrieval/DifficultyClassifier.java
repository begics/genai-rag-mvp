package com.begics.rag.retrieval;

/**
 * Classifies a standalone question's difficulty so the router can select an {@link AnswerPreset}.
 * Implementations must be safe to call on every query when routing is enabled and must return a bounded decision.
 */
@FunctionalInterface
public interface DifficultyClassifier {
  DifficultyDecision classify(String question);

  enum Difficulty {
    SIMPLE(AnswerPreset.FAST),
    MODERATE(AnswerPreset.BALANCED),
    COMPLEX(AnswerPreset.DEEP);

    private final AnswerPreset preset;

    Difficulty(AnswerPreset preset) {
      this.preset = preset;
    }

    public AnswerPreset preset() {
      return preset;
    }
  }

  record DifficultyDecision(Difficulty difficulty, double confidence, String classifier, String reason) {
    public DifficultyDecision {
      if (difficulty == null) {
        throw new IllegalArgumentException("Difficulty must not be null");
      }
      if (!Double.isFinite(confidence) || confidence < 0.0 || confidence > 1.0) {
        throw new IllegalArgumentException("Confidence must be between 0.0 and 1.0");
      }
      classifier = (classifier == null || classifier.isBlank()) ? "unknown" : classifier;
      reason = reason == null ? "" : reason;
    }
  }
}
