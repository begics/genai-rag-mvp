package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/** The browser lane runs in two JVMs; their raw coverage must add up to one summary. */
class FrontendCoverageMergeTest {

  @Test
  void mergesTheLinesOfEveryTestJvmIntoOneSummary() {
    String first = FrontendSmokeSupport.rawCoverage(
        Map.of("/assistant.js", Set.of(1, 2, 3, 4)), Map.of("/assistant.js", Set.of(1, 2)), Set.of("/files.js"));
    String second = FrontendSmokeSupport.rawCoverage(
        Map.of("/assistant.js", Set.of(3, 4), "/files.js", Set.of(1, 2)),
        Map.of("/assistant.js", Set.of(3), "/files.js", Set.of()), Set.of("/ops.js"));

    Map<String, Set<Integer>> executable = new TreeMap<>();
    Map<String, Set<Integer>> covered = new TreeMap<>();
    Set<String> unmeasured = new TreeSet<>();
    FrontendSmokeSupport.readRawCoverage(first, executable, covered, unmeasured);
    FrontendSmokeSupport.readRawCoverage(second, executable, covered, unmeasured);
    String summary = FrontendSmokeSupport.coverageSummary(executable, covered, unmeasured);

    for (String expected : new String[] {" 75.00%    3/4    /assistant.js", "  0.00%    0/2    /files.js",
        "TOTAL  50.00% 3/6", "UNMEASURED 1 unloaded script URLs:\n  /ops.js\n"}) {
      assertTrue(summary.contains(expected), () -> "missing <" + expected + "> in\n" + summary);
    }
  }
}
