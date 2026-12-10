package frccourse.grader.sim;

import com.ctre.phoenix6.controls.CoastOut;
import com.ctre.phoenix6.controls.ControlRequest;
import com.ctre.phoenix6.controls.DutyCycleOut;
import com.ctre.phoenix6.controls.Follower;
import com.ctre.phoenix6.controls.MotionMagicVoltage;
import com.ctre.phoenix6.controls.NeutralOut;
import com.ctre.phoenix6.controls.PositionVoltage;
import com.ctre.phoenix6.controls.StaticBrake;
import com.ctre.phoenix6.controls.VelocityVoltage;
import com.ctre.phoenix6.controls.VoltageOut;
import com.ctre.phoenix6.signals.MotorAlignmentValue;
import frccourse.world.io.SteppedTalon;

/**
 * Stepped mode: a Phoenix 6 control request, applied to the world's {@link SteppedTalon} the way
 * the Talon would take it (the voltage-based requests the course uses; FOC is not modelled). Used
 * by the Talon bench ({@code run/TalonBench}), which sends the same request objects to a real
 * Phoenix sim device and to the model.
 */
public final class TalonRequests {
  private TalonRequests() {}

  /** Apply {@code r}; false if the model doesn't know the request (nothing is changed). */
  public static boolean apply(SteppedTalon t, ControlRequest r) {
    if (r instanceof VoltageOut v) {
      t.setVoltage(v.Output);
    } else if (r instanceof DutyCycleOut d) {
      t.setDutyCycle(d.Output);
    } else if (r instanceof PositionVoltage p) {
      t.setPosition(p.Position, p.Slot, p.FeedForward, p.Velocity);
    } else if (r instanceof VelocityVoltage v) {
      t.setVelocity(v.Velocity, v.Slot, v.FeedForward, v.Acceleration);
    } else if (r instanceof MotionMagicVoltage m) {
      t.setMotionMagic(m.Position, m.Slot, m.FeedForward);
    } else if (r instanceof Follower f) {
      t.follow(f.LeaderID, f.MotorAlignment == MotorAlignmentValue.Opposed);
    } else if (r instanceof NeutralOut) {
      t.setNeutral();
    } else if (r instanceof CoastOut) {
      t.setCoast();
    } else if (r instanceof StaticBrake) {
      t.setStaticBrake();
    } else {
      return false;
    }
    return true;
  }
}
