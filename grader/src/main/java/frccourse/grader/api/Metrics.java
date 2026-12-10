package frccourse.grader.api;

/** Reusable measurements. Add new ones here when two chapters need the same thing. */
public final class Metrics {
  private Metrics() {}

  /**
   * Worst disagreement between a measured series (the robot's log) and a truth channel, allowing
   * the measurement to be up to {@code maxLagS} late (CAN latency + the 20 ms loop) and up to 20 ms
   * "early" (a value read partway through a loop is stamped with the loop's start time): for each
   * measured sample, the smallest |measured − truth(t − lag)| over lag ∈ [−0.02, maxLagS].
   * Returns {value, time of the worst sample}. Samples outside [fromS, toS] are skipped.
   */
  public static double[] maxLaggedError(RunContext run, RunContext.TimeSeries measured, String truthChannel,
      double maxLagS, double fromS, double toS) {
    double worst = 0, at = fromS;
    for (int i = 0; i < measured.t().length; i++) {
      double s = measured.t()[i];
      if (s < fromS || s > toS) continue;
      double best = Double.POSITIVE_INFINITY;
      for (double lag = -0.02; lag <= maxLagS + 1e-9; lag += 0.001) {
        double tv = run.truthAt(truthChannel, s - lag);
        if (!Double.isNaN(tv)) best = Math.min(best, Math.abs(measured.v()[i] - tv));
      }
      if (best != Double.POSITIVE_INFINITY && best > worst) {
        worst = best;
        at = s;
      }
    }
    return new double[] {worst, at};
  }

  /** Largest |value| of a truth channel between two times. */
  public static double peakAbs(RunContext run, String channel, double fromS, double toS) {
    return run.truth(channel, fromS, toS, 0.001).maxAbs();
  }

  /**
   * Largest |value| of a truth channel averaged over {@code averageS} (a moving average): the
   * sustained peak. Use it for currents: a one-millisecond spike when a mechanism hits a stop is
   * an artifact of rigid stops, not something a breaker or a motor notices.
   * Returns {value, time of the peak}.
   */
  public static double[] sustainedPeakAbs(RunContext run, String channel, double fromS, double toS, double averageS) {
    RunContext.TimeSeries s = run.truth(channel, fromS, toS, 0.001);
    int n = Math.max(1, (int) Math.round(averageS / 0.001));
    double sum = 0, best = 0, at = fromS;
    double[] v = s.v();
    for (int i = 0; i < v.length; i++) {
      sum += Math.abs(v[i]);
      if (i >= n) sum -= Math.abs(v[i - n]);
      if (i >= n - 1 && sum / n > best) {
        best = sum / n;
        at = s.t()[i];
      }
    }
    return new double[] {best, at};
  }

  /** Least-squares slope of measured vs truth (1 = right units and direction, −1 = inverted). */
  public static double slope(double[] x, double[] y) {
    double mx = 0, my = 0;
    int n = Math.min(x.length, y.length);
    for (int i = 0; i < n; i++) {
      mx += x[i];
      my += y[i];
    }
    mx /= n;
    my /= n;
    double sxy = 0, sxx = 0;
    for (int i = 0; i < n; i++) {
      sxy += (x[i] - mx) * (y[i] - my);
      sxx += (x[i] - mx) * (x[i] - mx);
    }
    return sxx == 0 ? Double.NaN : sxy / sxx;
  }
}
