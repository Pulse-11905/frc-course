// Excerpt from FRC 6328's RobotCode2026Public, commit 9e5ad6757d9b0a29c8ba768a2db8ef224f88c179,
// src/main/java/org/littletonrobotics/frc2026/subsystems/hopper/Hopper.java L82-L88.
// Copyright (c) 2025-2026 Littleton Robotics. MIT License (see package-info.java).

package frc.robot.bugs;

/**
 * How full the hopper is, from two distance sensors looking down into it (left and right). Either
 * sensor can have no valid reading at a given moment (nothing in its view, or a glitch); the
 * hopper's depth is then taken from the other one, or from the larger of the two when both are
 * valid. When neither is valid, the last value is kept.
 *
 * <p>Chapter 5.2: fixed as 6328 fixed it (RobotCode2026Public commit f4c6c70): the second branch
 * repeated the first condition, so a reading from the right sensor alone was never used.
 */
public class HopperDepth {
  /** One sensor's reading this loop (AdvantageKit inputs in the original). */
  public static class SensorInputs {
    public boolean valid = false;
    public double distanceMeters = 0.0;

    public SensorInputs(boolean valid, double distanceMeters) {
      this.valid = valid;
      this.distanceMeters = distanceMeters;
    }
  }

  private double maxRawDepth;

  /** Called every loop with both sensors' readings. Returns the depth the rest of the code uses. */
  public double update(SensorInputs sensorLeftInputs, SensorInputs sensorRightInputs) {
    if (sensorLeftInputs.valid && !sensorRightInputs.valid) {
      maxRawDepth = sensorLeftInputs.distanceMeters;
    } else if (!sensorLeftInputs.valid && sensorRightInputs.valid) {
      maxRawDepth = sensorRightInputs.distanceMeters;
    } else if (sensorLeftInputs.valid && sensorRightInputs.valid) {
      maxRawDepth = Math.max(sensorLeftInputs.distanceMeters, sensorRightInputs.distanceMeters);
    }
    return maxRawDepth;
  }
}
