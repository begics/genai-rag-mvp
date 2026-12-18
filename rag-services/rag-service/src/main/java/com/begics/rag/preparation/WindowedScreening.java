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

  /** Told, before each model call, how many windows are already screened and how many there are in all. */
  @FunctionalInterface
  interface WindowListener {
    void beforeWindow(int windowsDone, int windowCount);
  }

  /** Runs {@code beforeEachCall} before every model call, for example to confirm the job lease. */
  DocumentRiskScreening.ScreeningResult screen(String text, Runnable beforeEachCall) {
    return screen(text, (done, count) -> beforeEachCall.run());
  }

  DocumentRiskScreening.ScreeningResult screen(String text, WindowListener listener) {
    if (text.length() <= MAX_WINDOW) {
      listener.beforeWindow(0, 1);
      return screening.evaluate(text);
    }
    int step = MAX_WINDOW - OVERLAP;
    int windowCount = 1 + (text.length() - MAX_WINDOW + step - 1) / step;
    LinkedHashMap<String, DocumentRiskScreening.Finding> findings = new LinkedHashMap<>();
    int windowsDone = 0;
    for (int start = 0; start < text.length(); start += step) {
      listener.beforeWindow(windowsDone++, windowCount);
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
