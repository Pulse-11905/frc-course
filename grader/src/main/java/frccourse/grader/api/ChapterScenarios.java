package frccourse.grader.api;

/**
 * One chapter's scenarios and checks. Each chapter has exactly one implementation, named {@code
 * frccourse.scenarios.<folder>.Scenarios} (e.g. {@code frccourse.scenarios.ch1_1.Scenarios}).
 *
 * <p>Java declares <em>what</em> is measured (scenarios, metrics, patterns); {@code chapter.yml}
 * declares the check ids, kinds, comparators and <em>limits</em> (calibration rewrites them without
 * recompiling). A check id in chapter.yml with no metric here is reported as an error.
 */
public interface ChapterScenarios {
  void define(Chapter chapter);
}
