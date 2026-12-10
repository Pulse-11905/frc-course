// Based on AdvantageKit's vision template, Copyright (c) 2021-2026 Littleton Robotics
// (BSD license, see AdvantageKit-License.md).

package frc.robot.subsystems.vision;

import edu.wpi.first.apriltag.AprilTagFieldLayout;
import edu.wpi.first.math.geometry.Pose3d;
import edu.wpi.first.math.geometry.Transform3d;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import org.photonvision.PhotonCamera;
import org.photonvision.targeting.PhotonPipelineResult;
import org.photonvision.targeting.PhotonTrackedTarget;

/**
 * A PhotonVision camera (chapter 4.1). Given by the course: don't edit it. The only class that
 * talks to PhotonLib, so a PhotonLib upgrade changes this file and nothing else.
 *
 * <p>The same code runs on the robot and in SIM: in SIM the course world publishes each camera's
 * frames over NetworkTables under its name, exactly as a PhotonVision coprocessor does.
 */
public class VisionIOPhotonVision implements VisionIO {
  private final PhotonCamera camera;
  private final AprilTagFieldLayout layout;

  /**
   * @param name the camera's name in PhotonVision (robot-spec {@code vision.cameras}: "front",
   *     "back")
   * @param layout the field's tags
   */
  public VisionIOPhotonVision(String name, AprilTagFieldLayout layout) {
    this.camera = new PhotonCamera(name);
    this.layout = layout;
  }

  @Override
  public void updateInputs(VisionIOInputs inputs) {
    inputs.connected = camera.isConnected();
    List<CameraObservation> observations = new ArrayList<>();
    TreeSet<Integer> tagIds = new TreeSet<>();
    for (PhotonPipelineResult result : camera.getAllUnreadResults()) {
      if (!result.hasTargets()) {
        continue;
      }
      double distanceSum = 0;
      for (PhotonTrackedTarget target : result.targets) {
        distanceSum += target.bestCameraToTarget.getTranslation().getNorm();
        tagIds.add(target.fiducialId);
      }
      double averageDistance = distanceSum / result.targets.size();

      if (result.multitagResult.isPresent()) {
        // Two or more tags: PhotonVision solved one camera pose from all of them
        var multitag = result.multitagResult.get();
        Transform3d fieldToCamera = multitag.estimatedPose.best;
        observations.add(
            new CameraObservation(
                result.getTimestampSeconds(),
                new Pose3d(fieldToCamera.getTranslation(), fieldToCamera.getRotation()),
                multitag.fiducialIDsUsed.size(),
                averageDistance,
                0.0));
      } else {
        // One tag: the camera's pose from that tag's known place on the field
        PhotonTrackedTarget target = result.targets.get(0);
        var tagPose = layout.getTagPose(target.fiducialId);
        if (tagPose.isEmpty()) {
          continue;
        }
        Pose3d fieldToCamera = tagPose.get().transformBy(target.bestCameraToTarget.inverse());
        observations.add(
            new CameraObservation(
                result.getTimestampSeconds(),
                fieldToCamera,
                1,
                target.bestCameraToTarget.getTranslation().getNorm(),
                target.poseAmbiguity));
      }
    }
    inputs.observations = observations.toArray(CameraObservation[]::new);
    inputs.tagIds = tagIds.stream().mapToInt(Integer::intValue).toArray();
  }
}
