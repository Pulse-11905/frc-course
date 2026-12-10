package frc.robot.bugs;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Function;

/**
 * A small table-driven test helper: a list of inputs with the output each should give, checked one
 * by one, with every wrong case reported together. Generic in the input type {@code I} and the
 * output type {@code O}, so the same helper checks a depth from two sensor readings, a turning
 * limit from an arm extension, or a heading from a sequence of calls.
 */
final class Cases<I, O> {
  private final Function<I, O> code;
  private final BiPredicate<O, O> same;
  private final List<I> inputs = new ArrayList<>();
  private final List<O> expected = new ArrayList<>();

  private Cases(Function<I, O> code, BiPredicate<O, O> same) {
    this.code = code;
    this.same = same;
  }

  /** Cases for {@code code}, where two outputs match when {@code same} says so. */
  static <I, O> Cases<I, O> of(Function<I, O> code, BiPredicate<O, O> same) {
    return new Cases<>(code, same);
  }

  /** For numbers: equal within {@code tolerance}. */
  static <I> Cases<I, Double> ofNumbers(Function<I, Double> code, double tolerance) {
    return of(code, (a, b) -> Math.abs(a - b) <= tolerance);
  }

  /** Add a case: this input should give this output. */
  Cases<I, O> expect(I input, O output) {
    inputs.add(input);
    expected.add(output);
    return this;
  }

  /** Run every case; fail with all the wrong ones listed. */
  void check() {
    StringBuilder wrong = new StringBuilder();
    for (int i = 0; i < inputs.size(); i++) {
      O got = code.apply(inputs.get(i));
      if (!same.test(got, expected.get(i))) {
        wrong
            .append("\n  ")
            .append(inputs.get(i))
            .append(": expected ")
            .append(expected.get(i))
            .append(", got ")
            .append(got);
      }
    }
    assertTrue(wrong.length() == 0, "wrong cases:" + wrong);
  }
}
