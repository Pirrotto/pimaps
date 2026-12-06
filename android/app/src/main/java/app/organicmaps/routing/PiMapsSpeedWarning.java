package app.organicmaps.routing;

import android.content.Context;
import android.location.Location;
import android.os.SystemClock;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.routing.RoutingInfo;
import app.organicmaps.sdk.util.StringUtils;

/**
 * PiMaps: spoken warning when driving clearly above the road's speed limit (from OpenStreetMap), e.g. "Speed limit
 * 50". Legal everywhere: it uses the posted limit, not police controls. The speed must stay above the limit plus a
 * margin for {@link #SUSTAIN_MS}; then it speaks once, and again only after {@link #REPEAT_MS} or a new limit.
 */
final class PiMapsSpeedWarning
{
  static final String PREF_ENABLED = "pref_pimaps_speed_warning";

  private static final long SUSTAIN_MS = 4_000;
  private static final long REPEAT_MS = 90_000;
  /** Margin above the limit: the larger of 5 km/h and 5 %. */
  private static final double MIN_MARGIN_MPS = 5 / 3.6;
  private static final double MARGIN_RATIO = 0.05;

  private static long sOverSinceMs = -1;
  private static long sLastWarnMs = -REPEAT_MS;
  private static int sLastWarnedLimit = -1;

  private PiMapsSpeedWarning() {}

  @MainThread
  static void onLocation(@NonNull Context ctx, @NonNull Location location)
  {
    if (!PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(PREF_ENABLED, true) || !location.hasSpeed())
    {
      sOverSinceMs = -1;
      return;
    }
    final RoutingInfo info = Framework.nativeGetRouteFollowingInfo();
    if (info == null || info.speedLimitMps <= 0)
    {
      sOverSinceMs = -1;
      return;
    }
    final double limit = info.speedLimitMps;
    final double margin = Math.max(MIN_MARGIN_MPS, limit * MARGIN_RATIO);
    final long now = SystemClock.elapsedRealtime();
    if (location.getSpeed() <= limit + margin)
    {
      sOverSinceMs = -1;
      return;
    }
    if (sOverSinceMs < 0)
      sOverSinceMs = now;
    if (now - sOverSinceMs < SUSTAIN_MS)
      return;

    final int shown = StringUtils.nativeFormatSpeed(limit);
    if (shown == sLastWarnedLimit && now - sLastWarnMs < REPEAT_MS)
      return;
    if (PiMapsAlertGate.speak(PiMapsVoiceText.get(ctx, R.string.pimaps_speed_warning, shown),
                              PiMapsAlertGate.PRIORITY_SPEED))
    {
      sLastWarnMs = now;
      sLastWarnedLimit = shown;
    }
  }
}
