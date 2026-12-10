package frccourse.world.vision;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.wpi.first.apriltag.AprilTagFieldLayout;
import edu.wpi.first.math.geometry.Rotation3d;
import edu.wpi.first.math.geometry.Transform3d;
import frccourse.world.RobotSpec;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

/**
 * The course field's AprilTags and the robot's cameras, from robot-spec ({@code field.aprilTags},
 * {@code vision.cameras}). Pure WPILib (no PhotonLib), so graders and spec tests can use it too.
 *
 * <p>The tag layout is the jar resource {@code frccourse/world/course-field-tags.json} (WPILib's
 * AprilTagFieldLayout JSON): 8 tags (36h11, 6.5 in) on the 8 × 6 m field's walls: 1–2 either side
 * of the goal (x = 0), 3–4 on the far wall (3 at the pickup zone), 5–6 on the y = 0 wall, 7–8 on
 * the y = 6 wall.
 */
public final class CourseField {
  public static final String TAGS_RESOURCE = "/frccourse/world/course-field-tags.json";

  private CourseField() {}

  /** The course field's tag layout (a fresh copy each call; origin = the field's corner). */
  public static AprilTagFieldLayout tags() {
    try (InputStream in = CourseField.class.getResourceAsStream(TAGS_RESOURCE)) {
      if (in == null) throw new IOException("missing resource " + TAGS_RESOURCE);
      return new ObjectMapper().readValue(in, AprilTagFieldLayout.class);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * One camera from robot-spec {@code vision.cameras}.
   *
   * @param robotToCamera robot frame → camera frame (x forward, y left, z up; WPILib angles)
   * @param diagFovDeg diagonal field of view
   */
  public record Camera(
      String name,
      Transform3d robotToCamera,
      double diagFovDeg,
      int widthPx,
      int heightPx,
      double fps,
      double latencyMs) {}

  /** The robot's cameras, in robot-spec order (front, back). */
  public static List<Camera> cameras(RobotSpec spec) {
    List<Camera> out = new ArrayList<>();
    var it = spec.node("vision.cameras").fields();
    while (it.hasNext()) {
      var e = it.next();
      var c = e.getValue();
      Transform3d t =
          new Transform3d(
              c.get("xM").asDouble(),
              c.get("yM").asDouble(),
              c.get("zM").asDouble(),
              new Rotation3d(
                  Math.toRadians(c.get("rollDeg").asDouble()),
                  Math.toRadians(c.get("pitchDeg").asDouble()),
                  Math.toRadians(c.get("yawDeg").asDouble())));
      out.add(
          new Camera(
              c.get("name").asText(),
              t,
              c.get("fovDeg").asDouble(),
              c.get("widthPx").asInt(),
              c.get("heightPx").asInt(),
              c.get("fps").asDouble(),
              c.get("latencyMs").asDouble()));
    }
    return out;
  }

  public static Camera camera(RobotSpec spec, String name) {
    return cameras(spec).stream()
        .filter(c -> c.name().equals(name))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("no camera " + name + " in robot-spec vision.cameras"));
  }
}
