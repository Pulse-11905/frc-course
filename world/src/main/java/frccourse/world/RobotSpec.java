package frccourse.world;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The course robot, read from {@code robot-spec.yml} (converted to {@code robot-spec.json} at build
 * time and packed in this jar). The single source of truth for every number the world uses.
 *
 * <p>Typed views ({@link #arm()}, {@link #elevator()}, ...) cover what the world needs; {@link
 * #num(String)} reads any other value by dotted path, e.g. {@code spec.num("field.goal.xM")}.
 */
public final class RobotSpec {
  private static volatile RobotSpec course;
  private final JsonNode root;

  private RobotSpec(JsonNode root) {
    this.root = root;
  }

  /** The course robot (the spec packed in this jar). */
  public static RobotSpec course() {
    RobotSpec s = course;
    if (s == null) {
      try (InputStream in = RobotSpec.class.getResourceAsStream("robot-spec.json")) {
        if (in == null) {
          throw new IllegalStateException("robot-spec.json missing from the world jar");
        }
        s = new RobotSpec(new ObjectMapper().readTree(in));
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      course = s;
    }
    return s;
  }

  /** A spec from a JSON file (tests, or a 1.7-style sim-config experiment). */
  public static RobotSpec fromJson(Path file) throws IOException {
    return new RobotSpec(new ObjectMapper().readTree(Files.readAllBytes(file)));
  }

  /** The raw tree. */
  public JsonNode root() {
    return root;
  }

  /** A number by dotted path ("arm.roller.gearRatio"). Throws if missing. */
  public double num(String path) {
    JsonNode n = node(path);
    if (!n.isNumber()) {
      throw new IllegalArgumentException("robot-spec: " + path + " is not a number");
    }
    return n.asDouble();
  }

  public int id(String path) {
    return (int) num(path);
  }

  public JsonNode node(String path) {
    JsonNode n = root;
    for (String part : path.split(java.util.regex.Pattern.quote("."))) {
      n = n.path(part);
    }
    if (n.isMissingNode()) {
      throw new IllegalArgumentException("robot-spec: no " + path);
    }
    return n;
  }

  // ---------------------------------------------------------------- typed views

  public record Arm(
      int motorId,
      int cancoderId,
      double gearRatio,
      double cancoderMagnetOffsetRot,
      double lengthM,
      double massKg,
      double centerOfMassM,
      double hardStopMinDeg,
      double hardStopMaxDeg,
      double deployedDeg,
      double stowedDeg,
      double frictionNm,
      double viscousNmPerRadPerSec,
      int rollerMotorId,
      double rollerGearRatio) {}

  public record Elevator(
      int leaderId,
      int followerId,
      double gearRatio,
      double drumRadiusM,
      double carriageMassKg,
      double hardStopMinM,
      double hardStopMaxM,
      double softLimitMinM,
      double softLimitMaxM,
      double frictionN) {}

  public record Indexer(int motorId, double gearRatio, int sensorId, double pieceDistanceM) {}

  public record Shooter(
      int leaderId,
      int followerId,
      double gearRatio,
      double flywheelMoiKgM2,
      double exitAngleDeg,
      double wheelRadiusM,
      double frictionNm,
      double shotEnergyLossFraction) {}

  public record Superstructure(double elevatorMinHeightWithArmStowedM, double armDeployedBelowDeg) {}

  public Arm arm() {
    return new Arm(
        id("arm.motorId"),
        id("arm.cancoderId"),
        num("arm.gearRatio"),
        num("arm.cancoderMagnetOffsetRot"),
        num("arm.lengthM"),
        num("arm.massKg"),
        num("arm.centerOfMassM"),
        num("arm.hardStopMinDeg"),
        num("arm.hardStopMaxDeg"),
        num("arm.deployedDeg"),
        num("arm.stowedDeg"),
        num("arm.frictionNm"),
        num("arm.viscousNmPerRadPerSec"),
        id("arm.roller.motorId"),
        num("arm.roller.gearRatio"));
  }

  public Elevator elevator() {
    return new Elevator(
        id("elevator.leaderId"),
        id("elevator.followerId"),
        num("elevator.gearRatio"),
        num("elevator.drumRadiusM"),
        num("elevator.carriageMassKg"),
        num("elevator.hardStopMinM"),
        num("elevator.hardStopMaxM"),
        num("elevator.softLimitMinM"),
        num("elevator.softLimitMaxM"),
        num("elevator.frictionN"));
  }

  public Indexer indexer() {
    return new Indexer(
        id("indexer.motorId"),
        num("indexer.gearRatio"),
        id("indexer.sensor.id"),
        num("indexer.sensor.pieceDistanceM"));
  }

  public Shooter shooter() {
    return new Shooter(
        id("shooter.leaderId"),
        id("shooter.followerId"),
        num("shooter.gearRatio"),
        num("shooter.flywheelMoiKgM2"),
        num("shooter.exitAngleDeg"),
        num("shooter.wheelRadiusM"),
        num("shooter.frictionNm"),
        num("shooter.shotEnergyLossFraction"));
  }

  public Superstructure superstructure() {
    return new Superstructure(
        num("superstructure.elevatorMinHeightWithArmStowedM"),
        num("superstructure.armDeployedBelowDeg"));
  }

  public int candleId() {
    return id("leds.candleId");
  }
}
