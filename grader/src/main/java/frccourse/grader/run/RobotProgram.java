package frccourse.grader.run;

import edu.wpi.first.hal.HAL;
import edu.wpi.first.wpilibj.DriverStation;
import edu.wpi.first.wpilibj.RobotBase;
import edu.wpi.first.wpilibj.simulation.DriverStationSim;
import edu.wpi.first.wpilibj.simulation.SimHooks;

/**
 * Starts and stops the student's robot program in-process, without the Sim GUI or a DS socket
 * (what {@code RobotBase.startRobot} does, minus {@code System.exit}). From the spike.
 */
public final class RobotProgram {
  private final String robotClass;
  private RobotBase robot;
  private Thread thread;
  private volatile Throwable crash;

  public RobotProgram(String robotClass) {
    this.robotClass = robotClass;
  }

  /** HAL + driver station in a known state: attached, disabled, two Xbox controllers. */
  public static void initHal() {
    if (!HAL.initialize(500, 0)) throw new IllegalStateException("HAL.initialize failed");
    DriverStationSim.setDsAttached(true);
    DriverStationSim.setEnabled(false);
    DriverStationSim.setAutonomous(false);
    DriverStationSim.setTest(false);
    for (int port = 0; port < 2; port++) {
      DriverStationSim.setJoystickType(port, 1); // XInput gamepad
      DriverStationSim.setJoystickIsXbox(port, true);
      DriverStationSim.setJoystickButtonCount(port, 10);
      DriverStationSim.setJoystickAxisCount(port, 6);
      DriverStationSim.setJoystickPOVCount(port, 1);
      DriverStationSim.setJoystickPOV(port, 0, -1); // centred (the sim's default would be 0 = up)
    }
    DriverStationSim.notifyNewData();
    DriverStation.refreshData();
  }

  public void construct() throws ReflectiveOperationException {
    try {
      robot = (RobotBase) Class.forName(robotClass).getDeclaredConstructor().newInstance();
    } catch (java.lang.reflect.InvocationTargetException e) {
      crash = e.getCause();
      throw e;
    }
  }

  public void start() throws InterruptedException {
    thread =
        new Thread(
            () -> {
              try {
                robot.startCompetition();
              } catch (Throwable t) {
                crash = t;
                if (!(t instanceof frccourse.grader.instrument.ReplayEnd.Finished)) t.printStackTrace();
              }
            },
            "robot main");
    thread.setDaemon(true);
    thread.start();
    long deadline = System.nanoTime() + 20_000_000_000L;
    while (!SimHooks.getProgramStarted()) {
      if (crash != null) throw new IllegalStateException("robot crashed during init", crash);
      if (System.nanoTime() > deadline) throw new IllegalStateException("robot never started");
      Thread.sleep(1);
    }
  }

  public Thread thread() {
    return thread;
  }

  /** Ends the main loop (AdvantageKit closes the WPILOG) and waits for the thread. */
  public void stop() throws InterruptedException {
    robot.endCompetition();
    thread.join(5000);
    if (thread.isAlive()) throw new IllegalStateException("robot thread did not stop");
  }

  /** Throws if the main loop has ended (crashed or returned). */
  public void checkAlive() {
    if (crash != null) throw new IllegalStateException("robot code crashed", crash);
    if (!thread.isAlive()) throw new IllegalStateException("robot main loop ended early");
  }

  public Throwable crash() {
    return crash;
  }

  public static void setEnabled(boolean enabled, boolean autonomous) {
    DriverStationSim.setAutonomous(autonomous);
    DriverStationSim.setEnabled(enabled);
    DriverStationSim.notifyNewData();
  }

  public static void setButton(int port, int button, boolean pressed) {
    DriverStationSim.setJoystickButton(port, button, pressed);
    DriverStationSim.notifyNewData();
  }

  public static void setAxis(int port, int axis, double value) {
    DriverStationSim.setJoystickAxis(port, axis, value);
    DriverStationSim.notifyNewData();
  }

  /** The controller's POV (d-pad) in degrees, clockwise from up; -1 = centred. */
  public static void setPov(int port, int degrees) {
    DriverStationSim.setJoystickPOV(port, 0, degrees);
    DriverStationSim.notifyNewData();
  }
}
