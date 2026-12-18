package com.begics.rag.preparation;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.model.DocumentRiskScreening;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class WindowedScreeningTest {
  @Test
  void screensShortTextInOneCallAfterTheHook() {
    List<String> calls = new ArrayList<>();
    var screening = new WindowedScreening(text -> {
      calls.add("evaluate");
      return new DocumentRiskScreening.ScreeningResult(List.of());
    });

    screening.screen("short text", () -> calls.add("hook"));

    assertThat(calls).containsExactly("hook", "evaluate");
  }

  @Test
  void reportsEachWindowWithTheTotalCountBeforeItsCall() {
    List<String> events = new ArrayList<>();
    var screening = new WindowedScreening(text -> {
      events.add("evaluate");
      return new DocumentRiskScreening.ScreeningResult(List.of());
    });

    screening.screen("x".repeat(WindowedScreening.MAX_WINDOW + 1_000),
        (done, count) -> events.add(done + "/" + count));
    assertThat(events).containsExactly("0/2", "evaluate", "1/2", "evaluate");

    events.clear();
    screening.screen("short", (done, count) -> events.add(done + "/" + count));
    screening.screen("x".repeat(WindowedScreening.MAX_WINDOW), (done, count) -> events.add(done + "/" + count));
    assertThat(events).containsExactly("0/1", "evaluate", "0/1", "evaluate");

    events.clear();
    int step = WindowedScreening.MAX_WINDOW - WindowedScreening.OVERLAP;
    screening.screen("x".repeat(WindowedScreening.MAX_WINDOW + 2 * step), (done, count) -> events.add(done + "/" + count));
    assertThat(events).filteredOn(event -> !event.equals("evaluate")).containsExactly("0/3", "1/3", "2/3");
  }

  @Test
  void splitsLongTextIntoOverlappingWindowsAndDeduplicatesFindingsInTheOverlap() {
    String evidence = "MARKER";
    int overlapStart = WindowedScreening.MAX_WINDOW - WindowedScreening.OVERLAP;
    StringBuilder text = new StringBuilder("x".repeat(WindowedScreening.MAX_WINDOW + 1_000));
    text.replace(overlapStart + 10, overlapStart + 10 + evidence.length(), evidence);
    List<Integer> windowLengths = new ArrayList<>();
    AtomicInteger hooks = new AtomicInteger();
    var screening = new WindowedScreening(window -> {
      windowLengths.add(window.length());
      return new DocumentRiskScreening.ScreeningResult(window.contains(evidence)
          ? List.of(new DocumentRiskScreening.Finding("category", evidence, "line 1", "low"))
          : List.of());
    });

    var result = screening.screen(text.toString(), hooks::incrementAndGet);

    assertThat(windowLengths).hasSize(2).allSatisfy(length ->
        assertThat(length).isLessThanOrEqualTo(WindowedScreening.MAX_WINDOW));
    assertThat(hooks).hasValue(2);
    assertThat(result.findings()).singleElement().satisfies(finding ->
        assertThat(finding.location()).isEqualTo("Excerpt at character 1; line 1"));
  }
}
