package app.organicmaps.car.util;

import java.util.Locale;

/**
 * PiMaps (Android Auto): what a NAVIGATE intent with a search does with the search screens already open. dev-41: the
 * Google Assistant sent 4 intents in 9 s and 4 search screens piled up. At most one search screen opened from an
 * intent at a time; the same query refreshes it.
 * Plain Java (no Android): IntentSearchDedupTest runs on the JVM.
 */
public final class IntentSearchDedup
{
  public enum Action
  {
    /** The search screen on top, opened from an intent, has the same query: search again there. */
    REFRESH_TOP,
    /** Another search screen opened from an intent is open: close it, then open the new one. */
    REPLACE,
    /** No search screen from an intent is open: open one. */
    PUSH
  }

  private IntentSearchDedup() {}

  /**
   * @param topIntentQuery the query of the search screen on top if it was opened from an intent, otherwise null
   * @param otherIntentSearchOpen a search screen opened from an intent is open (on top or below)
   * @param query the query of the new intent
   */
  public static Action decide(String topIntentQuery, boolean otherIntentSearchOpen, String query)
  {
    if (topIntentQuery != null && normalize(topIntentQuery).equals(normalize(query)))
      return Action.REFRESH_TOP;
    if (topIntentQuery != null || otherIntentSearchOpen)
      return Action.REPLACE;
    return Action.PUSH;
  }

  static String normalize(String query)
  {
    return query == null ? "" : query.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
  }
}
