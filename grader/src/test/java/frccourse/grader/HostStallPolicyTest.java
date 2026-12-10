package frccourse.grader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import frccourse.grader.ChapterYaml.Check;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** GradeMain's host-stall rule on run.json as ScenarioMain writes it (the JVM launching is not exercised). */
class HostStallPolicyTest {
  static final ObjectMapper JSON = new ObjectMapper();

  static Check check(String id) {
    return new Check(id, 2, "realtime", "move", "t", "deg", "<=", 1.0, null, true, List.of());
  }

  static GradeMain.Run run(String json) throws Exception {
    return new GradeMain.Run("move", 1, Path.of("."), JSON.readTree(json), null);
  }

  static String stall(boolean on, double worst) {
    return "{\"hostStall\": " + on + ", \"worstGapMs\": " + worst + ", \"gapsOver\": " + (on ? 1 : 0)
        + ", \"loopWorstGapMs\": " + (worst + 20) + ", \"loopGapsOver\": 0, \"stalls\": []}";
  }

  @Test
  void aCheckUsesItsFirstRunTheMachineDidntPauseIn() throws Exception {
    // the pause hit check a's window only: b keeps the first run's value
    var r1 = run("{\"mode\": \"realtime\", \"error\": null, \"checks\": {"
        + "\"a\": {\"value\": 3.0, \"hostStall\": " + stall(true, 312) + "},"
        + "\"b\": {\"value\": 0.2, \"hostStall\": " + stall(false, 4) + "}}, \"hostStall\": " + stall(true, 312) + "}");
    var r2 = run("{\"mode\": \"realtime\", \"error\": null, \"checks\": {"
        + "\"a\": {\"value\": 0.3, \"hostStall\": " + stall(false, 3) + "},"
        + "\"b\": {\"value\": 0.21, \"hostStall\": " + stall(false, 3) + "}}, \"hostStall\": " + stall(false, 3) + "}");
    assertTrue(r1.realtime());
    assertTrue(r1.stalled("a"));
    assertFalse(r1.stalled("b"));
    assertSame(r2, GradeMain.cleanRun(check("a"), List.of(r1, r2)));
    assertSame(r1, GradeMain.cleanRun(check("b"), List.of(r1, r2)));
    assertNull(GradeMain.cleanRun(check("a"), List.of(r1, r1, r1)), "every attempt paused");

    GradeMain.Stall s = GradeMain.Stall.of(check("a"), List.of(r1, r2));
    assertEquals(1, s.discardedRuns());
    assertEquals(312, s.worstGapMs(), 1e-9);
    assertEquals(1, s.gapsOver());
    assertEquals(332, s.loopWorstGapMs(), 1e-9);
    assertEquals(0, GradeMain.Stall.of(check("b"), List.of(r1, r2)).discardedRuns());
    assertEquals(2, GradeMain.Stall.plus(s, s).discardedRuns());
  }

  @Test
  void aTalonThatDidntFollowItsCommandCountsAsAStallToo() throws Exception {
    var r = run("{\"mode\": \"realtime\", \"error\": null, \"checks\": {\"a\": {\"value\": 1.0, \"hostStall\":"
        + " {\"hostStall\": true, \"worstGapMs\": 3.0, \"gapsOver\": 0, \"loopWorstGapMs\": 0.0, \"loopGapsOver\": 0,"
        + " \"phoenixWorstGapMs\": 240.0, \"phoenixGapsOver\": 1, \"stalls\": []}}}}");
    assertTrue(r.stalled("a"));
    GradeMain.Stall s = GradeMain.Stall.of(check("a"), List.of(r));
    assertEquals(1, s.discardedRuns());
    assertEquals(1, s.gapsOver());
    assertEquals(240.0, s.phoenixWorstGapMs(), 1e-9);
  }

  @Test
  void aStarvedRunIsDiscardedForEveryCheck() throws Exception {
    var starved = run("{\"mode\": \"realtime\", \"error\": null, \"starved\": true, \"loopPeriod\":"
        + " {\"medianMs\": 92.0, \"p95Ms\": 130.0, \"slowShare\": 0.6}, \"checks\": {\"a\": {\"value\": 1.0,"
        + " \"hostStall\": " + stall(false, 0) + "}}, \"hostStall\": " + stall(false, 0) + "}");
    assertTrue(starved.stalled("a"));
    GradeMain.Stall s = GradeMain.Stall.of(check("a"), List.of(starved));
    assertEquals(1, s.discardedRuns());
    assertEquals(1, s.starvedRuns());
    assertTrue(GradeMain.stallMessage(starved).contains("too slow"));
    assertTrue(GradeMain.stallMessage(starved).contains("median 92.0 ms, 60% over 60 ms"));
  }

  @Test
  void aCrashWhileTheMachinePausedIsDiscardedToo() throws Exception {
    var crashed = run("{\"mode\": \"realtime\", \"error\": \"timed out after 90 s\", \"checks\": null,"
        + " \"hostStall\": " + stall(true, 2400) + "}");
    assertTrue(crashed.stalled("a"));
    var crashedNoPause = run("{\"mode\": \"realtime\", \"error\": \"boom\", \"hostStall\": " + stall(false, 2) + "}");
    assertFalse(crashedNoPause.stalled("a"));
    assertSame(crashedNoPause, GradeMain.cleanRun(check("a"), List.of(crashedNoPause)), "a real crash stays an error");
  }

  @Test
  void steppedRunsHaveNoStallData() throws Exception {
    var stepped = run("{\"mode\": \"stepped\", \"error\": null, \"checks\": {\"a\": {\"value\": 1.0}}}");
    assertFalse(stepped.realtime());
    assertFalse(stepped.stalled("a"));
    assertNull(GradeMain.Stall.of(check("a"), List.of(stepped)));
    var launchFailed = new GradeMain.Run("move", 1, Path.of("."), null, "couldn't run");
    assertFalse(launchFailed.stalled("a"));
  }

  @Test
  void stallJsonCarriesTheThreshold() {
    var j = new GradeMain.Stall(2, 312.04, 3, 340.0, 0).json();
    assertEquals(2, j.get("discardedRuns"));
    assertEquals(312.0, j.get("worstGapMs"));
    assertEquals(60.0, j.get("thresholdMs"));
    assertEquals(0.0, j.get("phoenixWorstGapMs"));
  }

  static GradeMain grader(String... kv) throws Exception {
    java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
    m.put("course", Path.of("..").toAbsolutePath().normalize().toString());
    m.put("out", "build/tmp/rerun-test");
    for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
    return new GradeMain(m);
  }

  @Test
  void theRerunAndFailFastSwitchesAreOffForStudents() throws Exception {
    // a student's grade passes none of them: every real-time ✗ is rerun, nothing stops early
    GradeMain student = grader();
    assertTrue(student.rerunAllowed(check("1.2.2-hold")));
    assertFalse(student.failFast());
    // a prove's start state: no rerun at all, stop at the first ✗
    GradeMain start = grader("rerun", "false", "failFast", "true");
    assertFalse(start.rerunAllowed(check("1.2.2-hold")));
    assertTrue(start.failFast());
    // a prove's wrong solution: only the ✗ its WRONG.yml names go unconfirmed
    GradeMain wrong = grader("noRerun", "1.2.2-hold,1.2.3-move");
    assertFalse(wrong.rerunAllowed(check("1.2.2-hold")));
    assertFalse(wrong.rerunAllowed(check("1.2.3-move")));
    assertTrue(wrong.rerunAllowed(check("1.2.4-track")));
    assertTrue(GradeMain.bad("fail") && GradeMain.bad("error") && !GradeMain.bad("unsure") && !GradeMain.bad("skip"));
  }
}
