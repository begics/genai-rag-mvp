package com.begics.rag.preparation;

import com.begics.rag.model.DocumentRiskScreening;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Screens long text in overlapping windows so each model call stays bounded. Findings are located by
 * absolute character offset and de-duplicated where windows overlap.
 */
final class WindowedScreening {
  static final int MAX_WINDOW = 100_000;
  static final int OVERLAP = 300;
  private final DocumentRiskScreening screening;

  WindowedScreening(DocumentRiskScreening screening) {
    this.screening = screening;
  }

  /** Runs {@code beforeEachCall} before every model call, for example to confirm the job lease. */
  DocumentRiskScreening.ScreeningResult screen(String text, Runnable beforeEachCall) {
    if (text.length() <= MAX_WINDOW) {
      beforeEachCall.run();
      return screening.evaluate(text);
    }
    LinkedHashMap<String, DocumentRiskScreening.Finding> findings = new LinkedHashMap<>();
    for (int start = 0; start < text.length(); start += MAX_WINDOW - OVERLAP) {
      beforeEachCall.run();
      int end = Math.min(text.length(), start + MAX_WINDOW);
      String window = text.substring(start, end);
      DocumentRiskScreening.ScreeningResult result = screening.evaluate(window);
      if (result != null && result.findings() != null) {
        for (DocumentRiskScreening.Finding finding : result.findings()) {
          int localOffset = Math.max(0, window.indexOf(finding.evidence()));
          int absoluteOffset = start + localOffset;
          String identity = finding.category() + ":" + absoluteOffset + ":" + finding.evidence();
          String location = "Excerpt at character " + (start + 1) + "; " + finding.location();
          findings.putIfAbsent(identity, new DocumentRiskScreening.Finding(
              finding.category(), finding.evidence(), location, finding.uncertainty()));
        }
      }
      if (end == text.length()) {
        break;
      }
    }
    return new DocumentRiskScreening.ScreeningResult(List.copyOf(findings.values()));
  }
}
