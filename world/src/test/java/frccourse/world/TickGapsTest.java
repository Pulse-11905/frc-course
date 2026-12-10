package frccourse.world;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TickGapsTest {
  @Test
  void keepsOnlyLateTicksAndCountsTheTimeThePhysicsLost() {
    TickGaps g = new TickGaps(20, 10);
    long t = 1_000_000;
    for (int i = 0; i < 100; i++) g.tick(t += 1000, 1_000_000); // on time
    g.tick(t += 19_000, 19_000_000); // late, under the record threshold, under the 20 ms step cap
    g.tick(t += 300_000, 300_000_000); // a 300 ms host stall
    assertEquals(1, g.gaps().size());
    TickGaps.Gap gap = g.gaps().get(0);
    assertEquals(t, gap.endUs());
    assertEquals(300.0, gap.ms(), 1e-9);
    assertEquals(t - 300_000, gap.startUs());
    assertEquals(280.0, g.lostMs(), 1e-9, "one tick integrates at most 20 ms");
  }

  @Test
  void isBounded() {
    TickGaps g = new TickGaps(20, 2);
    for (int i = 0; i < 5; i++) g.tick(i * 100_000L, 50_000_000);
    assertEquals(2, g.gaps().size());
    assertEquals(3, g.dropped());
    assertEquals(150.0, g.lostMs(), 1e-9);
  }
}
