package app.organicmaps.routing;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.MwmApplication;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.log.Logger;

/**
 * PiMaps: a stop on the way. When the car is switched off away from the destination, navigation goes on for a
 * short while (a loose cable, a quick restart of the car) and is then paused: the phone stops navigating (no GPS,
 * no voice, no traffic requests during the stop), but the route points stay saved. At the next Android Auto
 * connection within {@link #MAX_PAUSE_MS} the car shows the same trip as a preview from where the car is, with
 * fresh traffic and alternatives; one tap on "Start" goes on. Nothing starts without that tap.
 * Arrival near the destination is {@link PiMapsArrivalWatch}'s job and happens first.
 */
public final class PiMapsTripPause
{
  private static final String TAG = PiMapsTripPause.class.getSimpleName();
  private static final String PREFS = "pimaps_trip_pause";
  private static final String KEY_AT = "paused_at";
  private static final String KEY_LAT = "dest_lat";
  private static final String KEY_LON = "dest_lon";

  /** After the car is gone this long and the phone is not moving fast, the trip is paused. */
  static final long PAUSE_AFTER_MS = 90_000;
  /** Still moving fast (a lost connection while driving): look again after this long. */
  private static final float MOVING_MPS = 5f;
  /** A paused trip is offered again for this long. */
  static final long MAX_PAUSE_MS = 90L * 60 * 1000;  // 1 h 30: coffee, shopping, lunch; later is a new trip.
  /** Closer than this to the destination at the next connection: the trip is over. */
  static final float ARRIVED_M = 300f;

  private static final Handler sHandler = new Handler(Looper.getMainLooper());
  @Nullable
  private static Runnable sPending;

  private PiMapsTripPause() {}

  /** Android Auto disconnected (session destroyed). */
  @MainThread
  public static void onCarDisconnected(@NonNull Context context)
  {
    if (!RoutingController.get().isNavigating())
      return;
    final Context app = context.getApplicationContext();
    Logger.i(TAG, "Car gone while navigating: pause in " + PAUSE_AFTER_MS / 1000 + " s unless it comes back");
    schedule(app, PAUSE_AFTER_MS);
  }

  /**
   * Android Auto connected: a pending pause is called off (navigation simply goes on); a paused trip that is too
   * old, or whose destination is already here, is forgotten. Call before the car's restoreRoute().
   */
  @MainThread
  public static void onCarConnected(@NonNull Context context)
  {
    if (sPending != null)
    {
      sHandler.removeCallbacks(sPending);
      sPending = null;
      Logger.i(TAG, "Car back before the pause: navigation goes on");
    }
    final SharedPreferences prefs = prefs(context);
    final long at = prefs.getLong(KEY_AT, 0);
    if (at == 0)
      return;
    final long age = System.currentTimeMillis() - at;
    final RoutingController rc = RoutingController.get();
    if (age < 0 || age > MAX_PAUSE_MS)
    {
      Logger.i(TAG, "Paused trip too old (" + age / 60_000 + " min): forgotten");
      forget(context);
      if (!rc.isNavigating() && !rc.isPlanning())
        rc.deleteSavedRoute();
      return;
    }
    final Location here = MwmApplication.from(context).getLocationHelper().getSavedLocation();
    if (here != null)
    {
      final float[] out = new float[1];
      Location.distanceBetween(here.getLatitude(), here.getLongitude(), prefs.getFloat(KEY_LAT, 0f),
                               prefs.getFloat(KEY_LON, 0f), out);
      if (out[0] <= ARRIVED_M)
      {
        Logger.i(TAG, "Paused trip: already at the destination, forgotten");
        forget(context);
        if (!rc.isNavigating() && !rc.isPlanning())
          rc.deleteSavedRoute();
        return;
      }
    }
    Logger.i(TAG, "Paused trip offered again after " + age / 60_000 + " min");
    // Offered once: if the driver goes back from the preview, it is not offered again.
    forget(context);
  }

  private static void schedule(@NonNull Context app, long delayMs)
  {
    if (sPending != null)
      sHandler.removeCallbacks(sPending);
    sPending = () -> {
      sPending = null;
      pauseIfStill(app);
    };
    sHandler.postDelayed(sPending, delayMs);
  }

  private static void pauseIfStill(@NonNull Context app)
  {
    final RoutingController rc = RoutingController.get();
    if (!rc.isNavigating())
      return;
    final Location here = MwmApplication.from(app).getLocationHelper().getSavedLocation();
    final boolean fresh = here != null && SystemClock.elapsedRealtimeNanos() - here.getElapsedRealtimeNanos() < 30e9;
    if (fresh && here.hasSpeed() && here.getSpeed() >= MOVING_MPS)
    {
      // Driving without the car screen (a lost connection): the phone keeps guiding.
      Logger.i(TAG, "Still moving at " + Math.round(here.getSpeed() * 3.6) + " km/h: not paused yet");
      schedule(app, PAUSE_AFTER_MS);
      return;
    }
    final MapObject end = rc.getEndPoint();
    if (end == null || !rc.pauseNavigation())
      return;
    prefs(app)
        .edit()
        .putLong(KEY_AT, System.currentTimeMillis())
        .putFloat(KEY_LAT, (float) end.getLat())
        .putFloat(KEY_LON, (float) end.getLon())
        .apply();
    Logger.i(TAG, "Trip paused: offered again at the next Android Auto connection within "
                      + MAX_PAUSE_MS / 60_000 + " min");
  }

  private static void forget(@NonNull Context context)
  {
    prefs(context).edit().clear().apply();
  }

  @NonNull
  private static SharedPreferences prefs(@NonNull Context context)
  {
    return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
  }
}
