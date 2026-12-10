package app.organicmaps.routing;

import android.content.Context;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.util.log.Logger;

/**
 * PiMaps: spoken warning for a traffic jam ahead on the route, e.g. "Traffic jam in 2 kilometres, about 5 minutes
 * of delay". Each jam is announced once per trip, recognised by its road segments (JamAnnouncer), also inside a
 * long jam and after a re-plan; again only if its delay grew by 5 min. Called on every location update during
 * navigation; reset() when navigation ends.
 */
final class TrafficAlerts
{
  private static final String TAG = TrafficAlerts.class.getSimpleName();

  /** Announce jams starting within this distance. */
  private static final double ANNOUNCE_DISTANCE_M = 4000;
  /** Ignore jams costing less than this. */
  private static final double MIN_DELAY_SEC = 120;
  /** At least this between two announcements (dev-40: 60 s let one queue be announced twice in a row). */
  private static final long MIN_INTERVAL_MS = 180_000;

  private static final JamAnnouncer sAnnouncer = new JamAnnouncer();
  private static long sLastAnnounceMs = -MIN_INTERVAL_MS;
  private static String sLastMatchLog;

  private TrafficAlerts() {}

  /** A trip ended: the jams of the next one are all new (re-plans do not reset). */
  static void reset()
  {
    sAnnouncer.reset();
    sLastAnnounceMs = -MIN_INTERVAL_MS;
    sLastMatchLog = null;
  }

  static void onLocationUpdated(@NonNull Context context)
  {
    final double[] jam = Framework.nativeGetNextTrafficJam(ANNOUNCE_DISTANCE_M);
    if (jam == null || jam.length < 3)
      return;
    final double distanceM = jam[0];
    final double delaySec = jam[1];
    if (distanceM > ANNOUNCE_DISTANCE_M || delaySec < MIN_DELAY_SEC)
      return;
    final long now = SystemClock.elapsedRealtime();
    if (now - sLastAnnounceMs < MIN_INTERVAL_MS)
      return;
    // PiMaps: the jam as road segments, so the same jam is not announced again (see JamAnnouncer).
    final long[] raw = Framework.nativeGetNextTrafficJamSegments(ANNOUNCE_DISTANCE_M);
    if (raw == null || raw.length < 4)
      return;
    final long current = raw[0];
    final int count = (int) raw[1];
    if (count <= 0 || raw.length < 2 + 2 * count)
      return;
    final long[] keys = new long[count];
    final double[] lengths = new double[count];
    for (int i = 0; i < count; ++i)
    {
      keys[i] = raw[2 + 2 * i];
      lengths[i] = raw[3 + 2 * i] / 100.0;
    }
    // The road after the jam's end: a jam announced there is the same queue grown towards the car.
    final int afterCount = (raw.length - 2 - 2 * count) / 2;
    final long[] afterKeys = new long[afterCount];
    final double[] afterGaps = new double[afterCount];
    for (int i = 0; i < afterCount; ++i)
    {
      afterKeys[i] = raw[2 + 2 * count + 2 * i];
      afterGaps[i] = raw[3 + 2 * count + 2 * i] / 100.0;
    }
    final boolean announce = sAnnouncer.shouldAnnounce(keys, lengths, afterKeys, afterGaps, current, delaySec);
    final JamAnnouncer.Match match = sAnnouncer.lastMatch();
    if (match != null)
    {
      // Once per change, not at every position.
      final String line = "Jam: same as an announced one, shared " + Math.round(match.share * 100) + "%, "
                        + Math.round(match.gapM) + " m from it" + (announce ? ", delay grew" : "");
      if (!line.equals(sLastMatchLog))
        Logger.d(TAG, line);
      sLastMatchLog = line;
    }
    if (!announce)
      return;

    final int minutes = Math.max(1, (int) Math.round(delaySec / 60.0));
    // PiMaps: spoken in the voice language.
    final String delayText = PiMapsVoiceText.plural(context, R.plurals.pimaps_minutes, minutes, minutes);
    final String text;
    if (distanceM < 1000)
    {
      final int meters = Math.max(100, (int) (Math.round(distanceM / 100.0) * 100));
      text = PiMapsVoiceText.get(context, R.string.pimaps_jam_alert_m, meters, delayText);
    }
    else
    {
      final int km = (int) Math.round(distanceM / 1000.0);
      text = PiMapsVoiceText.get(context, R.string.pimaps_jam_alert_km, km, delayText);
    }
    if (!PiMapsAlertGate.speak(text, PiMapsAlertGate.PRIORITY_JAM))
      return;
    sAnnouncer.announced(keys, lengths, afterKeys, afterGaps, delaySec);
    sLastAnnounceMs = now;
    Logger.i(TAG, "Traffic jam alert: " + text);
  }
}
