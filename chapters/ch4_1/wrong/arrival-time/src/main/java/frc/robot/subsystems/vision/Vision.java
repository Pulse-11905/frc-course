package frc.robot.subsystems.vision;

import edu.wpi.first.math.Matrix;
import edu.wpi.first.math.VecBuilder;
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

  /**
   * How much to trust a multi-tag measurement: x and y standard deviations (m) and heading (rad).
   * Fixed for now; chapter 4.2 replaces it with a rule.
   */
  static final Matrix<N3, N1> MULTI_TAG_STD_DEVS = VecBuilder.fill(0.1, 0.1, 0.2);

  private final MeasurementConsumer consumer;
  private final VisionIO[] io;
  private final VisionIOInputsAutoLogged[] inputs;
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

    for (int i = 0; i < io.length; i++) {
      for (VisionIO.CameraObservation observation : inputs[i].observations) {
        // Multi-tag only for now: a single tag's pose is too easy to get wrong (chapter 4.2)
        if (observation.tagCount() < 2) {
          continue;
        }
        // The camera's pose, minus where the camera sits on the robot = the robot's pose
        Pose3d robotPose = observation.fieldToCamera().transformBy(robotToCamera[i].inverse());
        // Stamped with when the image was taken: the estimator puts it where the robot was then
        consumer.accept(robotPose.toPose2d(), Timer.getFPGATimestamp(), MULTI_TAG_STD_DEVS);
      }
    }
  }
}
