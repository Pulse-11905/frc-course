package frccourse.grader.run;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Does each simulated Talon do what the robot last commanded it? (Pure; fed by {@link
 * PhoenixWatch}, unit-tested in {@code CommandWatchTest}.)
 *
 * <p>When the machine starves Phoenix's own simulator threads (the device firmware, the CAN frames,
 * the enable feed), the robot loop and the world's physics can run on time while a Talon sits
 * disabled, neutral, or frozen at an old output. A sample is a <b>mismatch</b> when the robot is
 * enabled (past {@link HostStalls#LOOP_WARMUP_S} after the enable), no fault was injected on the
 * motor, the robot's handle last applied an active request, and the device:
 *
 * <ul>
 *   <li>sends no status for more than {@link #STALE_S} s (its simulated firmware isn't running: it
 *       holds an old output, whatever the robot asks; any request, closed-loop too); or
 *   <li>for a closed-loop position or velocity request (not Motion Magic: its reference is the
 *       profile's), reports a closed-loop reference other than the target the robot sent, in a
 *       frame newer than the robot's last change of that target (the command never arrived); or
 *   <li>reports itself disabled, or in a neutral mode (disabled, neutral, coast, static brake)
 *       the robot didn't ask for; or
 *   <li>for an open-loop request ({@code VoltageOut}, {@code DutyCycleOut}), applies a voltage far
 *       from the command ({@literal >} {@link #OPEN_LOOP_TOLERANCE_V} V and 30 %) that hasn't moved
 *       since the mismatch began, with no current or soft/hard limit active on the device (those
 *       are the robot's configuration doing its job; a voltage ramp moves).
 * </ul>
 *
 * Consecutive mismatched samples make a stretch: one {@link HostStalls.Source#PHOENIX} gap, which
 * {@link HostStalls} counts as a host stall when it is longer than a loop plus the threshold.
 * Closed-loop requests are only checked for the device being disabled or neutral (their output
 * depends on the mechanism, so a frozen value isn't evidence).
 */
public final class CommandWatch {
  public static final double OPEN_LOOP_TOLERANCE_V = 1.5;
  /** The applied voltage counts as frozen while it stays within this of where the mismatch began. */
  public static final double FROZEN_V = 0.05;
  /** The device's ControlMode status (50 Hz) is this old: its firmware sim isn't running. */
  public static final double STALE_S = 0.06;
  /** A closed-loop reference this far (+2 %) from the robot's target wasn't delivered. */
  public static final double REFERENCE_TOLERANCE = 0.01;
  static final Set<String> NEUTRAL_REQUESTS = Set.of("EmptyControl", "NeutralOut", "CoastOut", "StaticBrake");
  static final Set<String> NEUTRAL_MODES = Set.of("DisabledOutput", "NeutralOut", "CoastOut", "StaticBrake");

  /**
   * One poll of one device. {@code command}: the robot handle's last applied request name ({@code
   * getAppliedControl().getName()}), {@code commandOutput} its {@code Output} (NaN if none);
   * {@code deviceMode}: the device's {@code ControlMode} status; {@code appliedVolts}: the sim
   * state's motor voltage; {@code limitActive}: a current or soft/hard limit fault on the device;
   * {@code faulted}: the world injected a fault on this motor.
   */
  public record Sample(double tS, boolean robotEnabled, double sinceEnableS, String command, double commandOutput,
      boolean deviceEnabled, String deviceMode, double appliedVolts, double busVolts, boolean limitActive,
      boolean faulted, double statusAgeS, double target, double deviceReference, boolean referenceFresh) {
    public Sample(double tS, boolean robotEnabled, double sinceEnableS, String command, double commandOutput,
        boolean deviceEnabled, String deviceMode, double appliedVolts, double busVolts, boolean limitActive,
        boolean faulted, double statusAgeS) {
      this(tS, robotEnabled, sinceEnableS, command, commandOutput, deviceEnabled, deviceMode, appliedVolts, busVolts,
          limitActive, faulted, statusAgeS, Double.NaN, Double.NaN, false);
    }

    public Sample(double tS, boolean robotEnabled, double sinceEnableS, String command, double commandOutput,
        boolean deviceEnabled, String deviceMode, double appliedVolts, double busVolts, boolean limitActive,
        boolean faulted) {
      this(tS, robotEnabled, sinceEnableS, command, commandOutput, deviceEnabled, deviceMode, appliedVolts, busVolts,
          limitActive, faulted, 0);
    }
  }

  private record Open(double fromS, double lastS, String why, double appliedAtStart) {}

  private final Map<Integer, Open> open = new HashMap<>();
  private final List<HostStalls.Gap> gaps = new ArrayList<>();
  private final int max;

  public CommandWatch(int maxGaps) {
    this.max = maxGaps;
  }

  /** Why this sample is a mismatch, or null. {@code frozenFrom}: the applied voltage when the stretch began. */
  static String mismatch(Sample s, Double frozenFrom) {
    if (!s.robotEnabled() || s.sinceEnableS() < HostStalls.LOOP_WARMUP_S || s.faulted()) return null;
    String cmd = s.command();
    if (cmd == null || NEUTRAL_REQUESTS.contains(cmd)) return null;
    if (s.statusAgeS() > STALE_S) return "status stale";
    boolean openLoop = cmd.equals("VoltageOut") || cmd.equals("DutyCycleOut");
    double want = Double.NaN;
    if (openLoop && Double.isFinite(s.commandOutput())) {
      want = cmd.equals("VoltageOut") ? s.commandOutput() : s.commandOutput() * s.busVolts();
      if (Math.abs(want) < 0.5) return null; // asking for ~0 V: nothing to see
    }
    if (!s.deviceEnabled()) return "disabled";
    if (s.deviceMode() != null && NEUTRAL_MODES.contains(s.deviceMode())) return "mode " + s.deviceMode();
    if (Double.isFinite(s.target()) && Double.isFinite(s.deviceReference()) && s.referenceFresh()
        && Math.abs(s.deviceReference() - s.target()) > REFERENCE_TOLERANCE + 0.02 * Math.abs(s.target())) {
      return "reference not delivered";
    }
    if (openLoop && Double.isFinite(want) && !s.limitActive()) {
      double off = Math.abs(s.appliedVolts() - want);
      boolean far = off > OPEN_LOOP_TOLERANCE_V && off > 0.3 * Math.abs(want);
      boolean frozen = frozenFrom == null || Math.abs(s.appliedVolts() - frozenFrom) <= FROZEN_V;
      if (far && frozen) return "output frozen";
    }
    return null;
  }

  /** Feed one sample of device {@code canId} (samples in time order). */
  public void sample(int canId, Sample s) {
    Open o = open.get(canId);
    String why = mismatch(s, o == null ? null : o.appliedAtStart());
    if (why != null) {
      // a stale status began when its last frame came
      double from = why.equals("status stale") ? s.tS() - s.statusAgeS() : s.tS();
      if (o == null) open.put(canId, new Open(from, s.tS(), why, s.appliedVolts()));
      else open.put(canId, new Open(o.fromS(), s.tS(), o.why(), o.appliedAtStart()));
      return;
    }
    if (o != null) close(canId, o, s.tS());
  }

  private void close(int canId, Open o, double endS) {
    open.remove(canId);
    if (gaps.size() < max) {
      gaps.add(new HostStalls.Gap(HostStalls.Source.PHOENIX, o.fromS(), endS, "Talon " + canId + " " + o.why()));
    }
  }

  /** Every stretch so far; open ones end at their last mismatched sample. */
  public List<HostStalls.Gap> gaps() {
    List<HostStalls.Gap> out = new ArrayList<>(gaps);
    open.forEach((id, o) -> out.add(new HostStalls.Gap(HostStalls.Source.PHOENIX, o.fromS(), o.lastS(),
        "Talon " + id + " " + o.why())));
    return out;
  }
}
