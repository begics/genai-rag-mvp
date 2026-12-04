package com.begics.rag.generation;

import com.begics.rag.store.ImprovementStore;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

class AssistantPromptTest {
  private static final UUID WORKSPACE = UUID.randomUUID();
  private final ImprovementStore improvementStore = Mockito.mock(ImprovementStore.class);
  private final AssistantPrompt prompt = new AssistantPrompt(improvementStore);

  @Test
  void generalModeHasNoInstruction() {
    assertThat(prompt.instruction(null, WORKSPACE)).isEmpty();
    assertThat(prompt.instruction("General", WORKSPACE)).isEmpty();
  }

  @Test
  void prefixesActiveWorkspacePrompt() {
    when(improvementStore.activePrompt(WORKSPACE)).thenReturn("Be brief.");

    assertThat(prompt.instruction("support", WORKSPACE))
        .startsWith("Be brief.\nAnswer as a product support assistant.");
  }

  @Test
  void rejectsUnknownModeButLabelsItAsInvalid() {
    assertThatThrownBy(() -> prompt.instruction("poetry", WORKSPACE))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("Unsupported assistant mode");
    assertThat(AssistantPrompt.modeLabel("poetry")).isEqualTo("invalid");
    assertThat(AssistantPrompt.modeLabel("SUMMARY")).isEqualTo("summary");
  }
}
