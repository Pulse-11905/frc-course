package frc.robot.commands;

import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.Commands;
import frc.robot.subsystems.drive.Drive;
import frc.robot.subsystems.shooter.ShotConstants;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.littletonrobotics.junction.Logger;

/**
 * The shot sweep (chapter 4.3). Given by the course: don't edit it. From where the robot stands,
 * shoots {@link ShotConstants#SWEEP_SHOTS} balls at rising RPMs, intaking a new ball before each.
 * Before each shot it logs {@code ShotSweep/Rpm} and {@code ShotSweep/DistanceM} (from the robot's
 * pose estimate); the world logs each shot's result ({@code shot} events in the run's {@code
 * run.json}, and {@code World/GamePiece/Scored}).
 */
public final class ShotSweep {
  private ShotSweep() {}

  /**
   * @param drive the drive, for the pose estimate
   * @param intake makes a new intake command (your {@code Scoring} intake), one per ball
   * @param hasBall true when there's a ball in the robot (your game-piece tracker)
   * @param highShot your high shot (chapter 4.3)
   */
  public static Command create(
      Drive drive, Supplier<Command> intake, BooleanSupplier hasBall, HighShot highShot) {
    Command[] steps = new Command[ShotConstants.SWEEP_SHOTS];
    for (int i = 0; i < steps.length; i++) {
      double rpm = ShotConstants.SWEEP_START_RPM + i * ShotConstants.SWEEP_STEP_RPM;
      steps[i] =
          Commands.sequence(
              intake.get().onlyIf(() -> !hasBall.getAsBoolean()),
              Commands.runOnce(
                  () -> {
                    Logger.recordOutput("ShotSweep/Rpm", rpm);
                    Logger.recordOutput(
                        "ShotSweep/DistanceM",
                        drive.getPose().getTranslation().getDistance(ShotConstants.GOAL));
                  }),
              highShot.at(rpm),
              Commands.waitSeconds(0.3));
    }
    return Commands.sequence(steps).withName("ShotSweep");
  }
}
