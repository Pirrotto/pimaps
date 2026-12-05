package app.organicmaps.routing;

import android.content.Context;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.log.Logger;

/**
 * PiMaps: ends navigation with "You have arrived!" when the driver has clearly arrived without reaching the exact
 * destination point (parked next to it, in a car park the route cannot enter). Without this the trip stays open and
 * keeps re-planning ("Recalculating route…") and asking Google for traffic.
 * <p>
 * Arrived when, near the destination and slower than {@link #SLOW_MPS} (parked or walking):
 * within {@link #CLOSE_M} for {@link #CLOSE_SUSTAIN_MS}, or within {@link #NEAR_M} for {@link #NEAR_SUSTAIN_MS};
 * or at once when Android Auto disconnects (engine off) within {@link #CAR_OFF_M}.
 */
public final class PiMapsArrivalWatch
{
  private static final String TAG = PiMapsArrivalWatch.class.getSimpleName();

  private static final float CLOSE_M = 150;
  private static final long CLOSE_SUSTAIN_MS = 20_000;
  private static final float NEAR_M = 300;
  private static final long NEAR_SUSTAIN_MS = 90_000;
  private static final float CAR_OFF_M = 500;
  private static final float SLOW_MPS = 2.5f;  // 9 km/h

  private static long sSlowSinceMs = -1;
  @Nullable
  private static Location sLastLocation;

  private PiMapsArrivalWatch() {}

  /** Destination of the trip in progress, also while it is being re-planned. */
  @Nullable
  private static MapObject destination()
  {
    final RoutingController rc = RoutingController.get();
    return rc.isNavigating() || rc.isBuilding() ? rc.getEndPoint() : null;
  }

  private static float distanceTo(@NonNull Location location, @NonNull MapObject end)
  {
    final float[] d = new float[1];
    Location.distanceBetween(location.getLatitude(), location.getLongitude(), end.getLat(), end.getLon(), d);
    return d[0];
  }

  @MainThread
  public static void onLocation(@NonNull Context ctx, @NonNull Location location)
  {
    sLastLocation = location;
    final MapObject end = destination();
    if (end == null)
    {
      sSlowSinceMs = -1;
      return;
    }
    final float dist = distanceTo(location, end);
    final boolean slow = !location.hasSpeed() || location.getSpeed() < SLOW_MPS;
    if (dist > NEAR_M || !slow)
    {
      sSlowSinceMs = -1;
      return;
    }
    final long now = SystemClock.elapsedRealtime();
    if (sSlowSinceMs < 0)
    {
      sSlowSinceMs = now;
      return;
    }
    final long slowFor = now - sSlowSinceMs;
    if ((dist <= CLOSE_M && slowFor >= CLOSE_SUSTAIN_MS) || slowFor >= NEAR_SUSTAIN_MS)
      arrive(ctx, dist);
  }

  /** Android Auto session ended (car switched off or unplugged). */
  @MainThread
  public static void onCarDisconnected(@NonNull Context ctx)
  {
    final MapObject end = destination();
    final Location last = sLastLocation != null ? sLastLocation
                                                : MwmApplication.from(ctx).getLocationHelper().getSavedLocation();
    if (end == null || last == null)
      return;
    final float dist = distanceTo(last, end);
    if (dist <= CAR_OFF_M)
      arrive(ctx, dist);
  }

  private static void arrive(@NonNull Context ctx, float dist)
  {
    sSlowSinceMs = -1;
    Logger.i(TAG, "Arrived near the destination (" + Math.round(dist) + " m), ending navigation");
    final Context app = ctx.getApplicationContext();
    PiMapsAlertGate.speak(app.getString(R.string.pimaps_arrived), PiMapsAlertGate.PRIORITY_CLOSED);
    Toast.makeText(app, R.string.pimaps_arrived, Toast.LENGTH_LONG).show();
    // Not from inside the location callback: cancelling stops the service that is listening right now.
    new Handler(Looper.getMainLooper()).post(() -> {
      final RoutingController rc = RoutingController.get();
      if (rc.isNavigating() || rc.isBuilding())
        rc.cancel();
    });
  }
}
