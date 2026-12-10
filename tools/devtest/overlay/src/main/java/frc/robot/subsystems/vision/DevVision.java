package frc.robot.subsystems.vision;

import edu.wpi.first.math.VecBuilder;
import edu.wpi.first.math.geometry.Pose3d;
import edu.wpi.first.math.geometry.Rotation3d;
import edu.wpi.first.math.geometry.Transform3d;
import edu.wpi.first.wpilibj2.command.SubsystemBase;
import frc.robot.subsystems.drive.Drive;
import org.littletonrobotics.junction.Logger;
import org.photonvision.PhotonCamera;

/**
 * Developer smoke test only (course/tools/devtest): the smallest vision pipeline that feeds the
 * course world's camera frames to the drive's pose estimator. Chapter 4.1's real vision IO
 * replaces it. Camera names and mounts are robot-spec's.
 */
public class DevVision extends SubsystemBase {
  private final Drive drive;
  private final PhotonCamera[] cameras = {new PhotonCamera("front"), new PhotonCamera("back")};
  private final Transform3d[] robotToCamera = {
    new Transform3d(0.25, 0, 0.30, new Rotation3d(0, Math.toRadians(-20), 0)),
    new Transform3d(-0.25, 0, 0.30, new Rotation3d(0, Math.toRadians(-20), Math.PI))
  };
  private int accepted = 0;

  public DevVision(Drive drive) {
    this.drive = drive;
  }

  @Override
  public void periodic() {
    for (int i = 0; i < cameras.length; i++) {
      for (var result : cameras[i].getAllUnreadResults()) {
        if (result.multitagResult.isEmpty()) {
          continue;
        }
        Transform3d fieldToCamera = result.multitagResult.get().estimatedPose.best;
        Pose3d robot =
            new Pose3d(fieldToCamera.getTranslation(), fieldToCamera.getRotation())
                .transformBy(robotToCamera[i].inverse());
        drive.addVisionMeasurement(
            robot.toPose2d(), result.getTimestampSeconds(), VecBuilder.fill(0.1, 0.1, 1e6));
        accepted++;
      }
    }
    Logger.recordOutput("DevVision/Accepted", accepted);
  }
}
