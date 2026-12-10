package frccourse.world;

/**
 * A discrete thing that happened in the world, stamped with FPGA time (µs).
 *
 * @param type e.g. {@code collision}, {@code pickup}, {@code shot}, {@code drop}, {@code jam},
 *     {@code fault}
 * @param detail short English text ("arm at 64°, elevator at 0.18 m", "scored high")
 * @param value a number that goes with it (shot: 1 = scored, 0 = missed), NaN if none
 */
public record WorldEvent(long timeUs, String type, String detail, double value) {
  public double timeS() {
    return timeUs / 1e6;
  }
}
