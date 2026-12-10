package frccourse.world.vision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import edu.wpi.first.apriltag.AprilTagFieldLayout;
import edu.wpi.first.hal.HAL;
import edu.wpi.first.math.geometry.Pose2d;
import edu.wpi.first.math.geometry.Rotation2d;
import frccourse.world.Fault;
import frccourse.world.RobotSpec;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.photonvision.PhotonCamera;
import org.photonvision.targeting.PhotonPipelineResult;

/**
 * The course field, the camera geometry, and PhotonLib's simulation as the world runs it (real
 * PhotonLib with its natives, a fixed true pose, wall-clock time).
 */
class VisionWorldTest {
  static final RobotSpec SPEC = RobotSpec.course();
  /** On the field's centre line 2 m from the goal wall, facing the goal. */
  static final Pose2d FACING_GOAL = new Pose2d(2.0, 3.0, Rotation2d.k180deg);

  @BeforeAll
  static void hal() {
    HAL.initialize(500, 0);
  }

  @Test
  void theFieldHasEightTagsOnItsWalls() {
    AprilTagFieldLayout l = CourseField.tags();
    assertEquals(8, l.getTags().size());
    assertEquals(8.0, l.getFieldLength(), 1e-9);
    assertEquals(6.0, l.getFieldWidth(), 1e-9);
    for (var t : l.getTags()) {
      double x = t.pose.getX(), y = t.pose.getY();
      assertTrue(x == 0 || x == 8 || y == 0 || y == 6, "tag " + t.ID + " on a wall");
    }
    List<CourseField.Camera> cams = CourseField.cameras(SPEC);
    assertEquals(List.of("front", "back"), cams.stream().map(CourseField.Camera::name).toList());
    assertEquals(Math.toRadians(-20), cams.get(0).robotToCamera().getRotation().getY(), 1e-9, "pitched up 20°");
  }

  @Test
  void geometryFromAKnownPose() {
    AprilTagFieldLayout l = CourseField.tags();
    assertEquals(List.of(1, 2), VisionGeometry.visibleTags(l, CourseField.camera(SPEC, "front"), FACING_GOAL));
    assertEquals(List.of(3, 4), VisionGeometry.visibleTags(l, CourseField.camera(SPEC, "back"), FACING_GOAL));
    // facing a side wall from 1.5 m: the front camera sees only that wall's near tag
    Pose2d facingWall = new Pose2d(2.5, 1.5, Rotation2d.fromDegrees(-90));
    assertEquals(List.of(5), VisionGeometry.visibleTags(l, CourseField.camera(SPEC, "front"), facingWall));
  }

  /** Runs the vision world for {@code seconds} of wall-clock time at the robot's 5 ms cadence. */
  static void run(VisionWorld v, double seconds) throws InterruptedException {
    long end = System.nanoTime() + (long) (seconds * 1e9);
    while (System.nanoTime() < end) {
      v.periodic();
      Thread.sleep(5);
    }
  }

  @Test
  void photonLibSeesWhatTheGeometrySaysAndTheRobotReadsIt() throws Exception {
    VisionWorld v = VisionWorlds.photon(SPEC, 1);
    v.attach(() -> FACING_GOAL);
    PhotonCamera robotSide = new PhotonCamera("front"); // what 4.1's vision IO does
    run(v, 1.0);
    List<VisionWorld.Frame> front = v.frames().stream().filter(f -> f.camera().equals("front")).toList();
    assertTrue(front.size() >= 20, "about 30 fps: " + front.size());
    VisionWorld.Frame last = front.get(front.size() - 1);
    assertEquals("[1, 2]", Arrays.toString(last.tagIds()));
    assertTrue(last.errorM() < 0.15, "multi-tag pose within 15 cm: " + last.errorM());
    assertTrue(last.badFrame() == null);
    List<PhotonPipelineResult> results = robotSide.getAllUnreadResults();
    assertFalse(results.isEmpty(), "the robot's PhotonCamera got frames over NetworkTables");
    PhotonPipelineResult r = results.get(results.size() - 1);
    assertEquals(2, r.getTargets().size());
    assertTrue(r.getMultiTagResult().isPresent(), "multi-tag estimate");
    double ageS = (edu.wpi.first.wpilibj.RobotController.getFPGATime() - r.metadata.captureTimestampMicros) / 1e6;
    assertTrue(ageS > 0.02 && ageS < 0.2, "capture timestamp ~ latency old: " + ageS);
    assertTrue(robotSide.isConnected());
  }

  @Test
  void badFramesAreInjectedAndRecorded() throws Exception {
    VisionWorld v = VisionWorlds.photon(SPEC, 2);
    v.attach(() -> FACING_GOAL);
    for (Fault.BadFrame kind : Fault.BadFrame.values()) {
      Fault f = new Fault.VisionBadFrames(kind, "front", 1.0);
      v.apply(f);
      int before = v.frames().size();
      run(v, 0.3);
      v.clear(f);
      List<VisionWorld.Frame> bad =
          v.frames().subList(before, v.frames().size()).stream().filter(x -> x.camera().equals("front")).toList();
      assertTrue(bad.size() >= 4, kind + ": frames " + bad.size());
      for (VisionWorld.Frame x : bad) {
        assertEquals(kind, x.badFrame(), "recorded as " + kind);
        switch (kind) {
          case FAR_SINGLE_TAG -> {
            assertEquals(1, x.tagIds().length);
            assertTrue(x.errorM() > 0.5, "far tag pose is off: " + x.errorM());
          }
          case OFF_FIELD -> assertTrue(x.impliedPose().getX() < 0, "outside the goal wall: " + x.impliedPose());
          case AMBIGUOUS -> {
            assertEquals(1, x.tagIds().length);
            assertTrue(x.ambiguity() > 0.5);
          }
          case STALE -> assertTrue(x.publishUs() - x.captureUs() > 600_000, "stale timestamp");
        }
      }
    }
    // a dead camera sends nothing
    v.apply(new Fault.CameraDead("back"));
    int before = v.frames().size();
    run(v, 0.3);
    assertTrue(v.frames().subList(before, v.frames().size()).stream().noneMatch(x -> x.camera().equals("back")));
  }
}
