package app.organicmaps.sdk.location;

/**
 * PiMaps (tunnels): the time one step of the tunnel estimate covers. Plain Java (no Android): TunnelClockTest runs
 * on the JVM.
 * <p>
 * dev-40: after 51 s stopped in a queue before a tunnel, the first step covered all 51 s ("287 m estimated" at
 * 20 km/h) and the arrow jumped ahead, then went back 266 m at the exit. A step never covers more than two ticks, and
 * the first step of an estimate not more than the start gap.
 */
public final class TunnelClock
{
  private TunnelClock() {}

  /**
   * @param nowMs now (elapsed realtime)
   * @param lastNotifyMs when the last position (real or estimated) was given, or when the car was last seen stopped
   * @param firstStep this is the first step of a new estimate
   * @param tickMs the tick of the estimate
   * @param startGapMs the gap without GPS after which an estimate starts
   */
  public static double stepSeconds(long nowMs, long lastNotifyMs, boolean firstStep, long tickMs, long startGapMs)
  {
    double dtMs = nowMs - lastNotifyMs;
    if (dtMs <= 0)
      return 0;
    if (firstStep)
      dtMs = Math.min(dtMs, startGapMs);
    return Math.min(dtMs, 2.0 * tickMs) / 1000.0;
  }
}
