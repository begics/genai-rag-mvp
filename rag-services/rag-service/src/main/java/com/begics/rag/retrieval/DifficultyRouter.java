package com.begics.rag.retrieval;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Selects an {@link AnswerPreset} for a question when no explicit preset was requested.
 * Explicit {@code fast}, {@code balanced}, or {@code deep} presets always win over the router.
 * Low-confidence decisions or classifier failures safely fall back to {@link AnswerPreset#BALANCED}
 * (or the configured fallback classifier).
 */
public class DifficultyRouter {
  private static final Logger log = LoggerFactory.getLogger(DifficultyRouter.class);
  public static final String AUTO = "auto";
  public static final double DEFAULT_MIN_CONFIDENCE = 0.55;

  private final boolean enabled;
  private final DifficultyClassifier classifier;
  private final DifficultyClassifier fallbackClassifier;
  private final double minConfidence;
  private final MeterRegistry meters;

  public DifficultyRouter(boolean enabled, DifficultyClassifier classifier, DifficultyClassifier fallbackClassifier,
      double minConfidence, MeterRegistry meters) {
    if (!Double.isFinite(minConfidence) || minConfidence < 0.0 || minConfidence > 1.0) {
      throw new IllegalArgumentException("minConfidence must be between 0.0 and 1.0");
    }
    this.enabled = enabled;
    this.classifier = classifier == null ? new HeuristicDifficultyClassifier() : classifier;
    this.fallbackClassifier = fallbackClassifier;
    this.minConfidence = minConfidence;
    this.meters = meters == null ? new SimpleMeterRegistry() : meters;
  }

  public static DifficultyRouter disabled() {
    return new DifficultyRouter(false, new HeuristicDifficultyClassifier(), null, DEFAULT_MIN_CONFIDENCE,
        new SimpleMeterRegistry());
  }

  public boolean isEnabled() {
    return enabled;
  }

  /** The caller asked for the automatic choice by name, rather than leaving the preset out. */
  public static boolean isAuto(String requestedPreset) {
    return requestedPreset != null && AUTO.equalsIgnoreCase(requestedPreset.strip());
  }

  public static boolean isAutoOrBlank(String requestedPreset) {
    return requestedPreset == null || requestedPreset.isBlank()
        || AUTO.equalsIgnoreCase(requestedPreset.strip());
  }

  public RoutingResult resolve(String question, String requestedPreset) {
    if (!isAutoOrBlank(requestedPreset)) {
      AnswerPreset explicit = AnswerPreset.parse(requestedPreset);
      recordDecision(explicit, "explicit", "none");
      return new RoutingResult(explicit, "explicit", null);
    }
    if (!enabled) {
      recordDecision(AnswerPreset.BALANCED, "disabled", "none");
      return new RoutingResult(AnswerPreset.BALANCED, "disabled", null);
    }
    return route(question);
  }

  /** Routes a question when the caller did not supply an explicit preset. */
  public RoutingResult resolve(String question) {
    if (!enabled) {
      recordDecision(AnswerPreset.BALANCED, "disabled", "none");
      return new RoutingResult(AnswerPreset.BALANCED, "disabled", null);
    }
    return route(question);
  }

  private RoutingResult route(String question) {
    DifficultyClassifier.DifficultyDecision decision;
    try {
      decision = classifier.classify(question);
    } catch (RuntimeException failure) {
      recordFallback("classifier_error");
      log.warn("Primary difficulty classifier failed; using fallback", failure);
      if (fallbackClassifier == null) {
        recordDecision(AnswerPreset.BALANCED, "fallback", "none");
        return new RoutingResult(AnswerPreset.BALANCED, "fallback", null);
      }
      try {
        decision = fallbackClassifier.classify(question);
      } catch (RuntimeException fallbackFailure) {
        recordFallback("fallback_error");
        log.warn("Fallback difficulty classifier failed; defaulting to BALANCED", fallbackFailure);
        recordDecision(AnswerPreset.BALANCED, "fallback", "none");
        return new RoutingResult(AnswerPreset.BALANCED, "fallback", null);
      }
    }
    if (decision == null || decision.confidence() < minConfidence) {
      recordFallback("low_confidence");
      String classifierName = decision == null ? "none" : decision.classifier();
      recordDecision(AnswerPreset.BALANCED, "fallback", classifierName);
      return new RoutingResult(AnswerPreset.BALANCED, "fallback", decision);
    }
    AnswerPreset selected = decision.difficulty().preset();
    recordDecision(selected, "routed", decision.classifier());
    return new RoutingResult(selected, "routed", decision);
  }

  private void recordDecision(AnswerPreset preset, String source, String classifierName) {
    Counter.builder("rag.router.decisions")
        .description("Difficulty router preset selections")
        .tag("preset", preset.name().toLowerCase())
        .tag("source", source)
        .tag("classifier", classifierName)
        .register(meters)
        .increment();
  }

  private void recordFallback(String reason) {
    Counter.builder("rag.router.fallbacks")
        .description("Difficulty router fallbacks due to errors or low confidence")
        .tag("reason", reason)
        .register(meters)
        .increment();
  }

  public record RoutingResult(
      AnswerPreset preset, String source, DifficultyClassifier.DifficultyDecision decision) {}
}
