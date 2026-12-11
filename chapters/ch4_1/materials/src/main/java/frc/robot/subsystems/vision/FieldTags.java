package frc.robot.subsystems.vision;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.wpilib.fields.Field;
import org.wpilib.fields.FieldTag;
import org.wpilib.math.geometry.Pose3d;
import org.wpilib.math.geometry.Quaternion;
import org.wpilib.math.geometry.Rotation3d;
import org.wpilib.math.geometry.Translation3d;
import org.wpilib.system.Filesystem;

/**
 * The course field (chapter 4.1). Given by the course: don't edit it.
 *
 * <p>8 × 6 m of carpet with 8 AprilTags (36h11, 6.5 in) on its walls, origin at the corner behind
 * the goal. The tag layout is {@code src/main/deploy/course-field-tags.json}; the robot reads it
 * from the deploy folder, on the robot and in SIM.
 */
public final class FieldTags {
  public static final double FIELD_LENGTH_M = 8.0;
  public static final double FIELD_WIDTH_M = 6.0;

  private static Field layout;

  private FieldTags() {}

  /** The field's tags (loaded once). */
  public static synchronized Field layout() {
    if (layout == null) {
      layout = load(Filesystem.getDeployDirectory().toPath().resolve("course-field-tags.json"));
    }
    return layout;
  }

  /** Load a course tag layout JSON file into a WPILib {@link Field}. */
  public static Field load(Path path) {
    try {
      var root = new ObjectMapper().readTree(path.toFile());
      List<FieldTag> tags = new ArrayList<>();
      for (var t : root.get("tags")) {
        var tr = t.get("pose").get("translation");
        var q = t.get("pose").get("rotation").get("quaternion");
        tags.add(
            new FieldTag(
                t.get("ID").asInt(),
                new Pose3d(
                    new Translation3d(
                        tr.get("x").asDouble(), tr.get("y").asDouble(), tr.get("z").asDouble()),
                    new Rotation3d(
                        new Quaternion(
                            q.get("W").asDouble(),
                            q.get("X").asDouble(),
                            q.get("Y").asDouble(),
                            q.get("Z").asDouble())))));
      }
      var f = root.get("field");
      return new Field(
          "course",
          null,
          null,
          null,
          f.get("length").asDouble(),
          f.get("width").asDouble(),
          "FRC",
          tags);
    } catch (IOException e) {
      throw new UncheckedIOException("can't read the course field's tag layout", e);
    }
  }
}
