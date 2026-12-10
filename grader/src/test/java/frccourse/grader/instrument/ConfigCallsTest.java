package frccourse.grader.instrument;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ConfigCallsTest {
  @Test
  void recordsTheOutermostCallOfTheRobotsThreadsOnly() throws Exception {
    int before = ConfigCalls.windows().size();
    Thread robot = new Thread(() -> {
      ConfigCalls.enter();
      ConfigCalls.enter(); // an overload delegating: one window
      ConfigCalls.exit();
      ConfigCalls.exit();
    }, "robot main");
    robot.start();
    robot.join();
    Thread world = new Thread(() -> {
      ConfigCalls.enter();
      ConfigCalls.exit();
    }, "course-world-poll");
    world.start();
    world.join();
    var w = ConfigCalls.windows();
    assertEquals(before + 1, w.size());
    assertTrue(w.get(w.size() - 1)[1] >= w.get(w.size() - 1)[0]);
    assertTrue(ConfigCalls.harness("main"));
  }
}
