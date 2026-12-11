package frc.robot.subsystems.vision;

import edu.wpi.first.math.Matrix;
import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Pose3d;
import edu.wpi.first.math.geometry.Transform3d;
import edu.wpi.first.math.numbers.N1;
import edu.wpi.first.math.numbers.N3;
import edu.wpi.first.wpilibj.Timer;
import edu.wpi.first.wpilibj2.command.SubsystemBase;
import org.littletonrobotics.junction.Logger;

/**
 * The robot's vision: camera frames in, pose measurements out to the drive's pose estimator
 * (chapter 4.1). You write the measurement pipeline in {@link #periodic()}.
 *
 * <p>Build it in {@code RobotContainer} with the drive's {@code addVisionMeasurement} as the
 * consumer and one IO per camera (front first, then back), chosen by mode like the arm's IO.
 */
public class Vision extends SubsystemBase {
  /** Where measurements go: {@code drive::addVisionMeasurement}. */
  @FunctionalInterface
  public interface MeasurementConsumer {
    void accept(Pose2d robotPose, double timestampSeconds, Matrix<N3, N1> stdDevs);
  }

  private final MeasurementConsumer consumer;
  private final VisionIO[] io;
  private final VisionIOInputsAutoLogged[] inputs;
  /** When the newest accepted measurement's image was taken (FPGA s). */
  private double lastAcceptedSeconds = Double.NEGATIVE_INFINITY;

  private final String[] names = {VisionConstants.FRONT_NAME, VisionConstants.BACK_NAME};
  private final Transform3d[] robotToCamera = {
    VisionConstants.ROBOT_TO_FRONT, VisionConstants.ROBOT_TO_BACK
  };

  public Vision(MeasurementConsumer consumer, VisionIO frontIO, VisionIO backIO) {
    this.consumer = consumer;
    this.io = new VisionIO[] {frontIO, backIO};
    this.inputs =
        new VisionIOInputsAutoLogged[] {
          new VisionIOInputsAutoLogged(), new VisionIOInputsAutoLogged()
        };
  }

  @Override
  public void periodic() {
    for (int i = 0; i < io.length; i++) {
      io[i].updateInputs(inputs[i]);
      Logger.processInputs("Vision/" + names[i], inputs[i]);
    }

    double now = Timer.getFPGATimestamp();
    for (int i = 0; i < io.length; i++) {
      for (VisionIO.CameraObservation observation : inputs[i].observations) {
        // The camera's pose, minus where the camera sits on the robot = the robot's pose
        Pose3d robotPose = observation.fieldToCamera().transformBy(robotToCamera[i].inverse());
        var reason = VisionTrust.rejectReason(observation, robotPose, now);
        if (reason.isPresent()) {
          VisionDecisionLog.rejected(names[i], observation, robotPose, reason.get());
          continue;
        }
        Matrix<N3, N1> stdDevs =
            VisionTrust.stdDevs(observation.tagCount(), observation.averageTagDistanceM());
        // Stamped with when the image was taken: the estimator puts it where the robot was then
        consumer.accept(robotPose.toPose2d(), observation.timestampSeconds(), stdDevs);
        VisionDecisionLog.accepted(names[i], observation, robotPose, stdDevs);
        lastAcceptedSeconds = Math.max(lastAcceptedSeconds, observation.timestampSeconds());
      }
    }
  }

  /** How long ago the newest accepted measurement's image was taken (s); infinite if never. */
  public double secondsSinceAccepted() {
    return Timer.getFPGATimestamp() - lastAcceptedSeconds;
  }
}
