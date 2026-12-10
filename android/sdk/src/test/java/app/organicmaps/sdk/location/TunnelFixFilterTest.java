package app.organicmaps.sdk.location;

/** PiMaps: plain JVM test of the tunnel fix rules (no JUnit, no Android), run by the check-java workflow. */
public final class TunnelFixFilterTest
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
    final float car = 16 / 3.6f;  // the car at 16 km/h in the queue (dev-40)

    // Fused fixes of 52-72 m saying 26-32 m/s: refused.
    check(!TunnelFixFilter.acceptOtherSource(52, true, 26, car), "52 m fix refused");
    check(!TunnelFixFilter.acceptOtherSource(8, true, 30, car), "precise fix but 30 m/s at 16 km/h refused");
    check(TunnelFixFilter.acceptOtherSource(8, true, 5, car), "precise fix at a plausible speed accepted");
    // Without the car's speed only the accuracy counts.
    check(TunnelFixFilter.acceptOtherSource(8, true, 30, -1), "no car speed: precise fix accepted");
    check(!TunnelFixFilter.acceptOtherSource(8, false, 0, car), "car speed known, fix without speed refused");
    // 30% tolerance at higher speed: 100 km/h car, 120 km/h fix ok, 140 km/h not.
    check(TunnelFixFilter.speedCoherent(true, 120 / 3.6f, 100 / 3.6f), "+20% coherent");
    check(!TunnelFixFilter.speedCoherent(true, 140 / 3.6f, 100 / 3.6f), "+40% not coherent");

    // The 17:50:55 fix: 1 m, bearing accuracy 180 degrees, 0.9 m/s: does not end the estimate.
    check(!TunnelFixFilter.closesEstimate(true, 180, true, 0.9f, car), "bAcc 180 does not end the estimate");
    check(!TunnelFixFilter.closesEstimate(false, 0, true, 4, car), "no bearing accuracy does not end it");
    check(TunnelFixFilter.closesEstimate(true, 20, true, 4.5f, car), "good direction and speed end it");

    System.out.println(sChecks + " checks, " + sFailures + " failures");
    if (sFailures > 0)
      System.exit(1);
  }
}
