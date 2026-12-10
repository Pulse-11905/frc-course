package frccourse.grader.api;

import frccourse.world.Fault;
import frccourse.world.World;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The driver-station script of a scenario: a timeline of enable/disable, buttons, axes, waits,
 * loop stalls, faults and world events. The same script runs in both modes: in real time the
 * grader sleeps on FPGA time; in stepped mode every wait is a whole number of 20 ms robot loops.
 *
 * <pre>{@code
 * s.script(ds -> ds
 *     .enable().waitS(0.5)
 *     .mark("deploy").press(Xbox.A).waitS(2.0)
 *     .fault(new Fault.ArmJam(60)).press(Xbox.A).waitS(2.0)
 *     .disable().waitS(0.3));
 * }</pre>
 *
 * Times in {@link RunContext} are seconds since the first {@link #enable()}.
 */
public final class DsScript {
  public sealed interface Step {}

  public record Enable(boolean on, boolean autonomous) implements Step {}

  public record Wait(double seconds) implements Step {}

  public record WaitUntil(String what, Predicate<World> condition, double timeoutS) implements Step {}

  /** Wait until the robot logs {@code key} with a value {@code accept} takes: see {@link #waitUntilLogged}. */
  public record WaitUntilLogged(String what, String key, Predicate<String> accept, double notBeforeS, double timeoutS)
      implements Step {}

  /** Every later wait ends by this many seconds from now at the latest: see {@link #deadline}. */
  public record Deadline(double seconds) implements Step {}

  public record Button(int port, int button, boolean pressed) implements Step {}

  public record Axis(int port, int axis, double value) implements Step {}

  public record Pov(int port, int degrees) implements Step {}

  public record Mark(String name) implements Step {}

  public record StallOnce(double ms) implements Step {}

  public record StallEvery(double periodS, double ms) implements Step {}

  public record ApplyFault(Fault fault, boolean apply) implements Step {}

  public record WorldAction(String what, Consumer<World> action) implements Step {}

  private final List<Step> steps = new ArrayList<>();

  public List<Step> steps() {
    return steps;
  }

  /** Enable teleop. */
  public DsScript enable() {
    steps.add(new Enable(true, false));
    return this;
  }

  public DsScript enableAutonomous() {
    steps.add(new Enable(true, true));
    return this;
  }

  public DsScript disable() {
    steps.add(new Enable(false, false));
    return this;
  }

  public DsScript waitS(double seconds) {
    steps.add(new Wait(seconds));
    return this;
  }

  /** Wait until a world condition holds (checked every 1 ms real time / every loop stepped). */
  public DsScript waitUntil(String what, Predicate<World> condition, double timeoutS) {
    steps.add(new WaitUntil(what, condition, timeoutS));
    return this;
  }

  /**
   * Real time only: wait until the robot's AdvantageKit output {@code key} (as logged with {@code
   * Logger.recordOutput}, e.g. {@code "SelfTest/Step"}) changes to a value {@code accept} takes, at
   * least {@code notBeforeS} after this step starts (a value logged earlier, or already there, doesn't
   * count). The harness watches the outputs through its own AdvantageKit data receiver, added before
   * the robot is constructed. Marks {@code what} when it happens, {@code what:timeout} if it never
   * does (or the outputs can't be watched: then it waits the whole {@code timeoutS}, as before).
   */
  public DsScript waitUntilLogged(String what, String key, Predicate<String> accept, double notBeforeS,
      double timeoutS) {
    steps.add(new WaitUntilLogged(what, key, accept, notBeforeS, timeoutS));
    return this;
  }

  /**
   * From now on no wait ({@link #waitS}, {@link #waitUntil}, {@link #waitUntilLogged}) goes past
   * {@code seconds} from now: a script that ends early on a condition still ends no later than a fixed
   * wait of {@code seconds} would have.
   */
  public DsScript deadline(double seconds) {
    steps.add(new Deadline(seconds));
    return this;
  }

  /** The AdvantageKit output keys the script waits on ({@link #waitUntilLogged}). */
  public java.util.Set<String> loggedKeys() {
    java.util.Set<String> keys = new java.util.LinkedHashSet<>();
    for (Step s : steps) if (s instanceof WaitUntilLogged w) keys.add(w.key());
    return keys;
  }

  /** Press and release a driver button (held 0.1 s). */
  public DsScript press(int button) {
    return hold(Xbox.DRIVER, button).waitS(0.1).release(Xbox.DRIVER, button);
  }

  public DsScript hold(int button) {
    return hold(Xbox.DRIVER, button);
  }

  public DsScript release(int button) {
    return release(Xbox.DRIVER, button);
  }

  public DsScript hold(int port, int button) {
    steps.add(new Button(port, button, true));
    return this;
  }

  public DsScript release(int port, int button) {
    steps.add(new Button(port, button, false));
    return this;
  }

  public DsScript axis(int port, int axis, double value) {
    steps.add(new Axis(port, axis, value));
    return this;
  }

  /**
   * Set a controller's POV (d-pad): {@link Xbox#POV_UP}, ... in degrees clockwise from up, or
   * {@link Xbox#POV_CENTER} (-1) to let go. It stays until the next call (like {@link #axis}).
   */
  public DsScript pov(int port, int degrees) {
    steps.add(new Pov(port, degrees));
    return this;
  }

  /** Name this moment; metrics read it with {@link RunContext#markS(String)}. */
  public DsScript mark(String name) {
    steps.add(new Mark(name));
    return this;
  }

  /** Stall the robot's main loop once (the next loop sleeps {@code ms}). */
  public DsScript stallOnce(double ms) {
    steps.add(new StallOnce(ms));
    return this;
  }

  /** From now on, stall the main loop for {@code ms} every {@code periodS} (1.2's pain). 0 = off. */
  public DsScript stallEvery(double periodS, double ms) {
    steps.add(new StallEvery(periodS, ms));
    return this;
  }

  public DsScript fault(Fault f) {
    steps.add(new ApplyFault(f, true));
    return this;
  }

  public DsScript clearFault(Fault f) {
    steps.add(new ApplyFault(f, false));
    return this;
  }

  /** Anything else on the world (e.g. {@code w -> w.pieces().preload()}). */
  public DsScript world(String what, Consumer<World> action) {
    steps.add(new WorldAction(what, action));
    return this;
  }
}
