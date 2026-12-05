package app.organicmaps.routing;

import android.content.Context;
import android.location.Location;
import android.os.SystemClock;
import android.widget.Toast;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import app.organicmaps.R;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.log.Logger;

/**
 * PiMaps: ends navigation when the driver has clearly arrived without reaching the exact destination point, e.g.
 * parked around the corner and walked away. Without this the trip stays open: it keeps re-planning on foot and
 * asking Google for traffic. Condition: within {@link #NEAR_M} of the destination and slower than
 * {@link #SLOW_MPS} (walking or parked) for {@link #SUSTAIN_MS}.
 */
final class PiMapsArrivalWatch
{
  private static final String TAG = PiMapsArrivalWatch.class.getSimpleName();

  private static final float NEAR_M = 300;
  private static final float SLOW_MPS = 2.5f;  // 9 km/h
  private static final long SUSTAIN_MS = 2 * 60_000;

  private static long sSlowNearSinceMs = -1;

  private PiMapsArrivalWatch() {}

  @MainThread
  static void onLocation(@NonNull Context ctx, @NonNull Location location)
  {
    final RoutingController rc = RoutingController.get();
    final MapObject end = rc.isNavigating() ? rc.getEndPoint() : null;
    if (end == null)
    {
      sSlowNearSinceMs = -1;
      return;
    }
    final float[] d = new float[1];
    Location.distanceBetween(location.getLatitude(), location.getLongitude(), end.getLat(), end.getLon(), d);
    final boolean slow = !location.hasSpeed() || location.getSpeed() < SLOW_MPS;
    if (d[0] > NEAR_M || !slow)
    {
      sSlowNearSinceMs = -1;
      return;
    }
    final long now = SystemClock.elapsedRealtime();
    if (sSlowNearSinceMs < 0)
    {
      sSlowNearSinceMs = now;
      return;
    }
    if (now - sSlowNearSinceMs < SUSTAIN_MS)
      return;
    sSlowNearSinceMs = -1;
    Logger.i(TAG, "Arrived near the destination (" + Math.round(d[0]) + " m), ending navigation");
    Toast.makeText(ctx.getApplicationContext(), R.string.pimaps_arrived_parked, Toast.LENGTH_LONG).show();
    // Not from inside the location callback: cancelling stops the service that is listening right now.
    new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
      if (RoutingController.get().isNavigating())
        RoutingController.get().cancel();
    });
  }
}
