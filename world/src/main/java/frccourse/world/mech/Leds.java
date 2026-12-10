package frccourse.world.mech;

/**
 * The CANdle's LED colour as the world knows it. Phoenix's CANdle sim doesn't expose the LED
 * colours, so the robot side reports them: the given LED code (or CourseHooks) calls {@link
 * #report(int, int, int)} whenever it sets the strip. Checks read {@link #rgb()}.
 */
public final class Leds {
  private volatile int rgb;
  private volatile long changes;

  public void report(int r, int g, int b) {
    int v = ((r & 0xff) << 16) | ((g & 0xff) << 8) | (b & 0xff);
    if (v != rgb) changes++;
    rgb = v;
  }

  /** 0xRRGGBB. */
  public int rgb() {
    return rgb;
  }

  public long changes() {
    return changes;
  }
}
