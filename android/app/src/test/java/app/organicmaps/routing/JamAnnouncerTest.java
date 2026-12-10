package app.organicmaps.routing;

/**
 * PiMaps: plain JVM test of the traffic jam announcements (no JUnit, no Android), run by the check-java workflow:
 * javac JamAnnouncer.java JamAnnouncerTest.java; java app.organicmaps.routing.JamAnnouncerTest
 */
public final class JamAnnouncerTest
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

  /** Segments [from, to) of 250 m each, the first one |firstM| long (the car is partway through it). */
  private static long[] keys(int from, int to)
  {
    final long[] k = new long[to - from];
    for (int i = from; i < to; ++i)
      k[i - from] = 1000L + i;
    return k;
  }

  private static double[] lengths(int count, double firstM)
  {
    final double[] l = new double[count];
    for (int i = 0; i < count; ++i)
      l[i] = i == 0 ? firstM : 250;
    return l;
  }

  /** One location update: announces when the rules say so; returns whether it did. */
  private static boolean tick(JamAnnouncer a, long[] keys, double[] lengths, long current, double delaySec)
  {
    if (!a.shouldAnnounce(keys, lengths, current, delaySec))
      return false;
    a.announced(keys, lengths, delaySec);
    return true;
  }

  public static void main(String[] args)
  {
    // 1) A 5 km jam (segments 0..19) driven through for 5 minutes, a location every 10 s: one announcement. Before
    //    it the car is on segment -4 (key 996); inside it the jam ahead starts at the car's segment.
    {
      final JamAnnouncer a = new JamAnnouncer();
      int announcements = 0;
      if (tick(a, keys(0, 20), lengths(20, 250), 996, 600))
        ++announcements;
      for (int t = 1; t <= 30; ++t)
      {
        final int seg = Math.min(19, t * 20 / 30);  // through the jam in 5 minutes
        if (tick(a, keys(seg, 20), lengths(20 - seg, 120), 1000L + seg, 600))
          ++announcements;
      }
      check(announcements == 1, "long jam driven for 5 min: one announcement (" + announcements + ")");
    }

    // 2) The same jam after a re-plan (other distances, same segments), car still before it: nothing.
    {
      final JamAnnouncer a = new JamAnnouncer();
      check(tick(a, keys(0, 20), lengths(20, 250), 996, 600), "first announcement");
      check(!tick(a, keys(0, 20), lengths(20, 250), 995, 600), "same segments after a re-plan: no announcement");
      // A slightly different cut of the same jam (shares well over 30%): still the same.
      check(!tick(a, keys(5, 25), lengths(20, 250), 995, 650), "same jam, other cut: no announcement");
      // 3) Its delay grew by 6 minutes: announced again (and then not again at that delay).
      check(tick(a, keys(0, 20), lengths(20, 250), 995, 600 + 360), "delay +6 min: announced again");
      check(!tick(a, keys(0, 20), lengths(20, 250), 995, 600 + 400), "and not once more right after");
      // 4) A different jam farther on: announced.
      check(tick(a, keys(100, 110), lengths(10, 250), 995, 300), "another jam farther on: announced");
      // A new trip: everything may be announced again.
      a.reset();
      check(tick(a, keys(0, 20), lengths(20, 250), 996, 600), "new trip: announced");
    }

    System.out.println(sChecks + " checks, " + sFailures + " failures");
    if (sFailures > 0)
      System.exit(1);
  }
}
