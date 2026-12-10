package app.organicmaps.routing;

import app.organicmaps.routing.PiMapsChimeRules.Event;

/**
 * PiMaps: plain JVM test of the route-change sound rules (no JUnit, no Android), run by the check-java workflow:
 * javac PiMapsChimeRules.java PiMapsChimeRulesTest.java; java app.organicmaps.routing.PiMapsChimeRulesTest
 */
public final class PiMapsChimeRulesTest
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
    final long t = 1_000_000;

    // Setting off: nothing.
    check(!new PiMapsChimeRules().shouldPlay(false, true, Event.FASTER_ROUTE, 1, 0, false, t), "setting off");

    // Voice off: it plays (and with the voice on too).
    check(new PiMapsChimeRules().shouldPlay(true, false, Event.FASTER_ROUTE, 1, 0, false, t), "voice off plays");
    check(new PiMapsChimeRules().shouldPlay(true, true, Event.FASTER_ROUTE, 1, 0, false, t), "voice on plays");

    // Only the three questions.
    check(new PiMapsChimeRules().shouldPlay(true, true, Event.CLOSURE_UNCERTAIN, 7, 1000, false, t), "uncertain");
    check(new PiMapsChimeRules().shouldPlay(true, true, Event.CLOSURE_CONFIRMED, 7, 1000, false, t), "confirmed");
    check(!new PiMapsChimeRules().shouldPlay(true, true, Event.OTHER, 7, 0, false, t), "other events never");

    // A closure farther than 3 km: not yet.
    check(!new PiMapsChimeRules().shouldPlay(true, true, Event.CLOSURE_UNCERTAIN, 7, 3500, false, t), "far closure");
    check(new PiMapsChimeRules().shouldPlay(true, true, Event.CLOSURE_UNCERTAIN, 7, 3000, false, t), "3 km closure");
    // The distance does not matter for the faster route.
    check(new PiMapsChimeRules().shouldPlay(true, true, Event.FASTER_ROUTE, 1, 9000, false, t), "faster route far");

    // Already answered on the other screen: no sound.
    check(!new PiMapsChimeRules().shouldPlay(true, true, Event.CLOSURE_UNCERTAIN, 7, 1000, true, t), "answered");

    // One sound per question, never repeated.
    PiMapsChimeRules r = new PiMapsChimeRules();
    r.played(Event.FASTER_ROUTE, 1, t);
    check(!r.shouldPlay(true, true, Event.FASTER_ROUTE, 1, 0, false, t + 120_000), "same question again");

    // At most one every 60 s in total (faster route and closures together).
    r = new PiMapsChimeRules();
    r.played(Event.FASTER_ROUTE, 1, t);
    check(!r.shouldPlay(true, true, Event.CLOSURE_UNCERTAIN, 7, 1000, false, t + 30_000), "within 60 s");
    check(r.shouldPlay(true, true, Event.CLOSURE_UNCERTAIN, 7, 1000, false, t + 60_000), "after 60 s");
    check(r.shouldPlay(true, true, Event.FASTER_ROUTE, 2, 0, false, t + 61_000), "new question after 60 s");

    // The same closure twice in a trip: one sound only.
    r = new PiMapsChimeRules();
    int sounds = 0;
    for (int i = 0; i < 2; ++i)
    {
      final long now = t + i * 300_000L;
      if (r.shouldPlay(true, false, Event.CLOSURE_UNCERTAIN, 42, 1500, false, now))
      {
        r.played(Event.CLOSURE_UNCERTAIN, 42, now);
        ++sounds;
      }
    }
    check(sounds == 1, "same closure twice: one sound (" + sounds + ")");
    // A new trip: it may play again.
    r.resetTrip();
    check(r.shouldPlay(true, true, Event.CLOSURE_UNCERTAIN, 42, 1500, false, t + 700_000), "new trip");

    System.out.println(sChecks + " checks, " + sFailures + " failures");
    if (sFailures > 0)
      System.exit(1);
  }
}
