package frc.robot.subsystems.indexer;

import com.ctre.phoenix6.controls.VoltageOut;
import com.ctre.phoenix6.hardware.TalonFX;
import edu.wpi.first.wpilibj2.command.Command;
import edu.wpi.first.wpilibj2.command.SubsystemBase;

/** Planted mistake: run() sets the voltage once and nothing ever sets it back to zero. */
public class Indexer extends SubsystemBase {
  private final TalonFX motor = new TalonFX(IndexerConstants.MOTOR_ID);
  private final VoltageOut request = new VoltageOut(0);

  public Command run() {
    return run(() -> motor.setControl(request.withOutput(IndexerConstants.RUN_VOLTS)))
        .withName("Indexer.run");
  }

  public Command stop() {
    return runOnce(() -> motor.setControl(request.withOutput(0))).withName("Indexer.stop");
  }
}
