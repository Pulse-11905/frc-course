package frc.robot.util;

import com.ctre.phoenix6.StatusCode;
import edu.wpi.first.wpilibj.RobotBase;
import frccourse.world.World;

/**
 * What a CAN device's status really is (chapter 1.6). Given by the course: don't edit it.
 *
 * <p>On a robot, when a device drops off the CAN bus (a loose connector, a tripped breaker), its
 * status frames stop arriving and refreshing its signals returns an error status (such as {@code
 * StatusCode.RxTimeout}); the values stop changing. That status is what you build your "connected"
 * flag from.
 *
 * <p>Phoenix's simulator can't take a device off its bus: in sim the status always comes back OK,
 * even when the course world has "unplugged" the device. So pass every status you check through
 * {@link #status(int, StatusCode)}. On a robot it returns the status unchanged; in the course sim
 * it also turns an unplugged device into {@code RxTimeout}, the status a real refresh would give.
 *
 * <pre>{@code
 * StatusCode s = CanBus.status(WristConstants.MOTOR_ID, BaseStatusSignal.refreshAll(a, b, c));
 * }</pre>
 */
public final class CanBus {
  private CanBus() {}

  /**
   * @param canId the device the status is about
   * @param refreshStatus what {@code refresh()} / {@code BaseStatusSignal.refreshAll(...)} returned
   * @return the status as a real CAN bus would report it
   */
  public static StatusCode status(int canId, StatusCode refreshStatus) {
    if (!refreshStatus.isOK() || !RobotBase.isSimulation()) {
      return refreshStatus;
    }
    World world = World.current();
    return world != null && world.motorDisconnected(canId) ? StatusCode.RxTimeout : refreshStatus;
  }
}
