// Copyright (c) 2021-2026 Littleton Robotics
// http://github.com/Mechanical-Advantage
//
// Use of this source code is governed by a BSD
// license that can be found in the LICENSE file
// at the root directory of this project.

package frc.robot.commands;

// Given by the course for chapter 3.3 (from AdvantageKit's TalonFX swerve template's
// DriveCommands, plus the same feedforward fit for the steer motors). Don't edit it: run the
// commands, read the results, and put the numbers where they belong.

import edu.wpi.first.math.filter.SlewRateLimiter;
import edu.wpi.first.math.kinematics.ChassisSpeeds;
import edu.wpi.first.math.util.Units;
import edu.wpi.first.wpilibj.Timer;
import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import frc.robot.subsystems.drive.Drive;
import java.util.LinkedList;
import java.util.List;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;
import org.littletonrobotics.junction.Logger;
import org.littletonrobotics.junction.networktables.LoggedDashboardChooser;

/**
 * Characterization runs for the swerve (chapter 3.3). Each one runs until it's cancelled (let go of
 * the button, or disable), then prints its result and logs it under {@code Characterization/...}.
 * Run them in an open space: the feedforward runs drive straight ahead.
 */
public final class DriveCharacterization {
  private static final double FF_START_DELAY_S = 2.0;
  private static final double FF_RAMP_VOLTS_PER_S = 0.1;
  private static final double STEER_FF_RAMP_VOLTS_PER_S = 0.1;
  private static final double WHEEL_RADIUS_MAX_RAD_PER_S = 0.25;
  private static final double WHEEL_RADIUS_RAMP_RAD_PER_S2 = 0.05;

  private static final double LAUNCH_S = 1.2;

  /** The names the runs get in the auto chooser (the grader selects them by these names). */
  public static final String DRIVE_FF = "Drive FF Characterization";

  public static final String STEER_FF = "Steer FF Characterization";
  public static final String WHEEL_RADIUS = "Wheel Radius Characterization";
  public static final String LAUNCH = "Launch Test";

  private DriveCharacterization() {}

  /**
   * Adds the characterization runs and the launch test to an auto chooser, under the names above.
   * Run one in sim: pick it in the chooser, enable autonomous, disable when it's done.
   */
  public static void addTo(LoggedDashboardChooser<Command> chooser, Drive drive) {
    chooser.addOption(DRIVE_FF, driveFeedforward(drive));
    chooser.addOption(STEER_FF, steerFeedforward(drive));
    chooser.addOption(WHEEL_RADIUS, wheelRadius(drive));
    chooser.addOption(LAUNCH, launch(drive));
  }

  /**
   * The launch test: from standing still, ask for full speed straight ahead (robot relative) for
   * {@value #LAUNCH_S} s, then stop. What the wheels do in the first half second is what the slip
   * current limit is for.
   */
  public static Command launch(Drive drive) {
    return Commands.run(
            () -> drive.runVelocity(new ChassisSpeeds(drive.getMaxLinearSpeedMetersPerSec(), 0, 0)),
            drive)
        .withTimeout(LAUNCH_S)
        .andThen(Commands.runOnce(drive::stop, drive));
  }

  /**
   * Drive feedforward: the drive motors get a slowly rising voltage (0.1 V/s) while the robot
   * drives straight; a line fitted through (wheel speed, volts) gives kS (where it crosses 0) and
   * kV (its slope), in the units the drive Talons use: volts, and volts per wheel rotation per
   * second.
   */
  public static Command driveFeedforward(Drive drive) {
    return feedforward(
        "Drive",
        drive,
        drive::runCharacterization,
        drive::getFFCharacterizationVelocity,
        FF_RAMP_VOLTS_PER_S);
  }

  /**
   * Steer feedforward: the same fit for the steer motors, each module spinning in place (the robot
   * stays where it is). Volts, and volts per module rotation per second.
   */
  public static Command steerFeedforward(Drive drive) {
    return feedforward(
        "Steer",
        drive,
        drive::runSteerCharacterization,
        drive::getSteerFFCharacterizationVelocity,
        STEER_FF_RAMP_VOLTS_PER_S);
  }

  private static Command feedforward(
      String name,
      Drive drive,
      DoubleConsumer apply,
      DoubleSupplier velocity,
      double rampVoltsPerSec) {
    List<Double> velocitySamples = new LinkedList<>();
    List<Double> voltageSamples = new LinkedList<>();
    Timer timer = new Timer();

    return Commands.sequence(
        // Reset data
        Commands.runOnce(
            () -> {
              velocitySamples.clear();
              voltageSamples.clear();
            }),

        // Allow modules to orient
        Commands.run(() -> apply.accept(0.0), drive).withTimeout(FF_START_DELAY_S),

        // Start timer
        Commands.runOnce(timer::restart),

        // Accelerate and gather data
        Commands.run(
                () -> {
                  double voltage = timer.get() * rampVoltsPerSec;
                  apply.accept(voltage);
                  velocitySamples.add(velocity.getAsDouble());
                  voltageSamples.add(voltage);
                },
                drive)

            // When cancelled, calculate and print results
            .finallyDo(
                () -> {
                  int n = velocitySamples.size();
                  double sumX = 0.0;
                  double sumY = 0.0;
                  double sumXY = 0.0;
                  double sumX2 = 0.0;
                  for (int i = 0; i < n; i++) {
                    sumX += velocitySamples.get(i);
                    sumY += voltageSamples.get(i);
                    sumXY += velocitySamples.get(i) * voltageSamples.get(i);
                    sumX2 += velocitySamples.get(i) * velocitySamples.get(i);
                  }
                  double kS = (sumY * sumX2 - sumX * sumXY) / (n * sumX2 - sumX * sumX);
                  double kV = (n * sumXY - sumX * sumY) / (n * sumX2 - sumX * sumX);

                  Logger.recordOutput("Characterization/" + name + "KS", kS);
                  Logger.recordOutput("Characterization/" + name + "KV", kV);
                  System.out.println(
                      "********** " + name + " FF Characterization Results **********");
                  System.out.printf("\tkS: %.5f%n\tkV: %.5f%n", kS, kV);
                }));
  }

  /**
   * Wheel radius: the robot turns slowly in place; the gyro says how far it turned, each wheel says
   * how far it rolled, and the radius is what makes the two agree (the wheels run on a circle of
   * the drive base's radius).
   */
  public static Command wheelRadius(Drive drive) {
    SlewRateLimiter limiter = new SlewRateLimiter(WHEEL_RADIUS_RAMP_RAD_PER_S2);
    double[] start = new double[4];
    double[] gyroDelta = {0.0};
    var lastAngle = new edu.wpi.first.math.geometry.Rotation2d[] {null};

    return Commands.parallel(
        // Drive control sequence
        Commands.sequence(
            // Reset acceleration limiter
            Commands.runOnce(() -> limiter.reset(0.0)),

            // Turn in place, accelerating up to full speed
            Commands.run(
                () -> {
                  double speed = limiter.calculate(WHEEL_RADIUS_MAX_RAD_PER_S);
                  drive.runVelocity(new ChassisSpeeds(0.0, 0.0, speed));
                },
                drive)),

        // Measurement sequence
        Commands.sequence(
            // Wait for modules to fully orient before starting measurement
            Commands.waitSeconds(1.0),

            // Record starting measurement
            Commands.runOnce(
                () -> {
                  System.arraycopy(drive.getWheelRadiusCharacterizationPositions(), 0, start, 0, 4);
                  lastAngle[0] = drive.getRotation();
                  gyroDelta[0] = 0.0;
                }),

            // Update gyro delta
            Commands.run(
                    () -> {
                      var rotation = drive.getRotation();
                      gyroDelta[0] += Math.abs(rotation.minus(lastAngle[0]).getRadians());
                      lastAngle[0] = rotation;
                    })

                // When cancelled, calculate and print results
                .finallyDo(
                    () -> {
                      double[] positions = drive.getWheelRadiusCharacterizationPositions();
                      double wheelDelta = 0.0;
                      for (int i = 0; i < 4; i++) {
                        wheelDelta += Math.abs(positions[i] - start[i]) / 4.0;
                      }
                      double wheelRadius = (gyroDelta[0] * Drive.DRIVE_BASE_RADIUS) / wheelDelta;

                      Logger.recordOutput("Characterization/WheelRadiusMeters", wheelRadius);
                      System.out.println(
                          "********** Wheel Radius Characterization Results **********");
                      System.out.printf(
                          "\tWheel Delta: %.3f radians%n\tGyro Delta: %.3f radians%n"
                              + "\tWheel Radius: %.4f meters, %.3f inches%n",
                          wheelDelta, gyroDelta[0], wheelRadius, Units.metersToInches(wheelRadius));
                    })));
  }
}
