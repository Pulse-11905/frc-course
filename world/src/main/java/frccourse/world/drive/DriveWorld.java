package frccourse.world.drive;

import edu.wpi.first.math.geometry.Pose2d;
import frccourse.world.RobotPoseProvider;
import frccourse.world.TruthLog;
import frccourse.world.TruthSink;

/**
 * Extension point for the drivetrain world (v3). The world calls it on its own thread every tick,
 * before the mechanisms. An implementation owns the drive's devices (4 × drive TalonFX, 4 × steer
 * TalonFX, 4 × CANcoder, the Pigeon 2: IDs in robot-spec {@code drivetrain}) through the world's
 * {@link frccourse.world.io.Ports}, so the robot's own drive code runs unchanged in REAL and SIM.
 *
 * <p>The default is {@link MapleSimDrive} (v3, maple-sim: tire grip and slip, walls, true wheel
 * radius). {@link SimpleSwerveDrive} (ideal wheels, no slip) stays available as {@code
 * World.Builder.drive(SimpleSwerveDrive::new)}; {@code drive(null)} = a robot that never moves.
 */
public interface DriveWorld extends RobotPoseProvider {
  /** Step {@code dt} seconds: read the drive controllers, move the robot, write the sensors. */
  void tick(double dt);

  /** The robot's true pose on the field. */
  @Override
  Pose2d pose();

  /** Teleport (scenario setup). */
  void resetPose(Pose2d pose);

  /** Where the robot was placed at boot (true pose, including any start-pose noise). */
  default Pose2d startPose() {
    return pose();
  }

  default void registerChannels(TruthLog truth) {}

  default void record(TruthLog truth) {}

  default void publish(TruthSink sink) {}

  /** A drive world that does nothing and stays at a fixed pose (scenarios that don't drive). */
  static DriveWorld none(Pose2d pose) {
    return new DriveWorld() {
      private volatile Pose2d p = pose;

      @Override
      public void tick(double dt) {}

      @Override
      public Pose2d pose() {
        return p;
      }

      @Override
      public void resetPose(Pose2d pose) {
        p = pose;
      }
    };
  }
}
