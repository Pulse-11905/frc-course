package frccourse.world;

/**
 * The arm's physical truth: what the world simulates, which the robot code never knows exactly.
 *
 * <ul>
 *   <li>{@link #nominal(RobotSpec)}: the robot spec's CAD numbers ({@code arm.massKg}, ...), the
 *       world's arm until chapter 1.5. Gains worked out from the spec (1.2) match it.
 *   <li>{@link #asBuilt(RobotSpec)}: robot-spec {@code arm.asBuilt}, the arm with its roller, motor
 *       and cable chain on, from chapter 1.5 on ({@link World.Builder#asBuiltArm(boolean)}). Only a
 *       measurement (1.5's SysId) finds it.
 *   <li>Anything else, e.g. chapter 1.7's stand-in "reference robot" with a worn gearbox.
 * </ul>
 *
 * The arm's moment of inertia is {@code massKg · lengthM² / 3} (a uniform bar on the pivot) in every
 * case; {@code gearboxEfficiency} scales the motor's torque at the arm (1 = lossless).
 */
public record ArmTruth(
    double massKg,
    double centerOfMassM,
    double frictionNm,
    double viscousNmPerRadPerSec,
    double gearboxEfficiency) {

  public static ArmTruth nominal(RobotSpec spec) {
    RobotSpec.Arm a = spec.arm();
    return new ArmTruth(a.massKg(), a.centerOfMassM(), a.frictionNm(), a.viscousNmPerRadPerSec(), 1.0);
  }

  public static ArmTruth asBuilt(RobotSpec spec) {
    return new ArmTruth(
        spec.num("arm.asBuilt.massKg"),
        spec.num("arm.asBuilt.centerOfMassM"),
        spec.num("arm.asBuilt.frictionNm"),
        spec.num("arm.asBuilt.viscousNmPerRadPerSec"),
        spec.root().path("arm").path("asBuilt").path("gearboxEfficiency").asDouble(1.0));
  }

  /** The same arm with other numbers in a few places (fitting experiments, 1.7's stand-in robot). */
  public ArmTruth withMassKg(double v) {
    return new ArmTruth(v, centerOfMassM, frictionNm, viscousNmPerRadPerSec, gearboxEfficiency);
  }

  public ArmTruth withFrictionNm(double v) {
    return new ArmTruth(massKg, centerOfMassM, v, viscousNmPerRadPerSec, gearboxEfficiency);
  }

  public ArmTruth withViscous(double v) {
    return new ArmTruth(massKg, centerOfMassM, frictionNm, v, gearboxEfficiency);
  }

  public ArmTruth withGearboxEfficiency(double v) {
    return new ArmTruth(massKg, centerOfMassM, frictionNm, viscousNmPerRadPerSec, v);
  }
}
