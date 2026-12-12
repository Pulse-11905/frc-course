package frccourse.scenarios.ch1_5;

import com.ctre.phoenix6.configs.Slot0Configs;
import frccourse.world.ArmTruth;
import frccourse.world.RobotSpec;
import frccourse.world.World;
import frccourse.world.WorldEvent;
import frccourse.world.io.PhoenixTalonPort;
import frccourse.world.physics.Motor;
import java.util.List;

/**
 * The arm's feedforward in the Talon's units (volts per arm rotation, per rotation per second, ...,
 * with {@code Arm_Cosine} gravity) as the world's physics implies it, and the gains the robot really
 * put on the Talon, read back from the device through the world's own handle.
 *
 * <p>From the world's arm model ({@code ArmPhysics}): motor torque at the arm = efficiency · ratio ·
 * Kt · I, I = (V − ω_rotor / Kv) / R. At a steady speed ω (arm, rad/s) and angle θ the voltage that
 * balances gravity, Coulomb and viscous friction is {@code kS·sgn(ω) + kV·ω + kG·cos θ} with
 * <pre>
 *   kG = m g r_com · R / (eff · ratio · Kt)
 *   kS = friction · R / (eff · ratio · Kt)
 *   kV = 2π · (ratio / Kv + viscous · R / (eff · ratio · Kt))          (per arm rot/s)
 *   kA = 2π · (m L² / 3) · R / (eff · ratio · Kt)                      (per arm rot/s²)
 * </pre>
 * Chapter 1.5 grades the gains against these; 1.7 uses the same model the other way round.
 */
public final class ArmFeedforward {
  private ArmFeedforward() {}

  public record Gains(double kS, double kV, double kA, double kG) {}

  public static Gains of(RobotSpec spec, ArmTruth t) {
    Motor m = Motor.krakenX60(false); // the core requests run FOC off: Phoenix 26.70 models them so
    double ratio = spec.arm().gearRatio();
    double voltsPerNm = m.resistance() / (t.gearboxEfficiency() * ratio * m.kt());
    double moi = t.massKg() * spec.arm().lengthM() * spec.arm().lengthM() / 3.0;
    return new Gains(
        t.frictionNm() * voltsPerNm,
        2 * Math.PI * (ratio / m.kv() + t.viscousNmPerRadPerSec() * voltsPerNm),
        2 * Math.PI * moi * voltsPerNm,
        t.massKg() * 9.81 * t.centerOfMassM() * voltsPerNm);
  }

  /** Read Slot 0 from the arm's Talon (real time) and record it as "slot0" events (kS, kV, kA, kG). */
  public static void recordSlot0(World w) {
    Slot0Configs s = new Slot0Configs();
    if (!(w.arm().motor() instanceof PhoenixTalonPort p)) return;
    boolean ok = false;
    for (int attempt = 0; attempt < 5; attempt++) {
      if (p.talon().getConfigurator().refresh(s, 0.5).isOK()) {
        ok = true;
        break;
      }
    }
    if (!ok) return;
    long now = w.timeUs();
    w.truth().event(new WorldEvent(now, "slot0", "kS", s.kS));
    w.truth().event(new WorldEvent(now, "slot0", "kV", s.kV));
    w.truth().event(new WorldEvent(now, "slot0", "kA", s.kA));
    w.truth().event(new WorldEvent(now, "slot0", "kG", s.kG));
    w.truth().event(new WorldEvent(now, "slot0", "kP", s.kP));
  }

  /** The last recorded Slot 0 gains, or null. */
  public static Gains recorded(List<WorldEvent> slot0) {
    double ks = Double.NaN, kv = Double.NaN, ka = Double.NaN, kg = Double.NaN;
    for (WorldEvent e : slot0) {
      switch (e.detail()) {
        case "kS" -> ks = e.value();
        case "kV" -> kv = e.value();
        case "kA" -> ka = e.value();
        case "kG" -> kg = e.value();
        default -> {}
      }
    }
    return Double.isNaN(kv) ? null : new Gains(ks, kv, ka, kg);
  }

  /**
   * The worst difference (volts) between two feedforwards over the arm's range (−5° to 105°) at
   * steady speeds up to ±{@code maxRps} arm rotations per second. Returns {volts, angleDeg, rps}.
   */
  public static double[] worstDifference(Gains a, Gains b, double maxRps) {
    double worst = -1, at = 0, atV = 0;
    for (double deg = -5; deg <= 105; deg += 1) {
      double c = Math.cos(Math.toRadians(deg));
      for (double v = -maxRps; v <= maxRps + 1e-9; v += maxRps / 10) {
        double sgn = Math.abs(v) < 1e-9 ? 0 : Math.signum(v);
        double fa = a.kS() * sgn + a.kV() * v + a.kG() * c;
        double fb = b.kS() * sgn + b.kV() * v + b.kG() * c;
        double d = Math.abs(fa - fb);
        if (d > worst) {
          worst = d;
          at = deg;
          atV = v;
        }
      }
    }
    return new double[] {worst, at, atV};
  }
}
