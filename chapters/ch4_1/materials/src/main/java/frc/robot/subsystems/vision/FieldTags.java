package frc.robot.subsystems.vision;

import edu.wpi.first.apriltag.AprilTagFieldLayout;
import edu.wpi.first.wpilibj.Filesystem;
import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * The course field (chapter 4.1). Given by the course: don't edit it.
 *
 * <p>8 × 6 m of carpet with 8 AprilTags (36h11, 6.5 in) on its walls, origin at the corner behind
 * the goal. The tag layout is {@code src/main/deploy/course-field-tags.json} (WPILib's
 * AprilTagFieldLayout format); the robot reads it from the deploy folder, on the robot and in SIM.
 */
public final class FieldTags {
  public static final double FIELD_LENGTH_M = 8.0;
  public static final double FIELD_WIDTH_M = 6.0;

  private static AprilTagFieldLayout layout;

  private FieldTags() {}

  /** The field's tags (loaded once). */
  public static synchronized AprilTagFieldLayout layout() {
    if (layout == null) {
      try {
        layout =
            new AprilTagFieldLayout(
                Filesystem.getDeployDirectory().toPath().resolve("course-field-tags.json"));
      } catch (IOException e) {
        throw new UncheckedIOException("can't read the course field's tag layout", e);
      }
    }
    return layout;
  }
}
