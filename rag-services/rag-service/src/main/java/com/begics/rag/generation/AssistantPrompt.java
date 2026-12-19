package com.begics.rag.generation;

import com.begics.rag.store.ImprovementStore;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;
import java.util.UUID;

/** Builds the instruction prefix for the Generation stage from the assistant mode and the active workspace prompt. */
@Component
public class AssistantPrompt {
  private final ImprovementStore improvementStore;

  public AssistantPrompt(ImprovementStore improvementStore) {
    this.improvementStore = improvementStore;
  }

  public String instruction(String mode, UUID workspaceId) {
    return instruction(mode, workspaceId, null);
  }

  public String instruction(String mode, UUID workspaceId, String promptVersion) {
    String instruction = modeInstruction(mode);
    String workspacePrompt;
    if (promptVersion == null) {
      workspacePrompt = improvementStore.activePrompt(workspaceId);
    } else {
      workspacePrompt = improvementStore.promptVersion(workspaceId, promptVersion)
          .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Prompt version not found"))
          .instruction();
    }
    if (workspacePrompt != null && !workspacePrompt.isBlank()) {
      return workspacePrompt + "\n" + instruction;
    }
    return instruction;
  }

  /** Rejects unsupported modes early so invalid requests fail before retrieval runs. */
  public static void requireSupportedMode(String mode) {
    modeInstruction(mode);
  }

  public static String modeLabel(String mode) {
    if (mode == null || mode.isBlank() || mode.equalsIgnoreCase("general")) {
      return "general";
    }
    return switch (mode.toLowerCase(Locale.ROOT)) {
      case "support", "procedure", "summary", "memo", "bullets", "table" -> mode.toLowerCase(Locale.ROOT);
      default -> "invalid";
    };
  }

  private static String modeInstruction(String mode) {
    if (mode == null || mode.isBlank() || mode.equalsIgnoreCase("general")) {
      return "";
    }
    return switch (mode.toLowerCase(Locale.ROOT)) {
      case "support" -> "Answer as a product support assistant. Give concise troubleshooting steps and state "
          + "when the indexed sources do not establish a solution. Question: ";
      case "procedure" -> "Answer as a procedure assistant. Present supported steps in order, preserve warnings, "
          + "and do not invent missing steps. Question: ";
      case "summary" -> "Summarize only the retrieved source passages as concise key points and mention important "
          + "qualifications. Question: ";
      case "memo" -> "Answer as a short memo in Markdown: a one-sentence bottom line, then the supporting findings with "
          + "their citations, then what the sources leave open. Question: ";
      case "bullets" -> "Answer as Markdown bullet points grouped by topic, each bullet at most two sentences and "
          + "ending with its citation. Question: ";
      case "table" -> "Answer with a Markdown comparison table (one row per item compared, one column per aspect, "
          + "citations in the cells), followed by one sentence on what the sources do not cover. Question: ";
      default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported assistant mode");
    };
  }
}
