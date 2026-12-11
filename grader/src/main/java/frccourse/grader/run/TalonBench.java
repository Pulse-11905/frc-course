package frccourse.grader.run;

import com.ctre.phoenix6.StatusSignal;
import com.ctre.phoenix6.configs.TalonFXConfiguration;
import com.ctre.phoenix6.controls.ControlRequest;
import com.ctre.phoenix6.controls.DutyCycleOut;
import com.ctre.phoenix6.controls.Follower;
import com.ctre.phoenix6.controls.MotionMagicVoltage;
import com.ctre.phoenix6.controls.NeutralOut;
import com.ctre.phoenix6.controls.PositionVoltage;
import com.ctre.phoenix6.controls.VelocityVoltage;
import com.ctre.phoenix6.controls.VoltageOut;
import com.ctre.phoenix6.hardware.TalonFX;
import com.ctre.phoenix6.signals.GravityTypeValue;
import com.ctre.phoenix6.signals.InvertedValue;
import com.ctre.phoenix6.signals.MotorAlignmentValue;
import com.ctre.phoenix6.signals.NeutralModeValue;
import com.ctre.phoenix6.signals.StaticFeedforwardSignValue;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.wpilib.system.RobotController;
import frccourse.grader.graph.GraphRenderer;
import frccourse.grader.sim.TalonConfigs;
import frccourse.grader.sim.TalonRequests;
import frccourse.world.World;
import frccourse.world.io.SteppedTalon;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The Talon bench: black-box comparisons of the world's {@link SteppedTalon} (the course's model of
 * a TalonFX's onboard control, the fast tier's Talon) against a real Phoenix 6 TalonFX sim device,
 * on the course robot's own mechanisms. Each case sends the <em>same</em> configuration and the same
 * control-request objects every 20 ms (a robot loop) to
 *
 * <ul>
 *   <li>real time: a Phoenix sim TalonFX (this program's own handle, like robot code's), the world's
 *       physics on its 1 ms thread (World.Mode.REALTIME, as graded); and
 *   <li>stepped: the world's SteppedTalon (World.Mode.STEPPED, {@code TalonRequests}).
 * </ul>
 *
 * and records the world's truth (both worlds run the same physics code) plus what the Talon
 * reports, then prints the differences and writes {@code bench.json} and one PNG per case and
 * channel (Phoenix dashed, model solid). It never looks inside Phoenix: only what goes in and what
 * the mechanism does.
 *
 * <p>Run it on any robot project built from the template (natives and classpath, like the harness
 * self-test, grader/README.md):
 *
 * <pre>
 * ./gradlew -I &lt;course&gt;/gradle/course-init.gradle courseArgfile
 * java @build/course/java.args frccourse.grader.run.TalonBench --out &lt;dir&gt; [--cases elev-mm,shooter-vel]
 * </pre>
 */
public final class TalonBench {
  static final double LOOP_S = 0.02;
  static final double SAMPLE_S = 0.001;

  /** What a case can do each loop. */
  interface Driver {
    void send(int canId, ControlRequest r);

    void setPosition(int canId, double rot);

    void configure(int canId, TalonFXConfiguration c);

    World world();
  }

  /** One comparison: world options, configurations, and what it sends at time t (s) each loop. */
  record Case(String name, String what, double seconds, Consumer<World.Builder> world,
      Map<Integer, TalonFXConfiguration> configs, Script script, List<String> channels, int signalsFrom) {}

  interface Script {
    void loop(double t, Driver d);
  }

  // ---------------------------------------------------------------- the cases

  static TalonFXConfiguration elevatorConfig(double statorA) {
    TalonFXConfiguration c = new TalonFXConfiguration();
    c.Feedback.SensorToMechanismRatio = 63.66; // rotor rotations per meter (robot-spec)
    c.MotorOutput.Inverted = InvertedValue.CounterClockwise_Positive;
    c.MotorOutput.NeutralMode = NeutralModeValue.Brake;
    c.CurrentLimits.StatorCurrentLimit = statorA;
    c.CurrentLimits.StatorCurrentLimitEnable = statorA > 0;
    c.Slot0.kP = 80;
    c.Slot0.kD = 2;
    c.Slot0.kS = 0.02;
    c.Slot0.kV = 7.9;
    c.Slot0.kG = 0.12;
    c.Slot0.GravityType = GravityTypeValue.Elevator_Static;
    c.MotionMagic.MotionMagicCruiseVelocity = 1.0;
    c.MotionMagic.MotionMagicAcceleration = 3.0;
    c.SoftwareLimitSwitch.ForwardSoftLimitThreshold = 0.63;
    c.SoftwareLimitSwitch.ReverseSoftLimitThreshold = 0.01;
    return c;
  }

  static TalonFXConfiguration followerConfig(double statorA) {
    TalonFXConfiguration c = new TalonFXConfiguration();
    c.MotorOutput.NeutralMode = NeutralModeValue.Brake;
    c.CurrentLimits.StatorCurrentLimit = statorA;
    c.CurrentLimits.StatorCurrentLimitEnable = statorA > 0;
    return c;
  }

  static TalonFXConfiguration shooterConfig(boolean courseLimits) {
    TalonFXConfiguration c = new TalonFXConfiguration();
    c.MotorOutput.NeutralMode = NeutralModeValue.Coast;
    if (courseLimits) {
      c.CurrentLimits.StatorCurrentLimit = 80;
      c.CurrentLimits.StatorCurrentLimitEnable = true;
    }
    c.Slot0.kS = 0.03;
    c.Slot0.kV = 0.1241;
    c.Slot0.kP = 0.8;
    return c;
  }

  static TalonFXConfiguration shooterFollower() {
    TalonFXConfiguration c = new TalonFXConfiguration();
    c.MotorOutput.NeutralMode = NeutralModeValue.Coast;
    c.CurrentLimits.StatorCurrentLimit = 80;
    c.CurrentLimits.StatorCurrentLimitEnable = true;
    return c;
  }

  static TalonFXConfiguration armConfig() {
    TalonFXConfiguration c = new TalonFXConfiguration();
    c.Feedback.SensorToMechanismRatio = 60;
    c.MotorOutput.Inverted = InvertedValue.Clockwise_Positive;
    c.MotorOutput.NeutralMode = NeutralModeValue.Brake;
    c.CurrentLimits.StatorCurrentLimit = 40;
    c.CurrentLimits.StatorCurrentLimitEnable = true;
    c.Slot0.kP = 60;
    c.Slot0.kD = 2;
    c.Slot0.kS = 0.013;
    c.Slot0.kV = 7.4;
    c.Slot0.kA = 0.05;
    c.Slot0.kG = 0.18;
    c.Slot0.GravityType = GravityTypeValue.Arm_Cosine;
    c.MotionMagic.MotionMagicCruiseVelocity = 0.5;
    c.MotionMagic.MotionMagicAcceleration = 1.5;
    return c;
  }

  static List<Case> cases() {
    List<Case> l = new ArrayList<>();
    List<String> elev = List.of("Elevator/HeightMeters", "Elevator/VelocityMps", "Elevator/LeaderCurrentAmps",
        "Elevator/FollowerCurrentAmps", "Elevator/LeaderVolts", "Elevator/FollowerVolts");
    List<String> shooter = List.of("Shooter/VelocityRps", "Shooter/CurrentAmps", "Shooter/FollowerCurrentAmps");

    // 1.4 / M1 / 5.x: Motion Magic up and down, Elevator_Static kG, follower opposed, 40 A stator limit
    MotionMagicVoltage mm = new MotionMagicVoltage(0).withEnableFOC(false);
    Follower opposed = new Follower(31, MotorAlignmentValue.Opposed);
    l.add(new Case("elev-mm", "MotionMagicVoltage 0 -> 0.60 m -> 0.20 m, follower opposed, 40 A", 5.0,
        b -> {}, Map.of(31, elevatorConfig(40), 32, followerConfig(40)),
        (t, d) -> {
          d.send(32, opposed);
          d.send(31, mm.withPosition(t < 0.2 ? 0 : t < 2.6 ? 0.60 : 0.20));
        }, elev, 31));

    // 1.4 homing: VoltageOut -1.5 V into the bottom stop from 0.40 m, then NeutralOut (brake)
    VoltageOut vo = new VoltageOut(0).withEnableFOC(false);
    NeutralOut neutral = new NeutralOut();
    l.add(new Case("elev-homing", "VoltageOut -1.5 V from 0.40 m into the bottom stop, then neutral (brake)", 3.0,
        b -> b.elevatorBootM(0.40), Map.of(31, elevatorConfig(40), 32, followerConfig(40)),
        (t, d) -> {
          d.send(32, opposed);
          if (t < 2.0) d.send(31, vo.withOutput(-1.5));
          else d.send(31, neutral);
        }, elev, 31));

    // 1.4: soft limit stops a +3 V push at 0.63 m (enabled after zeroing)
    TalonFXConfiguration soft = elevatorConfig(40);
    soft.SoftwareLimitSwitch.ForwardSoftLimitEnable = true;
    soft.SoftwareLimitSwitch.ReverseSoftLimitEnable = true;
    l.add(new Case("elev-softlimit", "soft limits on (0.01..0.63 m), VoltageOut +3 V then +6 V", 3.5,
        b -> {}, Map.of(31, soft, 32, followerConfig(40)),
        (t, d) -> {
          d.send(32, opposed);
          d.send(31, vo.withOutput(t < 0.2 ? 0 : t < 1.5 ? 3.0 : 6.0));
        }, elev, 31));

    // 1.4's planted mistake: the follower aligned (fights the leader)
    Follower aligned = new Follower(31, MotorAlignmentValue.Aligned);
    l.add(new Case("elev-fight", "follower ALIGNED (fights), VoltageOut +3 V, 40 A stator limits", 2.0,
        b -> {}, Map.of(31, elevatorConfig(40), 32, followerConfig(40)),
        (t, d) -> {
          d.send(32, aligned);
          d.send(31, vo.withOutput(t < 0.2 ? 0 : 3.0));
        }, elev, 31));

    // current limit dynamics: 12 V from the bottom, stator limit 40 A vs none (Phoenix defaults)
    l.add(new Case("elev-12v-40a", "VoltageOut +12 V for 0.4 s, 40 A stator limit", 1.2,
        b -> {}, Map.of(31, elevatorConfig(40), 32, followerConfig(40)),
        (t, d) -> {
          d.send(32, opposed);
          d.send(31, t < 0.1 ? vo.withOutput(0) : t < 0.5 ? vo.withOutput(12) : neutral);
        }, elev, 31));
    TalonFXConfiguration defaults = elevatorConfig(0);
    defaults.CurrentLimits = new TalonFXConfiguration().CurrentLimits; // Phoenix's defaults (stator 120 A, supply 70 A)
    TalonFXConfiguration fdefaults = new TalonFXConfiguration();
    fdefaults.MotorOutput.NeutralMode = NeutralModeValue.Brake;
    l.add(new Case("elev-12v-default", "VoltageOut +12 V for 0.4 s, Phoenix's default current limits", 1.2,
        b -> {}, Map.of(31, defaults, 32, fdefaults),
        (t, d) -> {
          d.send(32, opposed);
          d.send(31, t < 0.1 ? vo.withOutput(0) : t < 0.5 ? vo.withOutput(12) : neutral);
        }, elev, 31));

    // PositionVoltage with a large kS: is kS applied by the error's sign or the velocity reference's?
    TalonFXConfiguration pos = elevatorConfig(40);
    pos.Slot1.kP = 10;
    pos.Slot1.kS = 0.6;
    pos.Slot1.kG = 0.12;
    pos.Slot1.GravityType = GravityTypeValue.Elevator_Static;
    PositionVoltage pv = new PositionVoltage(0).withEnableFOC(false).withSlot(1);
    l.add(new Case("elev-pos-ks", "PositionVoltage slot 1 (kP 10, kS 0.6, default StaticFeedforwardSign) to 0.30 m", 3.0,
        b -> {}, Map.of(31, pos, 32, followerConfig(40)),
        (t, d) -> {
          d.send(32, opposed);
          d.send(31, pv.withPosition(t < 0.2 ? 0 : 0.30));
        }, elev, 31));
    TalonFXConfiguration posCl = elevatorConfig(40);
    posCl.Slot1 = pos.Slot1.clone();
    posCl.Slot1.StaticFeedforwardSign = StaticFeedforwardSignValue.UseClosedLoopSign;
    l.add(new Case("elev-pos-ks-cl", "PositionVoltage slot 1 (kP 10, kS 0.6, UseClosedLoopSign) to 0.30 m", 3.0,
        b -> {}, Map.of(31, posCl, 32, followerConfig(40)),
        (t, d) -> {
          d.send(32, opposed);
          d.send(31, pv.withPosition(t < 0.2 ? 0 : 0.30));
        }, elev, 31));

    // 2.5 / 5.1: the shooter's velocity loop, a 12 % energy dip, coast-down
    VelocityVoltage vv = new VelocityVoltage(0).withEnableFOC(false);
    Follower sOpp = new Follower(51, MotorAlignmentValue.Opposed);
    l.add(new Case("shooter-vel", "VelocityVoltage 70 rot/s (kS kV kP), 80 A stator, a 12 % energy dip, then neutral (coast)",
        5.0, b -> {}, Map.of(51, shooterConfig(true), 52, shooterFollower()),
        (t, d) -> {
          d.send(52, sOpp);
          if (t < 3.6) d.send(51, vv.withVelocity(t < 0.1 ? 0 : 70));
          else d.send(51, neutral);
          if (Math.abs(t - 2.5) < 1e-6) d.world().shooter().physics().loseEnergyFromAnyThread(0.12);
        }, shooter, 51));
    l.add(new Case("shooter-12v-default", "VoltageOut 12 V spin-up, Phoenix's default current limits (no follower)",
        3.0, b -> {}, Map.of(51, shooterConfig(false)),
        (t, d) -> d.send(51, t < 0.1 ? vo.withOutput(0) : vo.withOutput(12)), shooter, 51));
    TalonFXConfiguration supply = shooterConfig(false);
    supply.CurrentLimits.StatorCurrentLimitEnable = false;
    supply.CurrentLimits.SupplyCurrentLimit = 40;
    supply.CurrentLimits.SupplyCurrentLimitEnable = true;
    supply.CurrentLimits.SupplyCurrentLowerTime = 0; // no lower limit
    l.add(new Case("shooter-12v-supply40", "VoltageOut 12 V spin-up, no stator limit, supply limit 40 A (no lower limit)",
        3.0, b -> {}, Map.of(51, supply),
        (t, d) -> d.send(51, t < 0.1 ? vo.withOutput(0) : vo.withOutput(12)), shooter, 51));
    TalonFXConfiguration nolim = shooterConfig(false);
    nolim.CurrentLimits.StatorCurrentLimitEnable = false;
    nolim.CurrentLimits.SupplyCurrentLimitEnable = false;
    l.add(new Case("shooter-12v-nolimits", "VoltageOut 12 V spin-up, every current limit off",
        3.0, b -> {}, Map.of(51, nolim),
        (t, d) -> d.send(51, t < 0.1 ? vo.withOutput(0) : vo.withOutput(12)), shooter, 51));
    l.add(new Case("shooter-vel-supply", "VelocityVoltage 70 rot/s, the course's 80 A stator limit + Phoenix's default supply limits,"
        + " follower opposed", 3.0, b -> {}, Map.of(51, shooterConfig(true), 52, shooterFollower()),
        (t, d) -> {
          d.send(52, sOpp);
          d.send(51, vv.withVelocity(t < 0.1 ? 0 : 70));
        }, shooter, 51));

    // intake roller: DutyCycleOut (fraction of the bus voltage), then coast
    DutyCycleOut dc = new DutyCycleOut(0).withEnableFOC(false);
    TalonFXConfiguration roller = new TalonFXConfiguration();
    roller.MotorOutput.NeutralMode = NeutralModeValue.Coast;
    l.add(new Case("intake-duty", "DutyCycleOut 0.5 then -0.25, then neutral (coast)", 2.5, b -> {},
        Map.of(23, roller),
        (t, d) -> d.send(23, t < 0.1 ? dc.withOutput(0) : t < 1.0 ? dc.withOutput(0.5) : t < 1.8 ? dc.withOutput(-0.25) : neutral),
        List.of("Intake/VelocityRps", "Intake/CurrentAmps"), 23));

    // the arm on its motor encoder (ArmIOMotorIO's configuration): Arm_Cosine kG, Motion Magic 112° -> 45° -> 90°
    MotionMagicVoltage amm = new MotionMagicVoltage(0).withEnableFOC(false);
    l.add(new Case("arm-mm", "arm on the rotor sensor, Arm_Cosine kG, MotionMagicVoltage 112° -> 45° -> 90°", 5.0,
        b -> {}, Map.of(21, armConfig()),
        (t, d) -> {
          if (t == 0) d.setPosition(21, 112.0 / 360);
          d.send(21, amm.withPosition((t < 0.2 ? 112.0 : t < 2.6 ? 45.0 : 90.0) / 360));
        }, List.of("Arm/AngleDegrees", "Arm/VelocityDegPerSec", "Arm/StatorCurrentAmps", "Arm/MotorVolts"), 21));
    return l;
  }

  // ---------------------------------------------------------------- running both ways

  /** What the robot side reads from the leader each loop (Phoenix's signals / the model). */
  static final String[] SIGNALS = {"position", "velocity", "motorVolts", "statorAmps", "supplyAmps"};

  record Trace(double[] t, Map<String, double[]> truth, Map<String, double[]> signals, double[] loopT) {}

  static Trace realtime(Case c) throws Exception {
    World.Builder b = World.builder().seed(1).mode(World.Mode.REALTIME).gamePieces(false);
    c.world().accept(b);
    World w = b.build().makeCurrent();
    w.start();
    var port = (frccourse.world.io.PhoenixTalonPort) w.arm().motor();
    var rotor = port.talon().getRotorPosition(false);
    rotor.setUpdateFrequency(50);
    long dl = System.nanoTime() + 15_000_000_000L;
    while (true) {
      rotor.refresh();
      if (rotor.getStatus().isOK()) break;
      if (System.nanoTime() > dl) throw new IllegalStateException("Phoenix sim never came up");
      Thread.sleep(2);
    }
    if (!w.awaitDevices(15)) throw new IllegalStateException("Phoenix sim devices never answered");
    Map<Integer, TalonFX> talons = new LinkedHashMap<>();
    for (var e : c.configs().entrySet()) {
      TalonFX t = new TalonFX(e.getKey(), new com.ctre.phoenix6.CANBus());
      var st = t.getConfigurator().apply(e.getValue(), 1.0);
      if (!st.isOK()) throw new IllegalStateException("config " + e.getKey() + ": " + st);
      t.setPosition(0, 1.0);
      talons.put(e.getKey(), t);
    }
    if (!w.resyncDevices(15)) throw new IllegalStateException("devices never answered after configuration");
    TalonFX lead = talons.get(c.signalsFrom());
    StatusSignal<?>[] sig = {lead.getPosition(), lead.getVelocity(), lead.getMotorVoltage(), lead.getStatorCurrent(),
        lead.getSupplyCurrent()};
    for (var s : sig) s.setUpdateFrequency(100);
    Driver d = new Driver() {
      @Override
      public void send(int id, ControlRequest r) {
        talons.get(id).setControl(r);
      }

      @Override
      public void setPosition(int id, double rot) {
        talons.get(id).setPosition(rot, 0.5);
      }

      @Override
      public void configure(int id, TalonFXConfiguration cfg) {
        talons.get(id).getConfigurator().apply(cfg, 0.5);
      }

      @Override
      public World world() {
        return w;
      }
    };
    // a Phoenix device keeps its last request (an earlier case's follower still follows): start
    // every mechanism Talon from neutral, like the model
    for (int id : new int[] {21, 23, 31, 32, 41, 51, 52}) {
      TalonFX t = talons.computeIfAbsent(id, k -> new TalonFX(k, new com.ctre.phoenix6.CANBus()));
      t.setControl(new NeutralOut());
    }
    Thread.sleep(100);
    RobotProgram.setEnabled(true, false);
    org.wpilib.driverstation.internal.DriverStationBackend.refreshData(); // the world's enabled() reads the DS
    Thread.sleep(200); // Phoenix sees the enable
    int loops = (int) Math.round(c.seconds() / LOOP_S);
    long t0 = RobotController.getMonotonicTime() / 1000;
    Map<String, List<Double>> sigs = new LinkedHashMap<>();
    for (String s : SIGNALS) sigs.put(s, new ArrayList<>());
    double[] loopT = new double[loops];
    for (int i = 0; i < loops; i++) {
      long due = t0 + (long) (i * LOOP_S * 1e6);
      long now;
      while ((now = RobotController.getMonotonicTime() / 1000) < due) Thread.sleep(Math.max(0, Math.min(5, (due - now) / 1000)));
      loopT[i] = (RobotController.getMonotonicTime() / 1000 - t0) / 1e6;
      com.ctre.phoenix6.BaseStatusSignal.refreshAll(sig);
      for (int k = 0; k < SIGNALS.length; k++) sigs.get(SIGNALS[k]).add(sig[k].getValueAsDouble());
      c.script().loop(i * LOOP_S, d);
    }
    RobotProgram.setEnabled(false, false);
    org.wpilib.driverstation.internal.DriverStationBackend.refreshData();
    Thread.sleep(100);
    w.stop();
    Trace tr = sample(w, t0, c);
    return new Trace(tr.t(), tr.truth(), arrays(sigs), loopT);
  }

  static Trace stepped(Case c) {
    boolean[] en = {false};
    long start = RobotController.getMonotonicTime() / 1000;
    World.Builder b = World.builder().seed(1).mode(World.Mode.STEPPED).startUs(start).enabled(() -> en[0]).gamePieces(false);
    c.world().accept(b);
    World w = b.build().makeCurrent();
    var dev = w.steppedDevices();
    for (var e : c.configs().entrySet()) {
      SteppedTalon t = dev.talon(e.getKey());
      t.applyConfig(TalonConfigs.toStepped(e.getValue()));
      t.setSensorPosition(0);
    }
    Driver d = new Driver() {
      @Override
      public void send(int id, ControlRequest r) {
        if (!TalonRequests.apply(dev.talon(id), r)) throw new IllegalArgumentException("model can't do " + r);
      }

      @Override
      public void setPosition(int id, double rot) {
        dev.talon(id).setSensorPosition(rot);
      }

      @Override
      public void configure(int id, TalonFXConfiguration cfg) {
        dev.talon(id).applyConfig(TalonConfigs.toStepped(cfg));
      }

      @Override
      public World world() {
        return w;
      }
    };
    w.step(0.2); // like the real-time run's wait for the enable
    en[0] = true;
    int loops = (int) Math.round(c.seconds() / LOOP_S);
    long t0 = start + 200_000;
    SteppedTalon lead = dev.talon(c.signalsFrom());
    Map<String, List<Double>> sigs = new LinkedHashMap<>();
    for (String s : SIGNALS) sigs.put(s, new ArrayList<>());
    double[] loopT = new double[loops];
    for (int i = 0; i < loops; i++) {
      loopT[i] = i * LOOP_S;
      double[] v = {lead.positionRot(), lead.velocityRps(), lead.appliedVolts(), lead.statorCurrentAmps(),
          lead.supplyCurrentAmps()};
      for (int k = 0; k < SIGNALS.length; k++) sigs.get(SIGNALS[k]).add(v[k]);
      c.script().loop(i * LOOP_S, d);
      w.step(LOOP_S);
    }
    en[0] = false;
    w.step(0.1);
    Trace tr = sample(w, t0, c);
    return new Trace(tr.t(), tr.truth(), arrays(sigs), loopT);
  }

  static Trace sample(World w, long t0, Case c) {
    int n = (int) Math.round(c.seconds() / SAMPLE_S);
    double[] t = new double[n];
    Map<String, double[]> truth = new LinkedHashMap<>();
    for (String ch : c.channels()) truth.put(ch, new double[n]);
    for (int i = 0; i < n; i++) {
      t[i] = i * SAMPLE_S;
      long us = t0 + (long) (t[i] * 1e6);
      for (String ch : c.channels()) truth.get(ch)[i] = w.truth().at(ch, us);
    }
    return new Trace(t, truth, Map.of(), null);
  }

  static Map<String, double[]> arrays(Map<String, List<Double>> m) {
    Map<String, double[]> o = new LinkedHashMap<>();
    m.forEach((k, v) -> o.put(k, v.stream().mapToDouble(Double::doubleValue).toArray()));
    return o;
  }

  // ---------------------------------------------------------------- comparing

  static Map<String, Object> diff(double[] t, double[] a, double[] b) {
    double max = 0, sum = 0, tMax = 0, aPk = 0, bPk = 0, aEnd = a[a.length - 1], bEnd = b[b.length - 1];
    int n = 0;
    for (int i = 0; i < Math.min(a.length, b.length); i++) {
      if (!Double.isFinite(a[i]) || !Double.isFinite(b[i])) continue;
      double d = Math.abs(a[i] - b[i]);
      if (d > max) {
        max = d;
        tMax = t[i];
      }
      sum += d * d;
      n++;
      aPk = Math.max(aPk, Math.abs(a[i]));
      bPk = Math.max(bPk, Math.abs(b[i]));
    }
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("maxAbsDiff", r(max));
    m.put("atS", r(tMax));
    m.put("rmsDiff", r(n == 0 ? Double.NaN : Math.sqrt(sum / n)));
    m.put("phoenixPeakAbs", r(aPk));
    m.put("modelPeakAbs", r(bPk));
    m.put("phoenixEnd", r(aEnd));
    m.put("modelEnd", r(bEnd));
    m.put("phoenixMeanLast1s", r(meanFrom(t, a, t[t.length - 1] - 1.0)));
    m.put("modelMeanLast1s", r(meanFrom(t, b, t[t.length - 1] - 1.0)));
    return m;
  }

  static double meanFrom(double[] t, double[] v, double from) {
    double s = 0;
    int n = 0;
    for (int i = 0; i < Math.min(t.length, v.length); i++) {
      if (t[i] >= from && Double.isFinite(v[i])) {
        s += v[i];
        n++;
      }
    }
    return n == 0 ? Double.NaN : s / n;
  }

  /** Every k-th point (JSON and graphs don't need 1 kHz). */
  static double[] every(double[] v, int k) {
    double[] o = new double[(v.length + k - 1) / k];
    for (int i = 0; i < o.length; i++) o[i] = v[i * k];
    return o;
  }

  static double r(double x) {
    return Double.isFinite(x) ? Math.round(x * 1e5) / 1e5 : Double.NaN;
  }

  public static void main(String[] argv) throws Exception {
    Map<String, String> a = new LinkedHashMap<>();
    for (int i = 0; i + 1 < argv.length; i += 2) a.put(argv[i].replaceFirst("^--", ""), argv[i + 1]);
    Path out = Path.of(a.getOrDefault("out", "build/course/bench")).toAbsolutePath();
    Files.createDirectories(out);
    List<String> only = a.containsKey("cases") ? List.of(a.get("cases").split(",")) : null;
    System.setProperty("course.harness", "1");
    RobotProgram.initHal();
    Map<String, Object> report = new LinkedHashMap<>();
    int code = 0;
    for (Case c : cases()) {
      if (only != null && !only.contains(c.name())) continue;
      System.out.println("[bench] " + c.name() + ": " + c.what());
      Map<String, Object> cr = new LinkedHashMap<>();
      cr.put("what", c.what());
      try {
        Trace rt = realtime(c);
        Trace st = stepped(c);
        Map<String, Object> chans = new LinkedHashMap<>();
        for (String ch : c.channels()) {
          Map<String, Object> dm = diff(rt.t(), rt.truth().get(ch), st.truth().get(ch));
          chans.put(ch, dm);
          System.out.printf(Locale.ROOT, "[bench]   %-30s max|d| %9.4f at %5.3f s rms %8.4f | Phoenix peak %8.3f end %8.3f"
              + " last-1s mean %8.3f | model peak %8.3f end %8.3f last-1s mean %8.3f%n", ch, dm.get("maxAbsDiff"),
              dm.get("atS"), dm.get("rmsDiff"), dm.get("phoenixPeakAbs"), dm.get("phoenixEnd"),
              dm.get("phoenixMeanLast1s"), dm.get("modelPeakAbs"), dm.get("modelEnd"), dm.get("modelMeanLast1s"));
          plot(out.resolve(c.name() + "-" + ch.replace('/', '_') + ".png"), c, ch, every(rt.t(), 2),
              every(rt.truth().get(ch), 2), every(st.t(), 2), every(st.truth().get(ch), 2));
        }
        Map<String, Object> sigs = new LinkedHashMap<>();
        double[] lt = new double[rt.signals().get("position").length];
        for (int i = 0; i < lt.length; i++) lt[i] = i * LOOP_S;
        for (String s : SIGNALS) {
          Map<String, Object> dm = diff(lt, rt.signals().get(s), st.signals().get(s));
          sigs.put(s, dm);
          System.out.printf(Locale.ROOT, "[bench]   signal %-23s max|d| %9.4f at %5.3f s rms %8.4f%n", s,
              dm.get("maxAbsDiff"), dm.get("atS"), dm.get("rmsDiff"));
          plot(out.resolve(c.name() + "-signal_" + s + ".png"), c, "Talon " + c.signalsFrom() + " " + s, lt,
              rt.signals().get(s), lt, st.signals().get(s));
        }
        cr.put("truth", chans);
        cr.put("signals", sigs);
        double worstLate = 0;
        for (int i = 0; i < rt.loopT().length; i++) worstLate = Math.max(worstLate, rt.loopT()[i] - i * LOOP_S);
        cr.put("realtimeWorstLoopLateS", r(worstLate));
        Map<String, Object> series = new LinkedHashMap<>();
        series.put("t", rt.t());
        for (String ch : c.channels()) {
          series.put(ch, Map.of("phoenix", rt.truth().get(ch), "model", st.truth().get(ch)));
        }
        series.put("loopT", lt);
        for (String s : SIGNALS) series.put("signal:" + s, Map.of("phoenix", rt.signals().get(s), "model", st.signals().get(s)));
        cr.put("series", series);
      } catch (Throwable t) {
        cr.put("error", t.toString());
        System.out.println("[bench]   ERROR " + t);
        t.printStackTrace();
        code = 2;
      }
      report.put(c.name(), cr);
      Files.writeString(out.resolve("bench.json"),
          new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValueAsString(report));
    }
    System.out.flush();
    Runtime.getRuntime().halt(code); // Phoenix leaves non-daemon threads
  }

  static void plot(Path png, Case c, String ch, double[] ta, double[] a, double[] tb, double[] b) {
    try {
      GraphRenderer.Spec s = new GraphRenderer.Spec();
      s.title = c.name() + ": " + ch;
      s.subtitle = c.what();
      s.yLabel = ch;
      s.lines.add(new GraphRenderer.Line("Phoenix sim (real time)", "truth", ta, a, false));
      s.lines.add(new GraphRenderer.Line("course model (stepped)", "measured", tb, b, false));
      GraphRenderer.render(s, png);
    } catch (Throwable t) {
      System.out.println("[bench]   (no graph: " + t + ")");
    }
  }
}
