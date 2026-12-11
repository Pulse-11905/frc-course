package frccourse.grader.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import frccourse.grader.run.TimeWarp.Clocks;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TimeWarpTest {
  @Test
  void rateIsOneToEight() {
    assertEquals(1, TimeWarp.parseRate(null));
    assertEquals(1, TimeWarp.parseRate(""));
    assertEquals(4, TimeWarp.parseRate("4"));
    assertEquals(2.5, TimeWarp.parseRate("x2.5"));
    assertThrows(IllegalArgumentException.class, () -> TimeWarp.parseRate("0.5"));
    assertThrows(IllegalArgumentException.class, () -> TimeWarp.parseRate("16"));
  }

  @Test
  void realTimeOffLinuxOrWithoutTheLibraries(@org.junit.jupiter.api.io.TempDir Path course) throws Exception {
    assumeTrue(java.io.File.separatorChar == '/', "LD_PRELOAD lists are Linux paths");
    assertFalse(TimeWarp.setup(1, course, Map.of(), "Linux").applied());
    TimeWarp.Setup win = TimeWarp.setup(4, course, Map.of(), "Windows 11");
    assertFalse(win.applied());
    assertTrue(win.reason().contains("Linux-only"));
    TimeWarp.Setup missing = TimeWarp.setup(4, course, Map.of(TimeWarp.PRELOAD_ENV, course.resolve("nope.so").toString()), "Linux");
    assertFalse(missing.applied());
    assertEquals(1.0, missing.json().get("rate"));
    // one library: a Windows test machine's paths have a colon of their own
    Path a = Files.createFile(course.resolve("a.so"));
    TimeWarp.Setup ok = TimeWarp.setup(4, course, Map.of(TimeWarp.PRELOAD_ENV, a.toString()), "Linux");
    assertTrue(ok.applied());
    assertEquals(4.0, ok.json().get("rate"));
  }

  @Test
  void environmentDilatesAndNeverKeepsMonotonicReal(@org.junit.jupiter.api.io.TempDir Path course) throws Exception {
    assumeTrue(java.io.File.separatorChar == '/', "LD_PRELOAD lists are Linux paths");
    Path a = Files.createFile(course.resolve("a.so"));
    Map<String, String> env = new HashMap<>(Map.of("FAKETIME_DONT_FAKE_MONOTONIC", "1", "PATH", "/bin"));
    TimeWarp.apply(env, TimeWarp.setup(2, course, Map.of(TimeWarp.PRELOAD_ENV, a.toString()), "Linux"));
    assertEquals("+0 x2", env.get("FAKETIME"));
    assertEquals("1", env.get("FAKETIME_NO_CACHE"));
    assertEquals(a.toString(), env.get("LD_PRELOAD"));
    assertNull(env.get("FAKETIME_DONT_FAKE_MONOTONIC"));
    assertEquals("/bin", env.get("PATH"));
    Map<String, String> real = new HashMap<>();
    TimeWarp.apply(real, TimeWarp.setup(1, course, Map.of(), "Linux"));
    assertTrue(real.isEmpty());
  }

  static List<Long> notifier(int n, double periodMs) {
    List<Long> s = new ArrayList<>();
    for (int i = 0; i < n; i++) s.add(1_000_000L + Math.round(i * periodMs * 1000));
    return s;
  }

  @Test
  void probePassesAHealthyNotifierAndSleep() {
    assertTrue(TimeWarp.judgeProbe(notifier(20, 20), 0.401, 401, 400, 4).isEmpty());
    // a host stall stretched the sleep a little; the notifier caught up
    assertTrue(TimeWarp.judgeProbe(notifier(26, 20), 0.52, 520, 400, 2).isEmpty());
  }

  @Test
  void probeCatchesTheBrokenModes() {
    // no shim: the HAL notifier's deadline is lost, it never fires
    assertFalse(TimeWarp.judgeProbe(List.of(), 0.4, 400, 400, 4).isEmpty());
    // shim and libfaketime on different rates: the notifier runs at a multiple of its period
    assertFalse(TimeWarp.judgeProbe(notifier(5, 80), 0.4, 400, 400, 4).isEmpty());
    assertFalse(TimeWarp.judgeProbe(notifier(80, 5), 0.4, 400, 400, 4).isEmpty());
    // waits not dilated: a 400 ms sleep takes 400 real ms = 1600 ms by the x4 clock
    assertFalse(TimeWarp.judgeProbe(notifier(80, 20), 1.6, 1600, 400, 4).isEmpty());
    assertFalse(TimeWarp.judgeProbe(notifier(40, 20), 0.8, 800, 400, 2).isEmpty());
  }

  @Test
  void everyClockMustKeepTheJvmsRate() {
    Clocks a = new Clocks(0, 1_000_000, 5_000_000, 10.0);
    Clocks ok = new Clocks(4_000_000_000L, 1_004_000, 9_000_000, 14.0);
    assertTrue(TimeWarp.judgeClocks(a, ok).isEmpty());
    // Phoenix on a real (undilated) clock at x4
    Clocks phoenixReal = new Clocks(4_000_000_000L, 1_004_000, 9_000_000, 11.0);
    List<String> p = TimeWarp.judgeClocks(a, phoenixReal);
    assertEquals(1, p.size());
    assertTrue(p.get(0).contains("Phoenix"));
    Clocks wallReal = new Clocks(4_000_000_000L, 1_001_000, 9_000_000, 14.0);
    assertTrue(TimeWarp.judgeClocks(a, wallReal).get(0).contains("currentTimeMillis"));
    // too short to judge
    assertTrue(TimeWarp.judgeClocks(a, new Clocks(100_000_000L, 1_000_000, 5_000_000, 10.0)).isEmpty());
  }

  @Test
  void realRateMustBeAboutTheRateAsked() {
    assertTrue(TimeWarp.judgeRealRate(4, 20.0, 5.3).isEmpty());
    assertFalse(TimeWarp.judgeRealRate(4, 20.0, 20.1).isEmpty(), "the preload never took");
    assertFalse(TimeWarp.judgeRealRate(2, 20.0, 5.0).isEmpty(), "clocks ran away");
    assertTrue(TimeWarp.judgeRealRate(4, 2.0, 0.5).isEmpty(), "too short to judge");
  }
}
