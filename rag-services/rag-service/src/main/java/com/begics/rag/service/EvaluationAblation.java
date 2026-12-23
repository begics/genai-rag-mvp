package com.begics.rag.service;

import com.begics.rag.ablation.AblationSettings;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Deployment-scoped, opt-in arms for the paid pipeline ablation (Transferarbeit RQ1); disabled deployments keep the
 * configured defaults. The main arms are cumulative, one change at a time:
 * <ul>
 *   <li>A0 — hybrid search and reranking only: no neighbouring passages, no per-document cap, no broad-question
 *       widening, no corrective second search, no grounding retry;</li>
 *   <li>A1 — A0 plus neighbouring passages, per-document diversity and broad-question widening (configured values);</li>
 *   <li>A2 — A1 plus the corrective grader and second search;</li>
 *   <li>A3 — A2 plus the grounding retry, which equals the production defaults;</li>
 *   <li>A4 — the planning agent with the configured defaults (the runner uses the agent endpoint).</li>
 * </ul>
 * Side arms change one thing against A3: H adds model-written hypothetical passages for the dense search (HyDE), R uses
 * the quote-first retry prompt, D lets the difficulty router pick each question's preset (FAST, BALANCED or DEEP)
 * instead of BALANCED. The grounding check itself is never switched off.
 */
@Component
public final class EvaluationAblation implements AblationSettings {
  static final List<String> ARMS = List.of("A0", "A1", "A2", "A3", "A4", "H", "R", "D");

  private final boolean enabled;
  private final String arm;

  public EvaluationAblation(
      @Value("${rag.evaluation.ablation.enabled:false}") boolean enabled,
      @Value("${rag.evaluation.ablation.arm:}") String arm) {
    this.enabled = enabled;
    this.arm = arm == null ? "" : arm.strip().toUpperCase(Locale.ROOT);
    if (enabled && !ARMS.contains(this.arm)) {
      throw new IllegalStateException("RAG_EVALUATION_ABLATION_ARM must be one of " + ARMS + " when ablation is enabled.");
    }
  }

  public String activeArm() {
    return enabled ? arm : "";
  }

  private boolean is(String... arms) {
    return enabled && List.of(arms).contains(arm);
  }

  @Override
  public boolean hypotheticalQueriesEnabled() {
    return is("H");
  }

  @Override
  public boolean correctiveEnabled(boolean configuredDefault) {
    if (!enabled || is("A4")) return configuredDefault;
    return !is("A0", "A1");
  }

  @Override
  public boolean groundingRetryEnabled(boolean configuredDefault) {
    if (!enabled || is("A4")) return configuredDefault;
    return !is("A0", "A1", "A2");
  }

  @Override
  public int neighbours(int configured) {
    return is("A0") ? 0 : configured;
  }

  @Override
  public int maxPerDocument(int configured) {
    return is("A0") ? 0 : configured;
  }

  @Override
  public boolean broadQuestions(boolean configured) {
    return !is("A0") && configured;
  }

  @Override
  public boolean quoteFirstRetry() {
    return is("R");
  }

  /** Arm D turns the router on and every other arm turns it off, so only D differs from A3 in routing. */
  @Override
  public boolean difficultyRouting(boolean configured) {
    return enabled ? is("D") : configured;
  }
}
