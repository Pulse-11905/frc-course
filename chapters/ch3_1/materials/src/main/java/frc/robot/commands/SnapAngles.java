package frc.robot.commands;

import edu.wpi.first.math.geometry.Rotation2d;

/**
 * The headings the driver can snap to (chapter 3.1): the course field's four walls. Given by the
 * course; don't edit it. Field angles, blue alliance's view (0° = facing away from the blue driver
 * station, +x; counter-clockwise positive). The set is the same seen from red (each angle + 180° is
 * also in it), so it never needs flipping.
 */
public final class SnapAngles {
  private SnapAngles() {}

  /** The set, in field degrees. */
  public static final double[] DEGREES = {0.0, 90.0, 180.0, 270.0};

  /** The set as rotations. */
  public static Rotation2d[] all() {
    Rotation2d[] out = new Rotation2d[DEGREES.length];
    for (int i = 0; i < DEGREES.length; i++) {
      out[i] = Rotation2d.fromDegrees(DEGREES[i]);
    }
    return out;
  }
}
