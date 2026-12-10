package frc.robot.subsystems.indexer;

import com.ctre.phoenix6.CANBus;
import com.ctre.phoenix6.controls.VoltageOut;
import com.ctre.phoenix6.hardware.TalonFX;
import org.wpilib.command2.Command;
import org.wpilib.command2.SubsystemBase;

/** The indexer: one roller that moves a ball from the intake to the shooter. */
public class Indexer extends SubsystemBase {
  private final TalonFX motor = new TalonFX(IndexerConstants.MOTOR_ID, new CANBus());
  // EnableFOC defaults to true, a Phoenix Pro feature: the core course drives without it
  private final VoltageOut request = new VoltageOut(0).withEnableFOC(false);

  /** Runs the roller towards the shooter while scheduled, and stops it when it ends. */
  public Command run() {
    return startEnd(
            () -> motor.setControl(request.withOutput(IndexerConstants.RUN_VOLTS)),
            () -> motor.setControl(request.withOutput(0)))
        .withName("Indexer.run");
  }

  /** Stops the roller. */
  public Command stop() {
    return runOnce(() -> motor.setControl(request.withOutput(0))).withName("Indexer.stop");
  }
}
