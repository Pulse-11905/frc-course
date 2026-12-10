package frccourse.grader.api;

/**
 * Where the robot's auto chooser lives in NetworkTables, for scenarios that pick an autonomous
 * routine the way a dashboard does. The template's chooser is {@code new
 * LoggedNetworkChooser<>("Auto Choices")}: AdvantageKit 27 publishes it at {@code /Auto Choices/}
 * (2026's {@code LoggedDashboardChooser} used {@code /SmartDashboard/Auto Choices/}), with the
 * offered names at {@code options}, the dashboard's pick written to {@code selected/tune}, and the
 * robot's current choice at {@code selected/value}.
 */
public final class AutoChooser {
  private AutoChooser() {}

  public static final String ROOT = "/Auto Choices/";

  /** The names the robot offers (string array, published by the robot). */
  public static final String OPTIONS = ROOT + "options";

  /** Where a dashboard writes its pick (string). */
  public static final String SELECT = ROOT + "selected/tune";

  /** The option the robot has active (string, published by the robot). */
  public static final String ACTIVE = ROOT + "selected/value";
}
