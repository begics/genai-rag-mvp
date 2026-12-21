package com.begics.rag.service;

import com.begics.rag.ablation.AblationSettings;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Deployment-scoped, opt-in switches for the paid retrieval ablation; disabled deployments keep normal defaults. */
@Component
public final class EvaluationAblation implements AblationSettings {
  private static final Set<String> ARMS = Set.of("A0", "A1", "A2", "A3", "A4");

  private final boolean enabled;
  private final String arm;

  public EvaluationAblation(
      @Value("${rag.evaluation.ablation.enabled:false}") boolean enabled,
      @Value("${rag.evaluation.ablation.arm:}") String arm) {
    this.enabled = enabled;
    this.arm = arm == null ? "" : arm.strip().toUpperCase(java.util.Locale.ROOT);
    if (enabled && !ARMS.contains(this.arm)) {
      throw new IllegalStateException("RAG_EVALUATION_ABLATION_ARM must be A0, A1, A2, A3, or A4 when ablation is enabled.");
    }
  }

  public String activeArm() {
    return enabled ? arm : "";
  }

  @Override
  public boolean hypotheticalQueriesEnabled() {
    return enabled && arm.equals("A1");
  }

  @Override
  public boolean correctiveEnabled(boolean configuredDefault) {
    if (!enabled) return configuredDefault;
    return switch (arm) {
      case "A0", "A1", "A3" -> false;
      case "A2" -> true;
      case "A4" -> configuredDefault;
      default -> throw new IllegalStateException("Unsupported evaluation ablation arm: " + arm);
    };
  }

  @Override
  public boolean groundingRetryEnabled(boolean configuredDefault) {
    if (!enabled) return configuredDefault;
    return switch (arm) {
      case "A0", "A1", "A2" -> false;
      case "A3" -> true;
      case "A4" -> configuredDefault;
      default -> throw new IllegalStateException("Unsupported evaluation ablation arm: " + arm);
    };
  }
}