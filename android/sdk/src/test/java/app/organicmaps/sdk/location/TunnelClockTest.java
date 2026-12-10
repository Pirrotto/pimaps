package app.organicmaps.sdk.location;

/**
 * PiMaps: plain JVM test of the tunnel step time (no JUnit, no Android), run by the check-java workflow.
 */
public final class TunnelClockTest
{
  private static int sFailures;
  private static int sChecks;

  private static void check(boolean ok, String what)
  {
    ++sChecks;
    if (!ok)
    {
      ++sFailures;
      System.out.println("FAIL: " + what);
    }
  }

  public static void main(String[] args)
  {
    final long tick = 1000;
    final long startGap = 2000;
    final double speed = 20 / 3.6;  // 20 km/h

    // 50 s stopped (the clock was not restarted, as before the fix), then 20 km/h: the first step stays small.
    final double first = TunnelClock.stepSeconds(50_000, 0, true, tick, startGap) * speed;
    check(first <= 12, "50 s stopped, then 20 km/h: first step " + first + " m <= 12 m");
    // Same during an estimate (not the first step): capped at two ticks.
    final double later = TunnelClock.stepSeconds(50_000, 0, false, tick, startGap) * speed;
    check(later <= 12, "long gap during an estimate: step " + later + " m <= 12 m");
    // A normal tick: one second.
    check(Math.abs(TunnelClock.stepSeconds(11_000, 10_000, false, tick, startGap) - 1.0) < 1e-9, "1 s tick");
    // Clock not moving: no step.
    check(TunnelClock.stepSeconds(10_000, 10_000, false, tick, startGap) == 0, "no time, no step");

    System.out.println(sChecks + " checks, " + sFailures + " failures");
    if (sFailures > 0)
      System.exit(1);
  }
}
