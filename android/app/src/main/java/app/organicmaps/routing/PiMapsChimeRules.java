package app.organicmaps.routing;

import java.util.HashSet;
import java.util.Set;

/**
 * PiMaps: when the route-change sound may play. Plain Java (no Android), so every rule has a JVM test
 * (PiMapsChimeRulesTest). The player (PiMapsChime) asks {@link #shouldPlay} right before playing and calls
 * {@link #played} after.
 * <ul>
 *   <li>Only with the setting on, and only for the faster-route question and the two closure questions.</li>
 *   <li>Independent of the voice: it plays with the voice on or off.</li>
 *   <li>One sound per question; at most one every {@link #MIN_INTERVAL_MS} in total.</li>
 *   <li>The same closure question (same id) plays once per trip, even if it comes back.</li>
 *   <li>Not when the question was already answered (on the other screen) before the sound.</li>
 *   <li>Not for a closure farther than {@link #CLOSURE_MAX_M}.</li>
 * </ul>
 */
public final class PiMapsChimeRules
{
  public enum Event
  {
    FASTER_ROUTE,
    CLOSURE_UNCERTAIN,
    CLOSURE_CONFIRMED,
    /** Anything else (arrival, queue, incidents, speed limits): never a sound. */
    OTHER
  }

  public static final long MIN_INTERVAL_MS = 60_000;
  public static final double CLOSURE_MAX_M = 3000;

  private long mLastPlayedMs = Long.MIN_VALUE;
  private final Set<String> mPlayed = new HashSet<>();

  /**
   * @param enabled the setting "Sound for route changes"
   * @param voiceOn whether voice instructions are on: on purpose without effect (the sound is for both)
   * @param event what is asked
   * @param questionId the question's id (closure id, or the faster-route offer id)
   * @param distanceM how far ahead the closure starts (ignored for the faster route)
   * @param answered the question was already answered or closed
   * @param nowMs a monotonic clock in ms
   */
  public boolean shouldPlay(boolean enabled, boolean voiceOn, Event event, long questionId, double distanceM,
                            boolean answered, long nowMs)
  {
    if (!enabled || event == Event.OTHER || answered)
      return false;
    if (event != Event.FASTER_ROUTE && distanceM > CLOSURE_MAX_M)
      return false;
    if (mPlayed.contains(key(event, questionId)))
      return false;
    return mLastPlayedMs == Long.MIN_VALUE || nowMs - mLastPlayedMs >= MIN_INTERVAL_MS;
  }

  public void played(Event event, long questionId, long nowMs)
  {
    mLastPlayedMs = nowMs;
    mPlayed.add(key(event, questionId));
  }

  /** A new trip: every question may play again (the 60 s gap still counts). */
  public void resetTrip()
  {
    mPlayed.clear();
  }

  private static String key(Event event, long questionId)
  {
    return event.name() + ':' + questionId;
  }
}
