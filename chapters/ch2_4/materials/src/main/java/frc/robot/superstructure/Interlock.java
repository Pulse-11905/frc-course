package frc.robot.superstructure;

import java.util.Optional;

/**
 * Decides whether a <b>direct</b> mechanism command (one of {@code MechanismBindings}' buttons, or
 * the arm's auto-stow) may start now. Given by the course (chapter 2.4): don't edit it; your
 * superstructure implements it, and {@code RobotContainer} hands it to {@code
 * MechanismBindings.setInterlock(...)}.
 *
 * <p>Each check gets the position the command would move to and answers {@link Optional#empty()} to
 * let it run, or the reason it may not. {@code MechanismBindings} logs every refusal: {@code
 * Superstructure/Refusals} (a count) and {@code Superstructure/RefusedReason} (your reason).
 */
public interface Interlock {
  /** May the arm start moving to {@code targetDegrees} now? Empty = yes; otherwise why not. */
  Optional<String> checkArm(double targetDegrees);

  /** May the elevator start moving to {@code targetMeters} now? Empty = yes; otherwise why not. */
  Optional<String> checkElevator(double targetMeters);

  /** No interlock: every direct command runs (what the robot does until you write one). */
  Interlock NONE =
      new Interlock() {
        @Override
        public Optional<String> checkArm(double targetDegrees) {
          return Optional.empty();
        }

        @Override
        public Optional<String> checkElevator(double targetMeters) {
          return Optional.empty();
        }
      };
}
