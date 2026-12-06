package app.organicmaps.routing;

import android.content.Context;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.util.log.Logger;

/**
 * PiMaps: spoken warning for a traffic jam ahead on the route, e.g. "Traffic jam in 2 kilometres, about 5 minutes
 * of delay". Each jam is announced once; called on every location update during navigation.
 */
final class TrafficAlerts
{
  private static final String TAG = TrafficAlerts.class.getSimpleName();

  /** Announce jams starting within this distance. */
  private static final double ANNOUNCE_DISTANCE_M = 4000;
  /** Ignore jams costing less than this. */
  private static final double MIN_DELAY_SEC = 120;
  /** Two jam starts closer than this (along the route) are the same jam. */
  private static final double SAME_JAM_M = 600;
  private static final long MIN_INTERVAL_MS = 60_000;

  private static double sAnnouncedJamStart = -1e9;
  private static long sLastAnnounceMs;

  private TrafficAlerts() {}

  static void onLocationUpdated(@NonNull Context context)
  {
    final double[] jam = Framework.nativeGetNextTrafficJam(ANNOUNCE_DISTANCE_M);
    if (jam == null || jam.length < 3)
      return;
    final double distanceM = jam[0];
    final double delaySec = jam[1];
    final double jamStart = jam[2];
    if (distanceM > ANNOUNCE_DISTANCE_M || delaySec < MIN_DELAY_SEC)
      return;
    if (Math.abs(jamStart - sAnnouncedJamStart) < SAME_JAM_M)
      return;
    final long now = SystemClock.elapsedRealtime();
    if (now - sLastAnnounceMs < MIN_INTERVAL_MS)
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
    sAnnouncedJamStart = jamStart;
    sLastAnnounceMs = now;
    Logger.i(TAG, "Traffic jam alert: " + text);
  }
}
