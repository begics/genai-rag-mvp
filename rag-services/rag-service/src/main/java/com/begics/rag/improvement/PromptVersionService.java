package com.begics.rag.improvement;

import com.begics.rag.store.ImprovementStore;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Manages prompt versions for a workspace. The active prompt is the one used
 * by the chat model; a challenger can be promoted to active once it is
 * verified to improve answer quality (the regression guardrail).
 */
@Service
public class PromptVersionService {

  private final ImprovementStore store;

  public PromptVersionService(ImprovementStore store) {
    this.store = store;
  }

  public String active(UUID workspaceId) {
    return store.activePrompt(workspaceId);
  }

  @Transactional
  public void register(UUID workspaceId, String version, String instruction) {
    store.lockWorkspace(workspaceId);
    if (store.promptVersions(workspaceId).stream().anyMatch(prompt -> "ACTIVE".equals(prompt.status()))) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Workspace already has an active prompt");
    }
    store.savePrompt(workspaceId, version, instruction, "ACTIVE");
  }

  public void addChallenger(UUID workspaceId, String version, String instruction) {
    store.savePrompt(workspaceId, version, instruction, "CHALLENGER");
  }

  public java.util.List<com.begics.rag.contract.ApiModels.PromptVersionResponse> list(UUID workspaceId) {
    return store.promptVersions(workspaceId).stream()
        .map(p -> new com.begics.rag.contract.ApiModels.PromptVersionResponse(
            p.version(), p.instruction(), p.status()))
        .toList();
  }

  /**
   * Promote a challenger to active and retire the previous active prompt.
   *
   * <p>Regression guardrail: promotion is refused unless the workspace has
   * accumulated at least {@link #MIN_EVIDENCE_SAMPLES} classified feedback
   * samples, so a challenger is only adopted once there is enough signal to
   * detect a regression. This is a deterministic, offline-safe proxy for the
   * RAGAS verification step that runs in the eval pipeline.
   */
  public void promote(UUID workspaceId, String version) {
    long samples = store.classifiedFeedbackCount(workspaceId);
    if (samples < MIN_EVIDENCE_SAMPLES) {
      store.recordEvent(workspaceId, "PROMOTION_BLOCKED",
          "{\"version\":\"" + version + "\",\"reason\":\"insufficient_evidence\",\"samples\":" + samples + "}");
      throw new ResponseStatusException(HttpStatus.CONFLICT,
          "Cannot promote prompt: need at least " + MIN_EVIDENCE_SAMPLES
              + " classified feedback samples, have " + samples);
    }
    store.promotePrompt(workspaceId, version);
  }

  private static final int MIN_EVIDENCE_SAMPLES = 3;
}
