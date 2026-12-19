package com.begics.rag.generation;

import com.begics.rag.store.ImprovementStore;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
    verify(improvementStore).activePrompt(WORKSPACE);
    verify(improvementStore, never()).promptVersion(Mockito.any(), Mockito.any());
  }

  @Test
  void selectsStoredWorkspacePromptWithoutChangingItsStatus() {
    when(improvementStore.promptVersion(WORKSPACE, "v2"))
        .thenReturn(java.util.Optional.of(new ImprovementStore.PromptVersion("v2", "Be precise.", "CHALLENGER")));

    assertThat(prompt.instruction("support", WORKSPACE, "v2"))
        .startsWith("Be precise.\nAnswer as a product support assistant.");
    verify(improvementStore).promptVersion(WORKSPACE, "v2");
    verify(improvementStore, never()).activePrompt(WORKSPACE);
    Mockito.verifyNoMoreInteractions(improvementStore);
  }

  @Test
  void rejectsUnknownPromptVersionWithoutFallingBackToActive() {
    when(improvementStore.promptVersion(WORKSPACE, "missing")).thenReturn(java.util.Optional.empty());

    assertThatThrownBy(() -> prompt.instruction("support", WORKSPACE, "missing"))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("404")
        .hasMessageContaining("Prompt version not found");
    verify(improvementStore).promptVersion(WORKSPACE, "missing");
    verify(improvementStore, never()).activePrompt(WORKSPACE);
  }

  @Test
  void rejectsUnknownModeButLabelsItAsInvalid() {
    assertThatThrownBy(() -> prompt.instruction("poetry", WORKSPACE))
        .isInstanceOf(ResponseStatusException.class)
        .hasMessageContaining("Unsupported assistant mode");
    assertThat(AssistantPrompt.modeLabel("poetry")).isEqualTo("invalid");
    assertThat(AssistantPrompt.modeLabel("SUMMARY")).isEqualTo("summary");
  }

  @Test
  void answerFormatsAskForMarkdownMemosBulletsAndTables() {
    assertThat(prompt.instruction("memo", WORKSPACE)).contains("memo").contains("bottom line").endsWith("Question: ");
    assertThat(prompt.instruction("bullets", WORKSPACE)).contains("bullet points").contains("citation");
    assertThat(prompt.instruction("table", WORKSPACE)).contains("comparison table").contains("do not cover");
    assertThat(AssistantPrompt.modeLabel("MEMO")).isEqualTo("memo");
    assertThat(AssistantPrompt.modeLabel("table")).isEqualTo("table");
    assertThatThrownBy(() -> prompt.instruction("steps", WORKSPACE)).isInstanceOf(ResponseStatusException.class);
  }
}
