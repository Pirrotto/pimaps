package app.organicmaps.car.util;

/** PiMaps: plain JVM test (no JUnit, no Android) of HostStopGuard and IntentSearchDedup, run by check-java. */
public final class HostStopGuardTest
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
    // dev-41: start() at 37.577, host stop at 37.654.
    check(HostStopGuard.ignore(37_654, 37_577), "stop 77 ms after start ignored");
    check(HostStopGuard.ignore(39_576, 37_577), "stop 1999 ms after ignored");
    check(!HostStopGuard.ignore(39_577, 37_577), "stop 2000 ms after kept");
    check(!HostStopGuard.ignore(100_000, 37_577), "later stop kept (another navigation app)");
    check(!HostStopGuard.ignore(1_000, -1), "no route change yet: kept");
    check(!HostStopGuard.ignore(1_000, 2_000), "clock before the change: kept");

    // Repeated intents with the same query: refresh, never a second screen.
    check(IntentSearchDedup.decide(null, false, "Esselunga") == IntentSearchDedup.Action.PUSH, "first: push");
    check(IntentSearchDedup.decide("Esselunga", true, "esselunga ") == IntentSearchDedup.Action.REFRESH_TOP,
          "same query (case, spaces): refresh");
    check(IntentSearchDedup.decide("Esselunga", true, "Coop") == IntentSearchDedup.Action.REPLACE,
          "other query on top: replace");
    check(IntentSearchDedup.decide(null, true, "Coop") == IntentSearchDedup.Action.REPLACE,
          "intent search below the top: replace");
    check(IntentSearchDedup.decide(null, false, "") == IntentSearchDedup.Action.PUSH, "empty query, none open: push");

    System.out.println(sChecks + " checks, " + sFailures + " failures");
    if (sFailures > 0)
      System.exit(1);
  }
}
