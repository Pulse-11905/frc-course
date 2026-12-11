package frccourse.grader.run;

import frccourse.grader.api.DsScript;
import frccourse.grader.instrument.PhoenixDevices;
import frccourse.world.RobotSpec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The fidelity harness's device report for a <b>forced-stepped</b> run ({@code ScenarioMain
 * --forceMode stepped}): a real-time scenario run on the course's own Talon model instead of
 * Phoenix. Only mechanisms the robot code reaches through the generic {@code MotorIO} (or the
 * stepped piece sensor) are simulated there; a device the code opened through Phoenix directly
 * ({@code new TalonFX(21)} in a student's ArmIOTalonFX, the drive's ModuleIOTalonFX) talks to a
 * Phoenix sim device nothing drives, so a check on that mechanism measures nothing real.
 *
 * <p>Written to run.json {@code fidelity}:
 *
 * <pre>{@code
 * {"forcedFrom": "realtime", "motorIO": {"elevator": [31, 32]}, "phoenixDirect": {"arm": [21, 22]},
 *  "substituted": ["arm"], "ignoredSteps": ["stallOnce"]}
 * }</pre>
 *
 * {@code substituted}: a mechanism the robot reaches through MotorIO, but through course-given code
 * that takes the student's own IO's place only in stepped scenarios (chapter 2.1's ArmIOMotorIO for
 * the student's ArmIOTalonFX): runnable, but the student's own configuration of it isn't exercised.
 */
public final class FidelityDevices {
  private FidelityDevices() {}

  /** Mechanism name per CAN ID (robot-spec.yml). */
  public static Map<Integer, String> mechanisms(RobotSpec spec) {
    Map<Integer, String> m = new TreeMap<>();
    for (int id = 1; id <= 13; id++) m.put(id, "drive"); // 4 modules x (drive, steer, CANcoder) + Pigeon 13
    m.put(spec.arm().motorId(), "arm");
    m.put(spec.arm().cancoderId(), "arm");
    m.put(spec.arm().rollerMotorId(), "intake");
    m.put(spec.elevator().leaderId(), "elevator");
    m.put(spec.elevator().followerId(), "elevator");
    m.put(spec.indexer().motorId(), "indexer");
    m.put(spec.indexer().sensorId(), "indexer");
    m.put(spec.shooter().leaderId(), "shooter");
    m.put(spec.shooter().followerId(), "shooter");
    m.put(spec.candleId(), "leds");
    return m;
  }

  /**
   * After the robot is constructed: {@code motorIoIds} = the CAN IDs the robot asked the stepped
   * MotorIO factory for; the Phoenix devices come from the agent's registry ({@link PhoenixDevices}).
   */
  public static Map<String, Object> report(Set<Integer> motorIoIds, DsScript script) {
    Map<Integer, String> mech = mechanisms(RobotSpec.course());
    Map<String, Set<Integer>> viaMotorIO = new TreeMap<>();
    Map<String, Set<Integer>> direct = new TreeMap<>();
    for (int id : motorIoIds) viaMotorIO.computeIfAbsent(mech.getOrDefault(id, "other"), k -> new TreeSet<>()).add(id);
    // the given swerve IO, served from the stepped world by the agent (sim/SteppedDrive)
    Set<Integer> bridged = frccourse.grader.sim.SteppedDrive.bridgedIds();
    Map<String, Set<Integer>> viaBridge = new TreeMap<>();
    for (int id : bridged) viaBridge.computeIfAbsent(mech.getOrDefault(id, "other"), k -> new TreeSet<>()).add(id);
    for (Object d : PhoenixDevices.all()) {
      int id = deviceId(d);
      if (id < 0 || motorIoIds.contains(id) || bridged.contains(id)) continue;
      String name = mech.get(id);
      if (name == null || name.equals("leds")) continue; // the CANdle: LED colours reach the world without Phoenix
      direct.computeIfAbsent(name, k -> new TreeSet<>()).add(id);
    }
    // the piece sensor's stepped path reads the world directly (PieceSensorIO.create): it counts as modelled
    List<String> substituted = new ArrayList<>();
    if (viaMotorIO.containsKey("arm") && classExists("frc.robot.subsystems.arm.ArmIOTalonFX")
        && classExists("frc.robot.subsystems.arm.ArmIOMotorIO")) {
      substituted.add("arm");
    }
    Set<String> ignored = new TreeSet<>();
    for (DsScript.Step s : script.steps()) {
      if (s instanceof DsScript.StallOnce) ignored.add("stallOnce");
      if (s instanceof DsScript.StallEvery) ignored.add("stallEvery");
    }
    Map<String, Object> r = new LinkedHashMap<>();
    r.put("forcedFrom", "realtime");
    r.put("motorIO", viaMotorIO);
    r.put("bridged", viaBridge);
    r.put("phoenixDirect", direct);
    r.put("substituted", substituted);
    r.put("ignoredSteps", List.copyOf(ignored));
    return r;
  }

  static int deviceId(Object device) {
    try {
      return ((com.ctre.phoenix6.hardware.ParentDevice) device).getDeviceID();
    } catch (Throwable t) {
      return -1;
    }
  }

  static boolean classExists(String name) {
    try {
      Class.forName(name, false, Thread.currentThread().getContextClassLoader());
      return true;
    } catch (Throwable t) {
      return false;
    }
  }
}
