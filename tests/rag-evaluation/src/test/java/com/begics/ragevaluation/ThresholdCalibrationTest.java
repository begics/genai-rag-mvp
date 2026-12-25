package com.begics.ragevaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ThresholdCalibrationTest {
  /** The first case id of each split, so tests do not depend on which ids hash to which side. */
  private static String id(boolean dev, int from) {
    return IntStream.iterate(from, i -> i + 1).mapToObj(i -> "case-" + i)
        .filter(candidate -> ThresholdCalibration.dev(candidate) == dev).findFirst().orElseThrow();
  }

  @Test
  void theSplitIsStableAndRoughlyHalfAndHalf() {
    assertEquals(ThresholdCalibration.dev("hard-version-allowance"), ThresholdCalibration.dev("hard-version-allowance"));
    long dev = IntStream.range(0, 1000).filter(i -> ThresholdCalibration.dev("case-" + i)).count();
    assertTrue(dev > 430 && dev < 570, "dev share " + dev);
  }

  @Test
  void fitsOnDevByTheDocumentedRuleAndReportsOnTest() {
    List<ThresholdCalibration.Observation> observations = new ArrayList<>();
    // dev: uncovered up to 0.234, correctly answered from 0.0712; a wrong answer at 0.001 does not move lower.
    observations.add(new ThresholdCalibration.Observation(id(true, 0), true, true, 0.234));
    observations.add(new ThresholdCalibration.Observation(id(true, 100), true, true, 0.02));
    observations.add(new ThresholdCalibration.Observation(id(true, 200), false, true, 0.0712));
    observations.add(new ThresholdCalibration.Observation(id(true, 300), false, true, 0.9));
    observations.add(new ThresholdCalibration.Observation(id(true, 400), false, false, 0.001));
    // test: one uncovered above the fitted upper, one answer below the fitted lower, one unknown score.
    observations.add(new ThresholdCalibration.Observation(id(false, 0), true, true, 0.3));
    observations.add(new ThresholdCalibration.Observation(id(false, 100), false, true, 0.05));
    observations.add(new ThresholdCalibration.Observation(id(false, 200), false, true, 0.95));
    observations.add(new ThresholdCalibration.Observation(id(false, 300), false, true, null));

    var result = ThresholdCalibration.calibrate(observations);

    assertEquals(9, result.observations());
    assertEquals(1, result.unknownScore());
    assertEquals(5, result.dev());
    assertEquals(3, result.test());
    assertEquals(0.24, result.fittedUpper());
    assertEquals(0.071, result.fittedLower());
    // As in the 2026-12-19 run: an uncovered question (0.234) above a correctly answered one (0.0712).
    assertTrue(result.overlap());
    var fitted = result.fittedOnTest();
    assertEquals(1, fitted.uncoveredSkippingCheck());
    assertEquals(1, fitted.answeredCutOff());
    assertEquals(3, fitted.checksSaved());
    var configured = result.configuredOnTest();
    assertEquals(0, configured.uncoveredSkippingCheck());
    assertEquals(0, configured.answeredCutOff());
    assertEquals(1, configured.checksSaved());
    assertTrue(ThresholdCalibration.markdown(result).contains("| fitted | 0.240 | 0.071 | 1 of 3 | 1 | 3 |"));
  }

  @Test
  void overlappingRangesAreReportedAndLeftToTheModelCheck() {
    var result = ThresholdCalibration.calibrate(List.of(
        new ThresholdCalibration.Observation(id(true, 0), true, true, 0.6),
        new ThresholdCalibration.Observation(id(true, 100), false, true, 0.2)));
    assertTrue(result.overlap());
    assertEquals(0.61, result.fittedUpper());
    assertEquals(0.199, result.fittedLower());
    assertTrue(ThresholdCalibration.markdown(result).contains("the ranges overlap"));
    // Apart: everything uncovered below everything answered; lower is capped at upper.
    var apart = ThresholdCalibration.calibrate(List.of(
        new ThresholdCalibration.Observation(id(true, 0), true, true, 0.2),
        new ThresholdCalibration.Observation(id(true, 100), false, true, 0.6)));
    assertFalse(apart.overlap());
    assertEquals(0.21, apart.fittedOnDev().upper());
    assertEquals(0.21, apart.fittedOnDev().lower());
    var empty = ThresholdCalibration.calibrate(List.of());
    assertNull(empty.fittedUpper());
    assertEquals(ThresholdCalibration.CONFIGURED_UPPER, empty.fittedOnTest().upper());
  }

  @Test
  void roundsToKeepTheBoundaryScoreInsideTheModelCheck() {
    assertEquals(0.24, ThresholdCalibration.roundUp(0.234));
    assertEquals(0.25, ThresholdCalibration.roundUp(0.24));
    assertEquals(0.071, ThresholdCalibration.roundDown(0.0712));
    assertEquals(0.069, ThresholdCalibration.roundDown(0.07));
    assertEquals(0.0, ThresholdCalibration.roundDown(0.0));
  }

  @Test
  void readsTheFirstScoreOnlyWhereItIsKnownAndOnlyFromArmsWithTheCheck(@TempDir Path reports) throws Exception {
    var mapper = new ObjectMapper();
    Files.writeString(reports.resolve("ablation-A3-r1-report.json"), mapper.writeValueAsString(java.util.Map.of(
        "arm", "A3", "cases", List.of(
            java.util.Map.of("id", "a", "negative", false, "correct", true, "searchedAgain", true, "topScore", 0.8,
                "firstTopScore", 0.04),
            java.util.Map.of("id", "b", "negative", true, "correct", true, "searchedAgain", false, "topScore", 0.1),
            java.util.Map.of("id", "c", "negative", false, "correct", true, "searchedAgain", true, "topScore", 0.7)))));
    Files.writeString(reports.resolve("ablation-A1-r1-report.json"), mapper.writeValueAsString(java.util.Map.of(
        "arm", "A1", "cases", List.of(java.util.Map.of("id", "d", "negative", false, "correct", true)))));
    Files.writeString(reports.resolve("other.json"), "{}");

    var observations = ThresholdCalibration.read(reports);

    assertEquals(List.of(0.04, 0.1), observations.stream().map(ThresholdCalibration.Observation::firstScore)
        .filter(java.util.Objects::nonNull).toList());
    assertEquals(3, observations.size());
    ThresholdCalibration.main(new String[] {reports.toString()});
    assertTrue(Files.readString(reports.resolve("threshold-calibration.md")).contains("3 logged answers"));
    assertTrue(Files.exists(reports.resolve("threshold-calibration.json")));
  }
}
