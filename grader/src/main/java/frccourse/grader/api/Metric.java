package frccourse.grader.api;

/** Computes one check's measured number from a finished scenario run. */
@FunctionalInterface
public interface Metric {
  Measurement measure(RunContext run);
}
