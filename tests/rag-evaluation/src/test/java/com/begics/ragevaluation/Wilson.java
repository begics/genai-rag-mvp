package com.begics.ragevaluation;

/** The Wilson score interval for a proportion at 95 % confidence; stays inside [0, 1] even for 0 or n successes. */
final class Wilson {
  private static final double Z = 1.959963984540054;

  private Wilson() {}

  /** {@code [low, high]} for {@code successes} out of {@code n}; {@code [0, 1]} when there is no observation. */
  static double[] interval(long successes, long n) {
    if (successes < 0 || n < 0 || successes > n) throw new IllegalArgumentException("Need 0 <= successes <= n");
    if (n == 0) return new double[] {0, 1};
    double p = (double) successes / n;
    double z2 = Z * Z;
    double centre = (p + z2 / (2 * n)) / (1 + z2 / n);
    double margin = Z * Math.sqrt(p * (1 - p) / n + z2 / (4.0 * n * n)) / (1 + z2 / n);
    return new double[] {Math.max(0, centre - margin), Math.min(1, centre + margin)};
  }

  static String format(long successes, long n) {
    double[] interval = interval(successes, n);
    return String.format(java.util.Locale.ROOT, "%d of %d (%.1f %%, 95 %% CI %.1f–%.1f %%)", successes, n,
        n == 0 ? 0 : 100.0 * successes / n, 100 * interval[0], 100 * interval[1]);
  }
}
