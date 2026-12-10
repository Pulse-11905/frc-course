package frccourse.world.vision;

import edu.wpi.first.apriltag.AprilTag;
import edu.wpi.first.apriltag.AprilTagFieldLayout;
import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Pose3d;
import edu.wpi.first.math.geometry.Translation3d;
import java.util.ArrayList;
import java.util.List;

/**
 * Which tags a camera can see from a pose, by geometry alone (pinhole camera, no PhotonLib): the
 * tag's centre and its 4 corners inside the image, the tag facing the camera, and big enough in
 * pixels. PhotonLib's own sim decides what the cameras really report (recorded in the vision truth);
 * this is the expectation scenarios and tests use ("from here the front camera sees tags 1 and 2").
 */
public final class VisionGeometry {
  /** Tag side (m), robot-spec {@code field.tagSizeM}. */
  public static final double TAG_SIZE_M = 0.1651;

  /** PhotonLib's default minimum target area (pixels). */
  public static final double MIN_AREA_PX = 100;

  private VisionGeometry() {}

  /** Focal length in pixels from the diagonal field of view. */
  public static double focalPx(CourseField.Camera c) {
    double diag = Math.hypot(c.widthPx(), c.heightPx());
    return diag / 2 / Math.tan(Math.toRadians(c.diagFovDeg()) / 2);
  }

  /** The tag ids camera {@code c} sees with the robot at {@code robot} (sorted by id). */
  public static List<Integer> visibleTags(AprilTagFieldLayout layout, CourseField.Camera c, Pose2d robot) {
    Pose3d cam = new Pose3d(robot).plus(c.robotToCamera());
    List<Integer> out = new ArrayList<>();
    for (AprilTag t : layout.getTags()) {
      if (sees(c, cam, t.pose)) out.add(t.ID);
    }
    out.sort(Integer::compare);
    return out;
  }

  /** True if a camera at {@code cam} (field frame) sees a tag at {@code tag}. */
  public static boolean sees(CourseField.Camera c, Pose3d cam, Pose3d tag) {
    // the tag faces the camera: its normal (+X) points toward the camera
    Translation3d toCam = cam.getTranslation().minus(tag.getTranslation());
    Translation3d normal = new Translation3d(1, 0, 0).rotateBy(tag.getRotation());
    if (dot(toCam, normal) <= 0.05 * toCam.getNorm()) return false;
    double f = focalPx(c);
    double h = TAG_SIZE_M / 2;
    double[][] corners = {{0, 0}, {-h, -h}, {-h, h}, {h, h}, {h, -h}};
    double minU = Double.MAX_VALUE, maxU = -Double.MAX_VALUE, minV = Double.MAX_VALUE, maxV = -Double.MAX_VALUE;
    for (double[] k : corners) {
      // corner in the tag's plane (tag frame: y left, z up), then in the camera frame
      Pose3d p = tag.plus(new edu.wpi.first.math.geometry.Transform3d(0, k[0], k[1], new edu.wpi.first.math.geometry.Rotation3d()));
      Translation3d r = p.relativeTo(cam).getTranslation();
      if (r.getX() <= 0.05) return false;
      double u = c.widthPx() / 2.0 - f * r.getY() / r.getX();
      double v = c.heightPx() / 2.0 - f * r.getZ() / r.getX();
      if (u < 0 || u > c.widthPx() || v < 0 || v > c.heightPx()) return false;
      minU = Math.min(minU, u);
      maxU = Math.max(maxU, u);
      minV = Math.min(minV, v);
      maxV = Math.max(maxV, v);
    }
    return (maxU - minU) * (maxV - minV) >= MIN_AREA_PX;
  }

  private static double dot(Translation3d a, Translation3d b) {
    return a.getX() * b.getX() + a.getY() * b.getY() + a.getZ() * b.getZ();
  }
}
