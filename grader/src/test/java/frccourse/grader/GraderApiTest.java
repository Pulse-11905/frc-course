package frccourse.grader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import frccourse.grader.api.SourceTree;
import frccourse.grader.api.Variation;
import frccourse.grader.graph.GraphRenderer;
import frccourse.grader.sim.MotorIOBridge;
import frccourse.grader.source.ProFeatures;
import frccourse.world.io.SteppedTalon;
import frccourse.world.physics.Motor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GraderApiTest {
  @TempDir Path tmp;

  @Test
  void variationIsNominalInPublicAndSeededInHidden() {
    Variation pub = new Variation(1, false, null);
    assertEquals(60.0, pub.uniform(60, 40, 85, "jammed at %.0f°"));
    assertNull(pub.description());
    Variation a = new Variation(1001, true, null);
    Variation b = new Variation(1001, true, null);
    double va = a.uniform(60, 40, 85, "jammed at %.0f°");
    assertEquals(va, b.uniform(60, 40, 85, "jammed at %.0f°"));
    assertTrue(va >= 40 && va <= 85);
    assertTrue(a.description().startsWith("jammed at "));
  }

  @Test
  void compareFollowsCourseauto() {
    assertTrue(ChapterYaml.compare(0.3, "<=", 0.5));
    assertFalse(ChapterYaml.compare(0.6, "<=", 0.5));
    assertTrue(ChapterYaml.compare(10, ">=", 9.0));
    assertTrue(ChapterYaml.compare(3, "in", List.of(1, 5)));
    assertFalse(ChapterYaml.compare(Double.NaN, "<=", 1));
    assertEquals("M1", ChapterYaml.normalizeId("m1"));
    assertEquals("robot-prep", ChapterYaml.normalizeId("Robot-Prep"));
  }

  @Test
  void sourceTreeIgnoresComments() throws Exception {
    Path f = tmp.resolve("src/main/java/frc/robot/A.java");
    Files.createDirectories(f.getParent());
    Files.writeString(f, String.join("\n",
        "class A {",
        "  // BaseStatusSignal.refreshAll(x);",
        "  /* FusedCANcoder */ void p() { BaseStatusSignal.refreshAll(a, b); }",
        "  String s = \"// not a comment\";",
        "}"));
    SourceTree src = new SourceTree(tmp);
    assertEquals(1, src.count("refreshAll\\(", "src/main/java/**.java"));
    assertTrue(ProFeatures.scan(src).isEmpty());
    Files.writeString(f, "class A { Object o = new FusedCANcoder(); }");
    assertEquals(1, ProFeatures.scan(src).size());
    assertTrue(ProFeatures.scan(src).get(0).startsWith("FusedCANcoder (src/main/java/frc/robot/A.java:1)"));
    // the Pro chapter's own package is exempt
    Path pro = tmp.resolve("src/main/java/frc/robot/pro/ArmIOPro.java");
    Files.createDirectories(pro.getParent());
    Files.writeString(pro, "class B { Object o = new FusedCANcoder(); boolean f = EnableFOC = true; }");
    assertEquals(1, ProFeatures.scan(src).size());
  }

  @Test
  void proScanFlagsRequestsThatLeaveFocOnByDefault() throws Exception {
    Path f = tmp.resolve("src/main/java/frc/robot/C.java");
    Files.createDirectories(f.getParent());
    SourceTree src = new SourceTree(tmp);
    // turned off in the expression, on the variable, or by an explicit (non-literal) choice: fine
    Files.writeString(f, String.join("\n",
        "class C {",
        "  VoltageOut a = new VoltageOut(0).withEnableFOC(false);",
        "  MotionMagicVoltage b =",
        "      new MotionMagicVoltage(0).withSlot(0).withEnableFOC(false);",
        "  PositionVoltage c = new PositionVoltage(0);",
        "  C() { c.EnableFOC = false; }",
        "  // VoltageOut d = new VoltageOut(0);",
        "}"));
    assertTrue(ProFeatures.scan(src).isEmpty(), ProFeatures.scan(src).toString());
    // left at the default (true): flagged with its line
    Files.writeString(f, String.join("\n",
        "class C {",
        "  VoltageOut a = new VoltageOut(0);",
        "  void go() { motor.setControl(new DutyCycleOut(0.5)); }",
        "}"));
    List<String> hits = ProFeatures.scan(src);
    assertEquals(List.of(
        "FOC left on by default (src/main/java/frc/robot/C.java:2)",
        "FOC left on by default (src/main/java/frc/robot/C.java:3)"), hits);
    // the playtest's 1.1 and 1.2 arms: request fields used through with...() calls; and a fully
    // qualified name
    Files.writeString(f, String.join("\n",
        "class C {",
        "  private final VoltageOut voltageRequest = new VoltageOut(0);",
        "  private final MotionMagicVoltage motionRequest = new MotionMagicVoltage(0);",
        "  private final Object q = new com.ctre.phoenix6.controls.PositionVoltage(0);",
        "  void set(double volts, double deg) {",
        "    motor.setControl(voltageRequest.withOutput(volts));",
        "    motor.setControl(",
        "        motionRequest.withPosition(Units.degreesToRotations(deg)));",
        "  }",
        "}"));
    assertEquals(List.of(
        "FOC left on by default (src/main/java/frc/robot/C.java:2)",
        "FOC left on by default (src/main/java/frc/robot/C.java:3)",
        "FOC left on by default (src/main/java/frc/robot/C.java:4)"), ProFeatures.scan(src));
    // ...and the same requests with FOC turned off (the student's fix)
    Files.writeString(f, String.join("\n",
        "class C {",
        "  private final MotionMagicVoltage motionRequest = new MotionMagicVoltage(0).withEnableFOC(false);",
        "  private final Object q = new com.ctre.phoenix6.controls.PositionVoltage(0).withEnableFOC(false);",
        "}"));
    assertTrue(ProFeatures.scan(src).isEmpty(), ProFeatures.scan(src).toString());
  }

  @Test
  void talonFxConfigurationReachesTheSteppedTalon() {
    var c = new com.ctre.phoenix6.configs.TalonFXConfiguration();
    c.Feedback.SensorToMechanismRatio = 63.66;
    c.MotorOutput.Inverted = com.ctre.phoenix6.signals.InvertedValue.Clockwise_Positive;
    c.MotorOutput.NeutralMode = com.ctre.phoenix6.signals.NeutralModeValue.Brake;
    c.CurrentLimits.StatorCurrentLimit = 40;
    c.CurrentLimits.StatorCurrentLimitEnable = true;
    c.SoftwareLimitSwitch.ForwardSoftLimitThreshold = 0.63;
    c.SoftwareLimitSwitch.ReverseSoftLimitThreshold = 0.01;
    c.MotionMagic.MotionMagicCruiseVelocity = 1.0;
    c.MotionMagic.MotionMagicAcceleration = 3.0;
    c.Slot0.kP = 80;
    c.Slot0.kG = 0.12;
    c.Slot0.GravityType = com.ctre.phoenix6.signals.GravityTypeValue.Elevator_Static;
    c.Slot1.kG = 0.2;
    c.Slot1.GravityType = com.ctre.phoenix6.signals.GravityTypeValue.Arm_Cosine;
    SteppedTalon.Config s = frccourse.grader.sim.TalonConfigs.toStepped(c);
    assertEquals(63.66, s.sensorToMechanismRatio, 1e-9);
    assertTrue(s.invertedClockwisePositive && s.brake);
    assertEquals(40, s.statorCurrentLimitAmps, 1e-9);
    assertFalse(s.softForwardEnabled);
    assertEquals(0.63, s.softForwardRot, 1e-9);
    assertEquals(3.0, s.motionMagicAccelRpss, 1e-9);
    assertEquals(80, s.slots[0].kP, 1e-9);
    assertEquals(SteppedTalon.Gravity.ELEVATOR_STATIC, s.slots[0].gravity);
    assertEquals(SteppedTalon.Gravity.ARM_COSINE, s.slots[1].gravity);
    assertEquals(SteppedTalon.Gravity.NONE, s.slots[2].gravity);
  }

  /** A student-side MotorIO shape, as chapter 1.3 will give it. */
  public interface FakeMotorIO {
    class Inputs {
      public boolean connected;
      public double positionRot;
      public double appliedVolts;
    }

    default void updateInputs(Inputs inputs) {}

    void setVoltage(double volts);

    void setMotionMagic(double rot, int slot, double ffVolts);

    default String describe() {
      return "default";
    }
  }

  @Test
  void motorIOBridgeDrivesTheSteppedTalon() {
    SteppedTalon t = new SteppedTalon(21, false, Motor.krakenX60(), () -> true);
    FakeMotorIO io = (FakeMotorIO) MotorIOBridge.create(FakeMotorIO.class.getName(), t);
    io.setVoltage(3.0);
    // a request reaches the model's control loop requestLatencyTicks (1 ms) later, as on a Talon
    double v = 0;
    for (int i = 0; i < Math.max(1, SteppedTalon.requestLatencyTicks); i++) v = t.terminalVolts();
    assertEquals(SteppedTalon.Mode.VOLTAGE, t.mode());
    assertEquals(3.0, v, 1e-9);
    io.setMotionMagic(0.25, 1, 0.5);
    for (int i = 0; i < Math.max(1, SteppedTalon.requestLatencyTicks); i++) t.terminalVolts();
    assertEquals(SteppedTalon.Mode.MOTION_MAGIC, t.mode());
    t.writeRotor(2.0, 0, 0);
    FakeMotorIO.Inputs in = new FakeMotorIO.Inputs();
    io.updateInputs(in);
    assertTrue(in.connected);
    assertEquals(2.0, in.positionRot, 1e-9);
    assertEquals("default", io.describe());
  }

  @Test
  void graphRendererWritesAPng() throws Exception {
    GraphRenderer.Spec s = new GraphRenderer.Spec();
    s.title = "1.1.3-current  Stall current is capped  [PASS]";
    s.yLabel = "current (A)";
    s.lines.add(new GraphRenderer.Line("truth", "truth", new double[] {0, 1, 2}, new double[] {0, 40, 41}, false));
    s.limit = 55.0;
    s.window = new double[] {0.5, 1.5};
    Path png = tmp.resolve("g.png");
    GraphRenderer.render(s, png);
    byte[] b = Files.readAllBytes(png);
    assertTrue(b.length > 1000 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G');
  }
}
