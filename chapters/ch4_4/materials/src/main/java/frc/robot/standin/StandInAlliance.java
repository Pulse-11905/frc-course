// STAND-IN until Phase 3 lands: chapter 3.1's alliance helper (the student's, where all flipping
// lives) replaces this class; Drive's AutoBuilder.configure then calls that helper instead.
package frc.robot.standin;

import edu.wpi.first.wpilibj.DriverStation;

/** STAND-IN (chapter 3.1's alliance helper): is the robot on the red alliance? */
public final class StandInAlliance {
  private StandInAlliance() {}

  /** True on red (paths are flipped), false on blue or when the alliance isn't known yet. */
  public static boolean isRed() {
    return DriverStation.getAlliance().orElse(DriverStation.Alliance.Blue)
        == DriverStation.Alliance.Red;
  }
}
