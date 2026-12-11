package frccourse.grader.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import frccourse.grader.api.DsScript;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The watched outputs behind DsScript.waitUntilLogged, fed tables shaped like AdvantageKit's LogTable. */
class LoggedOutputsTest {
  /** What LoggedOutputs reads of AdvantageKit's LogTable: getTimestamp() and get(key, default). */
  public static final class Table {
    final long t;
    final Map<String, String> data;

    Table(long t, Map<String, String> data) {
      this.t = t;
      this.data = data;
    }

    public long getTimestamp() {
      return t;
    }

    public String get(String key, String defaultValue) {
      return data.getOrDefault("/" + key, defaultValue);
    }
  }

  @Test
  void aValueCountsOnlyWhenItChangesToItAfterTheStart() {
    LoggedOutputs w = new LoggedOutputs(Set.of("SelfTest/Step"));
    // logged while the command was built: "done" already there at 1.0 s (M1's logged-early wrong)
    // AdvantageKit 27 LogTable timestamps are nanoseconds.
    w.put(new Table(1_000_000_000L, Map.of("/RealOutputs/SelfTest/Step", "done")));
    w.put(new Table(1_020_000_000L, Map.of("/RealOutputs/SelfTest/Step", "done")));
    assertNull(w.firstChange("SelfTest/Step", 2_000_000, "done"::equals), "an old value isn't a new change");
    w.put(new Table(3_000_000_000L, Map.of("/RealOutputs/SelfTest/Step", "home")));
    w.put(new Table(9_000_000_000L, Map.of("/RealOutputs/SelfTest/Step", "done")));
    w.put(new Table(9_020_000_000L, Map.of("/RealOutputs/SelfTest/Step", "done")));
    LoggedOutputs.Change c = w.firstChange("SelfTest/Step", 2_000_000, "done"::equals);
    assertEquals(9_000_000, c.timeUs());
    assertEquals("done", c.value());
    assertNull(w.firstChange("Other/Key", 0, v -> true));
    w.put(new Table(9_040_000_000L, Map.of()));   // not logged this loop: nothing changes
    assertEquals(1_000_000, w.firstChange("SelfTest/Step", 0, "done"::equals).timeUs(), "the first ever, from 0");
    assertEquals(9_000_000, w.firstChange("SelfTest/Step", 1_000_001, "done"::equals).timeUs());
  }

  @Test
  void withoutAdvantageKitTheWaitsRunToTheirTimeout() {
    // the grader's own test classpath has no AdvantageKit: install reports it and never throws
    assertFalse(LoggedOutputs.install(Set.of("SelfTest/Step")).attached());
  }

  @Test
  void theScriptListsTheKeysItWaitsOn() {
    DsScript ds = new DsScript().enable().deadline(40).waitUntilLogged("done", "SelfTest/Step", "done"::equals, 1, 40)
        .waitS(1.5);
    assertEquals(Set.of("SelfTest/Step"), ds.loggedKeys());
    assertEquals(new DsScript.Deadline(40), ds.steps().get(1));
  }
}
