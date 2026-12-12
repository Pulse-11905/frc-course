package frccourse.grader.run;

import org.wpilib.hardware.hal.HAL;
import org.wpilib.driverstation.MatchState;
import org.wpilib.driverstation.RobotState;
import org.wpilib.driverstation.Alliance;
import org.wpilib.driverstation.MatchType;
import org.wpilib.driverstation.DriverStationErrors;
import org.wpilib.driverstation.DriverStation;
import org.wpilib.framework.RobotBase;
import org.wpilib.simulation.DriverStationSim;
import org.wpilib.simulation.SimHooks;
import org.wpilib.driverstation.GenericHID;
import org.wpilib.driverstation.POVDirection;
import org.wpilib.hardware.hal.RobotMode;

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
    if (!HAL.initialize()) throw new IllegalStateException("HAL.initialize failed");
    DriverStationSim.setDsAttached(true);
    DriverStationSim.setEnabled(false);
    DriverStationSim.setRobotMode(RobotMode.TELEOPERATED);
    for (int port = 0; port < 2; port++) {
      DriverStationSim.setJoystickIsGamepad(port, true);
      DriverStationSim.setJoystickGamepadType(port, GenericHID.HIDType.XBOX_ONE.value);
      DriverStationSim.setJoystickButtonsMaximumIndex(port, frccourse.grader.api.Xbox.BUTTON_COUNT);
      DriverStationSim.setJoystickAxesMaximumIndex(port, 6);
      DriverStationSim.setJoystickPOVsMaximumIndex(port, 1);
      DriverStationSim.setJoystickPOV(port, 0, POVDirection.CENTER);
    }
    DriverStationSim.notifyNewData();
    org.wpilib.driverstation.internal.DriverStationBackend.refreshData();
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
    thread.join(1000);
    if (thread.isAlive()) {
      // LoggedRobot only breaks its loop on InterruptedException in waitForObject(); if
      // endCompetition() landed mid-loopFunc(), interrupt wakes it cleanly so Logger.end() runs.
      thread.interrupt();
      thread.join(9000);
    }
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
    DriverStationSim.setRobotMode(autonomous ? RobotMode.AUTONOMOUS : RobotMode.TELEOPERATED);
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
    DriverStationSim.setJoystickPOV(port, 0, povDirection(degrees));
    DriverStationSim.notifyNewData();
  }

  /** WPILib 2027's POV is a direction bitmask: the angle (or -1) as a {@link POVDirection}. */
  static POVDirection povDirection(int degrees) {
    if (degrees < 0) return POVDirection.CENTER;
    return switch (Math.floorMod(Math.round(degrees / 45.0f) * 45, 360)) {
      case 0 -> POVDirection.UP;
      case 45 -> POVDirection.UP_RIGHT;
      case 90 -> POVDirection.RIGHT;
      case 135 -> POVDirection.DOWN_RIGHT;
      case 180 -> POVDirection.DOWN;
      case 225 -> POVDirection.DOWN_LEFT;
      case 270 -> POVDirection.LEFT;
      default -> POVDirection.UP_LEFT;
    };
  }
}
