package frccourse.grader.run;

import java.lang.reflect.Field;
import java.util.function.IntFunction;

/**
 * The template's {@code frc.robot.CourseHooks}, reached by reflection (the grader is compiled
 * without the student's code). Fields used: {@code loopHook} (Runnable, run first in every
 * robotPeriodic) and {@code motorIOFactory} (IntFunction, stepped mode).
 */
public final class StudentHooks {
  private StudentHooks() {}

  public static final String CLASS = "frc.robot.CourseHooks";

  private static Field field(String name) {
    try {
      Field f = Class.forName(CLASS).getField(name);
      f.setAccessible(true);
      return f;
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(
          CLASS + "." + name + " is missing: the template's CourseHooks must not be edited", e);
    }
  }

  public static void setLoopHook(Runnable r) {
    try {
      field("loopHook").set(null, r);
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }

  public static void setMotorIOFactory(IntFunction<?> f) {
    try {
      field("motorIOFactory").set(null, f);
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }
}
