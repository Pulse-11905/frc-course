package frccourse.world.vision;

import org.wpilib.fields.FieldTag;
import org.wpilib.fields.Field;
import org.wpilib.math.geometry.Pose2d;
import org.wpilib.math.geometry.Pose3d;
import org.wpilib.math.geometry.Rotation2d;
import org.wpilib.math.geometry.Rotation3d;
import org.wpilib.math.geometry.Transform3d;
import org.wpilib.math.geometry.Translation3d;
import org.wpilib.math.interpolation.TimeInterpolatableBuffer;
import org.wpilib.networktables.NetworkTableInstance;
import org.wpilib.system.RobotController;
import frccourse.world.Fault;
import frccourse.world.RobotPoseProvider;
import frccourse.world.RobotSpec;
import frccourse.world.TruthLog;
import frccourse.world.TruthSink;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import org.photonvision.PhotonCamera;
import org.photonvision.simulation.PhotonCameraSim;
import org.photonvision.simulation.SimCameraProperties;
import org.photonvision.simulation.VisionSystemSim;
import org.photonvision.targeting.MultiTargetPNPResult;
import org.photonvision.targeting.PhotonPipelineResult;
import org.photonvision.targeting.PhotonTrackedTarget;
import org.photonvision.targeting.PnpResult;
import org.photonvision.targeting.TargetCorner;

/**
 * World v4: PhotonLib's {@link VisionSystemSim} with the course field's 8 tags and robot-spec's two
 * cameras ({@code front}, {@code back}: mount, resolution, fov, fps, latency), fed with the robot's
 * true pose. Each camera's frames are published over NetworkTables under its name, as a PhotonVision
 * coprocessor would, so the robot's {@code PhotonCamera("front")} reads them unchanged.
 *
 * <p>The frame loop is VisionSystemSim's own ({@code update()}), with two additions: the true pose
 * comes from the world's pose history at each frame's capture time, and an active {@link
 * Fault.VisionBadFrames} replaces a fraction of frames with a bad one (chapter 4.2): a far single
 * tag with a wrong pose, an off-field estimate, an ambiguous single tag with its solutions swapped,
 * or an honest frame with a stale capture timestamp. {@link Fault.CameraDead} stops a camera.
 * Every published frame is recorded ({@link #frames()}).
 */
final class PhotonVisionWorld implements VisionWorld {
  private static final double STALE_S = 0.6;

  private final Field layout;
  private final VisionSystemSim sim = new VisionSystemSim("course");
  private final List<Cam> cams = new ArrayList<>();
  private final List<Frame> frames = Collections.synchronizedList(new ArrayList<>());
  private final TimeInterpolatableBuffer<Pose2d> history = TimeInterpolatableBuffer.createBuffer(2.0);
  private final Random random;
  private final double fieldLength;
  private final double fieldWidth;
  private final Map<String, Fault.VisionBadFrames> badFrames = new ConcurrentHashMap<>();
  private volatile Fault.VisionBadFrames badFramesAll;
  private RobotPoseProvider truePose = () -> Pose2d.ZERO;

  private static final class Cam {
    final CourseField.Camera spec;
    final PhotonCameraSim sim;
    volatile boolean dead;
    volatile int tagCount;
    volatile int badFrame;
    volatile int frameCount;
    volatile Pose3d[] seenTags = new Pose3d[0];
    volatile Pose3d cameraPose = Pose3d.ZERO;
    int cTags, cBad, cFrames, cDead;

    Cam(CourseField.Camera spec, PhotonCameraSim sim) {
      this.spec = spec;
      this.sim = sim;
    }
  }

  PhotonVisionWorld(RobotSpec spec, long seed) {
    layout = CourseField.tags();
    random = new Random(seed * 131 + 0x7a6);
    fieldLength = spec.num("field.lengthM");
    fieldWidth = spec.num("field.widthM");
    sim.addAprilTags(layout);
    int i = 0;
    for (CourseField.Camera c : CourseField.cameras(spec)) {
      SimCameraProperties p = new SimCameraProperties();
      p.setCalibration(c.widthPx(), c.heightPx(), Rotation2d.fromDegrees(c.diagFovDeg()));
      p.setCalibError(0.35, 0.10);
      p.setFPS(c.fps());
      p.setAvgLatencyMs(c.latencyMs());
      p.setLatencyStdDevMs(5);
      p.setRandomSeed(seed * 17 + i++);
      PhotonCamera camera = new PhotonCamera(NetworkTableInstance.getDefault(), c.name());
      PhotonCameraSim cs = new PhotonCameraSim(camera, p, layout);
      cs.enableRawStream(false);
      cs.enableProcessedStream(false);
      cs.enableDrawWireframe(false);
      cs.setMinTargetAreaPixels(VisionGeometry.MIN_AREA_PX);
      sim.addCamera(cs, c.robotToCamera());
      cams.add(new Cam(c, cs));
    }
  }

  @Override
  public void attach(RobotPoseProvider p) {
    truePose = p;
  }

  // ---------------------------------------------------------------- the frame loop

  @Override
  public synchronized void periodic() {
    long nowUs = (RobotController.getMonotonicTime() / 1000);
    history.addSample(nowUs / 1e6, truePose.pose());
    List<org.photonvision.simulation.VisionTargetSim> targets = new ArrayList<>(sim.getVisionTargets());
    for (Cam cam : cams) {
      Optional<Long> due = cam.sim.consumeNextEntryTime();
      if (due.isEmpty() || cam.dead) continue;
      long publishNs = due.get(); // PhotonLib 2027 sim times are nanoseconds
      long publishUs = publishNs / 1000;
      double latencyMs = cam.sim.prop.estLatencyMs();
      double captureS = publishUs / 1e6 - latencyMs / 1e3;
      Pose2d robot = history.getSample(captureS).orElse(truePose.pose());
      Pose3d camPose = new Pose3d(robot).plus(cam.spec.robotToCamera());
      cam.cameraPose = camPose;
      PhotonPipelineResult r = cam.sim.process(latencyMs, camPose, targets);
      Fault.BadFrame bad = pickBadFrame(cam);
      if (bad != null && !makeBad(bad, r, cam, camPose)) bad = null;
      cam.sim.submitProcessedFrame(r, publishNs);
      record(cam, r, bad, robot, publishUs);
    }
  }

  private Fault.BadFrame pickBadFrame(Cam cam) {
    Fault.VisionBadFrames f = badFrames.get(cam.spec.name());
    if (f == null) f = badFramesAll;
    if (f == null) return null;
    return random.nextDouble() < f.fraction() ? f.kind() : null;
  }

  /** Turn an honest frame into a bad one in place. False if this frame can't carry that kind. */
  private boolean makeBad(Fault.BadFrame kind, PhotonPipelineResult r, Cam cam, Pose3d camPose) {
    switch (kind) {
      case FAR_SINGLE_TAG -> {
        // the farthest tag facing the camera, seen alone, with a pose 0.6–1.0 m and 8° off
        FieldTag far = null;
        double best = 3.0;
        for (FieldTag t : layout.getTags()) {
          Translation3d toCam = camPose.getTranslation().minus(t.getPose().getTranslation());
          Translation3d normal = new Translation3d(1, 0, 0).rotateBy(t.getPose().getRotation());
          double facing = toCam.getX() * normal.getX() + toCam.getY() * normal.getY();
          double d = toCam.getNorm();
          if (facing > 0.3 * d && d > best) {
            best = d;
            far = t;
          }
        }
        if (far == null) return false;
        double side = random.nextBoolean() ? 1 : -1;
        Pose3d fake =
            camPose.transformBy(
                new Transform3d(0, side * (0.6 + 0.4 * random.nextDouble()), 0, new Rotation3d(0, 0, Math.toRadians(8 * side))));
        replaceTargets(r, far, fake, new Transform3d(camPose, far.getPose()), 0.05);
        return true;
      }
      case AMBIGUOUS -> {
        FieldTag tag = firstSeenTag(r);
        if (tag == null) return false;
        // the planar ambiguity: the camera mirrored across the tag's vertical plane through its normal
        Pose3d camInTag = camPose.relativeTo(tag.getPose());
        Pose3d mirrored =
            new Pose3d(
                new Translation3d(camInTag.getX(), -camInTag.getY(), camInTag.getZ()),
                new Rotation3d(-camInTag.getRotation().getX(), camInTag.getRotation().getY(), -camInTag.getRotation().getZ()));
        Pose3d fake = tag.getPose().transformBy(new Transform3d(mirrored.getTranslation(), mirrored.getRotation()));
        replaceTargets(r, tag, fake, new Transform3d(camPose, tag.getPose()), 0.6);
        return true;
      }
      case OFF_FIELD -> {
        if (!r.hasTargets()) return false;
        // the estimate lands 1.5 m outside the nearest wall and 1 m up
        double x = camPose.getX(), y = camPose.getY();
        double[] d = {x, fieldLength - x, y, fieldWidth - y};
        int k = 0;
        for (int i = 1; i < 4; i++) if (d[i] < d[k]) k = i;
        double fx = k == 0 ? -1.5 : k == 1 ? fieldLength + 1.5 : x;
        double fy = k == 2 ? -1.5 : k == 3 ? fieldWidth + 1.5 : y;
        Pose3d fake = new Pose3d(new Translation3d(fx, fy, camPose.getZ() + 1.0), camPose.getRotation());
        if (r.multitagResult.isPresent()) {
          MultiTargetPNPResult m = r.multitagResult.get();
          m.estimatedPose = new PnpResult(new Transform3d(Pose3d.ZERO, fake), 0.1);
          for (PhotonTrackedTarget t : r.targets) retarget(t, fake);
        } else {
          for (PhotonTrackedTarget t : r.targets) retarget(t, fake);
        }
        return true;
      }
      case STALE -> {
        if (!r.hasTargets()) return false;
        r.metadata.captureTimestampNanos -= (long) (STALE_S * 1e9);
        return true;
      }
    }
    return false;
  }

  private FieldTag firstSeenTag(PhotonPipelineResult r) {
    for (PhotonTrackedTarget t : r.targets) {
      var p = layout.getTagPose(t.fiducialId);
      if (p.isPresent()) return new FieldTag(t.fiducialId, p.get());
    }
    return null;
  }

  /** Point a target's best solution at the tag as seen from {@code fakeCam}. */
  private void retarget(PhotonTrackedTarget t, Pose3d fakeCam) {
    var tag = layout.getTagPose(t.fiducialId);
    if (tag.isEmpty()) return;
    t.bestCameraToTarget = new Transform3d(fakeCam, tag.get());
  }

  /** Replace every target with one detection of {@code tag}, its best pose seen from {@code fake}. */
  private void replaceTargets(PhotonPipelineResult r, FieldTag tag, Pose3d fake, Transform3d truth, double ambiguity) {
    List<TargetCorner> corners;
    if (!r.targets.isEmpty() && r.targets.get(0).detectedCorners != null && r.targets.get(0).detectedCorners.size() == 4) {
      corners = r.targets.get(0).detectedCorners;
    } else {
      corners = List.of(new TargetCorner(600, 380), new TargetCorner(620, 380), new TargetCorner(620, 400), new TargetCorner(600, 400));
    }
    Transform3d best = new Transform3d(fake, tag.getPose());
    double yaw = -Math.toDegrees(Math.atan2(truth.getY(), truth.getX()));
    double pitch = Math.toDegrees(Math.atan2(truth.getZ(), truth.getX()));
    PhotonTrackedTarget t =
        new PhotonTrackedTarget(yaw, pitch, 0.05, 0, tag.getID(), -1, -1f, best, truth, ambiguity, corners, corners);
    r.targets.clear();
    r.targets.add(t);
    r.multitagResult = Optional.empty();
  }

  // ---------------------------------------------------------------- truth

  private void record(Cam cam, PhotonPipelineResult r, Fault.BadFrame bad, Pose2d robot, long publishUs) {
    int[] ids = r.targets.stream().mapToInt(t -> t.fiducialId).sorted().toArray();
    Pose2d implied = null;
    double ambiguity = 0;
    Transform3d robotToCam = cam.spec.robotToCamera();
    if (r.multitagResult.isPresent()) {
      Transform3d fieldToCam = r.multitagResult.get().estimatedPose.best;
      implied = new Pose3d(fieldToCam.getTranslation(), fieldToCam.getRotation()).transformBy(robotToCam.inverse()).toPose2d();
    } else if (!r.targets.isEmpty()) {
      PhotonTrackedTarget t = r.targets.get(0);
      var tag = layout.getTagPose(t.fiducialId);
      if (tag.isPresent()) {
        implied = tag.get().transformBy(t.bestCameraToTarget.inverse()).transformBy(robotToCam.inverse()).toPose2d();
      }
      ambiguity = t.poseAmbiguity;
    }
    frames.add(
        new Frame(publishUs, r.metadata.captureTimestampNanos / 1000, cam.spec.name(), ids, bad, robot, implied, ambiguity));
    cam.tagCount = ids.length;
    cam.badFrame = bad == null ? 0 : bad.ordinal() + 1;
    cam.frameCount++;
    List<Pose3d> seen = new ArrayList<>();
    for (int id : ids) layout.getTagPose(id).ifPresent(seen::add);
    cam.seenTags = seen.toArray(Pose3d[]::new);
  }

  @Override
  public List<Frame> frames() {
    synchronized (frames) {
      return new ArrayList<>(frames);
    }
  }

  @Override
  public void registerChannels(TruthLog t) {
    for (Cam c : cams) {
      String p = "Vision/" + c.spec.name() + "/";
      c.cTags = t.channel(p + "TagCount");
      c.cBad = t.channel(p + "BadFrame");
      c.cFrames = t.channel(p + "Frames");
      c.cDead = t.channel(p + "Dead");
    }
  }

  @Override
  public void record(TruthLog t) {
    for (Cam c : cams) {
      t.set(c.cTags, c.tagCount);
      t.set(c.cBad, c.badFrame);
      t.set(c.cFrames, c.frameCount);
      t.set(c.cDead, c.dead ? 1 : 0);
    }
  }

  @Override
  public void publish(TruthSink sink) {
    for (Cam c : cams) {
      String p = "World/Vision/" + c.spec.name() + "/";
      sink.put(p + "TagCount", c.tagCount);
      sink.put(p + "BadFrame", c.badFrame);
      sink.put(p + "SeenTagPoses", c.seenTags);
      sink.put(p + "CameraPose", c.cameraPose);
    }
  }

  // ---------------------------------------------------------------- faults

  @Override
  public void apply(Fault f) {
    if (f instanceof Fault.VisionBadFrames b) {
      if (b.camera() == null) badFramesAll = b;
      else badFrames.put(camera(b.camera()).spec.name(), b);
    } else if (f instanceof Fault.CameraDead d) {
      camera(d.camera()).dead = true;
    }
  }

  @Override
  public void clear(Fault f) {
    if (f instanceof Fault.VisionBadFrames b) {
      if (b.camera() == null) badFramesAll = null;
      else badFrames.remove(b.camera());
    } else if (f instanceof Fault.CameraDead d) {
      camera(d.camera()).dead = false;
    }
  }

  private Cam camera(String name) {
    for (Cam c : cams) if (c.spec.name().equals(name)) return c;
    throw new IllegalArgumentException("no camera " + name + " (robot-spec vision.cameras)");
  }

  /** PhotonLib's VisionSystemSim (tags + cameras), for checks and debugging. */
  VisionSystemSim system() {
    return sim;
  }
}
