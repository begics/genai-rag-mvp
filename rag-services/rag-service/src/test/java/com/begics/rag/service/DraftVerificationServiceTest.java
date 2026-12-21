package com.begics.rag.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.begics.rag.domain.RetrievedChunk;
import com.begics.rag.retrieval.RetrievalResult;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DraftVerificationServiceTest {
  private static final UUID WORKSPACE = UUID.fromString("11111111-2222-3333-4444-555555555555");
  private static final String PASSAGE = "The quarterly maintenance window starts on Sunday at 02:00 and lasts four hours.";

  @Test
  void headingsSourceListsTablesQuotesAndShortSentencesAreNotClaims() {
    String draft = """
        ## Maintenance

        The maintenance window starts on Sunday [1]. It is short.
        Backups run every night at one o'clock (passage 4).
        - Each team reviews its own access list.
        - The review is due by the end of March
        > Someone else's words are quoted here in full.
        | Document | Finding |
        Sources:
        [1] handbook.pdf, passage 3, PDF page 3
        The maintenance window starts on Sunday.
        """;

    assertEquals(List.of(
        "The maintenance window starts on Sunday.",
        "Backups run every night at one o'clock.",
        "Each team reviews its own access list.",
        "The review is due by the end of March"), DraftVerificationService.claims(draft));
  }

  @Test
  void invisibleCharactersAreRemovedBeforeAClaimIsChecked() {
    assertEquals(List.of("The window starts on Sunday."),
        DraftVerificationService.claims("The window​ starts on󠁁 Sunday."));
  }

  @Test
  void supportedUnsupportedAndUnfoundClaimsAreCountedSeparately() {
    List<String> searched = new ArrayList<>();
    DraftVerificationService service = new DraftVerificationService(request -> {
      searched.add(request.question());
      assertEquals(WORKSPACE, request.workspaceId());
      return request.question().contains("Mars")
          ? new RetrievalResult(List.of(), 0)
          : new RetrievalResult(List.of(chunk(PASSAGE)), 1);
    }, (question, answer, context) -> {
      assertEquals(question, answer);
      assertTrue(context.startsWith("[1] " + PASSAGE), context);
      return answer.contains("Sunday");
    });

    var report = service.verify("""
        The quarterly maintenance window starts on Sunday at 02:00 and lasts four hours.
        The maintenance window starts on Monday at noon.
        The maintenance team moved to Mars last year.
        """, WORKSPACE);

    assertEquals(3, searched.size());
    assertEquals(List.of(DraftVerificationService.Verdict.SUPPORTED, DraftVerificationService.Verdict.NOT_SUPPORTED,
        DraftVerificationService.Verdict.NO_EVIDENCE), report.claims().stream().map(DraftVerificationService.Claim::verdict).toList());
    assertEquals(1, report.supported());
    assertEquals(1, report.notSupported());
    assertEquals(1, report.noEvidence());
    assertFalse(report.truncated());
    var first = report.claims().getFirst();
    assertEquals(1.0, first.copiedShare());
    assertEquals("handbook.pdf", first.sources().getFirst().source());
    assertEquals(3, first.sources().getFirst().pageNumber());
    assertTrue(report.claims().get(2).sources().isEmpty());
  }

  @Test
  void atMostTwelveClaimsAreCheckedAndTheReportSaysSo() {
    StringBuilder draft = new StringBuilder();
    for (int i = 1; i <= 15; i++) draft.append("Claim number ").append(i).append(" says something specific. ");
    List<String> searched = new ArrayList<>();
    var report = new DraftVerificationService(request -> {
      searched.add(request.question());
      return new RetrievalResult(List.of(chunk(PASSAGE)), 1);
    }, (question, answer, context) -> false).verify(draft.toString(), WORKSPACE);

    assertEquals(DraftVerificationService.MAX_CLAIMS, searched.size());
    assertEquals(DraftVerificationService.MAX_CLAIMS, report.claims().size());
    assertTrue(report.truncated());
  }

  @Test
  void copiedShareCountsSixWordRunsFoundWordForWord() {
    assertEquals(1.0, DraftVerificationService.copiedShare(
        "the quarterly maintenance window starts on Sunday", List.of(PASSAGE)));
    // Seven words give two runs; only the first is in the passage.
    assertEquals(0.5, DraftVerificationService.copiedShare(
        "The quarterly maintenance window starts on Monday", List.of(PASSAGE)));
    assertEquals(0.0, DraftVerificationService.copiedShare("Too short to share a run", List.of(PASSAGE)));
    assertEquals(0.0, DraftVerificationService.copiedShare(
        "Entirely different words appear in this sentence today", List.of(PASSAGE)));
  }

  private static RetrievedChunk chunk(String text) {
    return new RetrievedChunk("doc-1", "uploads/" + WORKSPACE + "/handbook.pdf", 2, text, 0.9, 3, text);
  }
}
