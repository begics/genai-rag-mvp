package com.begics.rag.improvement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.store.ImprovementStore;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class PromptVersionServiceTest {

  private final ImprovementStore store = Mockito.mock(ImprovementStore.class);
  private final PromptVersionService service = new PromptVersionService(store);
  private final UUID workspaceId = UUID.randomUUID();

  @Test
  void registersActivePrompt() {
    when(store.promptVersions(workspaceId)).thenReturn(List.of());
    service.register(workspaceId, "v1", "Be concise.");
    verify(store).savePrompt(workspaceId, "v1", "Be concise.", "ACTIVE");
  }

  @Test
  void refusesToRegisterAnotherActivePrompt() {
    when(store.promptVersions(workspaceId)).thenReturn(List.of(
        new ImprovementStore.PromptVersion("v1", "Existing.", "ACTIVE")));

    assertThatThrownBy(() -> service.register(workspaceId, "v2", "New."))
        .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
            e -> org.assertj.core.api.Assertions.assertThat(e.getStatusCode().value()).isEqualTo(409))
        .hasMessageContaining("already has an active prompt");
    verify(store, never()).savePrompt(workspaceId, "v2", "New.", "ACTIVE");
  }

  @Test
  void addsChallengerPrompt() {
    service.addChallenger(workspaceId, "v2", "Be detailed.");
    verify(store).savePrompt(workspaceId, "v2", "Be detailed.", "CHALLENGER");
  }

  @Test
  void listsPromptsAsContractDtos() {
    when(store.promptVersions(workspaceId)).thenReturn(List.of(
        new ImprovementStore.PromptVersion("v1", "Be concise.", "ACTIVE")));
    assertThat(service.list(workspaceId))
        .extracting(p -> p.version())
        .containsExactly("v1");
  }

  @Test
  void blocksPromotionWithoutEnoughEvidence() {
    when(store.classifiedFeedbackCount(workspaceId)).thenReturn(1L);
    assertThatThrownBy(() -> service.promote(workspaceId, "v2"))
        .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
            e -> org.assertj.core.api.Assertions.assertThat(e.getStatusCode().value()).isEqualTo(409))
        .hasMessageContaining("classified feedback samples");
    verify(store, never()).promotePrompt(workspaceId, "v2");
    verify(store).recordEvent(workspaceId, "PROMOTION_BLOCKED",
        "{\"version\":\"v2\",\"reason\":\"insufficient_evidence\",\"samples\":1}");
  }

  @Test
  void promotesWithEnoughEvidence() {
    when(store.classifiedFeedbackCount(workspaceId)).thenReturn(3L);
    service.promote(workspaceId, "v2");
    verify(store).promotePrompt(workspaceId, "v2");
  }
}
