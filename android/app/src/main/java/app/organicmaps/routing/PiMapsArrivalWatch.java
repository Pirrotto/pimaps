package app.organicmaps.routing;

import android.content.Context;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.log.Logger;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * PiMaps: arrival when the exact destination point cannot be reached (parked next to it, car park the route cannot
 * enter). Distances are what is left <b>along the route</b>, not in a straight line, so a destination across a
 * river or a motorway is never "reached" from the wrong side.
 * <ul>
 *   <li>≤ {@link #ARRIVE_M} left and slower than {@link #SLOW_MPS} for {@link #ARRIVE_SUSTAIN_MS}: "You have
 *       arrived!", navigation ends.</li>
 *   <li>Android Auto disconnects (engine off) with ≤ {@link #CAR_OFF_M} left: same.</li>
 *   <li>≤ {@link #ASK_M} left and slow for {@link #ASK_SUSTAIN_MS}: the phone and Android Auto ask "Have you
 *       arrived? End / Continue"; nothing ends without an answer.</li>
 * </ul>
 */
public final class PiMapsArrivalWatch
{
  private static final String TAG = PiMapsArrivalWatch.class.getSimpleName();

  public interface Listener
  {
    /** Show "Have you arrived?" with End (call {@link #endTrip}) and Continue (call {@link #continueTrip}). */
    void onArrivalQuestion();
  }

  private static final double ARRIVE_M = 150;
  private static final long ARRIVE_SUSTAIN_MS = 20_000;
  private static final double ASK_M = 400;
  private static final long ASK_SUSTAIN_MS = 90_000;
  private static final double CAR_OFF_M = 500;
  private static final float SLOW_MPS = 2.5f;  // 9 km/h

  private static final List<Listener> sListeners = new CopyOnWriteArrayList<>();
  private static long sSlowSinceMs = -1;
  /** The question was answered "Continue" (or asked) for this trip: not asked again. */
  private static boolean sAsked;
  /**
   * Last valid metres left on this trip, -1 before the first. Used while the route is missing (a re-plan failing
   * again and again in a car park), so the wait does not start over each time.
   */
  private static double sLastLeftM = -1;

  private PiMapsArrivalWatch() {}

  public static void addListener(@NonNull Listener l)
  {
    if (!sListeners.contains(l))
      sListeners.add(l);
  }

  public static void removeListener(@NonNull Listener l)
  {
    sListeners.remove(l);
  }

  private static boolean tripInProgress()
  {
    final RoutingController rc = RoutingController.get();
    return rc.isNavigating() || rc.isBuilding();
  }

  /**
   * Metres left along the route; without a valid route, the last valid value of this trip. Negative when the trip
   * is over (then everything is reset) or no value was ever known.
   */
  private static double remainingMeters()
  {
    if (!tripInProgress())
    {
      reset();
      return -1;
    }
    final double left = Framework.nativeGetRemainingRouteMeters();
    if (left >= 0)
      sLastLeftM = left;
    return sLastLeftM;
  }

  private static void reset()
  {
    sSlowSinceMs = -1;
    sAsked = false;
    sLastLeftM = -1;
  }

  /** Navigation service stopped: forget this trip, unless navigation is still on (service restart). */
  @MainThread
  public static void onNavigationEnded()
  {
    if (!tripInProgress())
      reset();
  }

  @MainThread
  public static void onLocation(@NonNull Context ctx, @NonNull Location location)
  {
    final double left = remainingMeters();
    if (left < 0)
      return;
    final boolean slow = !location.hasSpeed() || location.getSpeed() < SLOW_MPS;
    if (left > ASK_M || !slow)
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
    if (left <= ARRIVE_M && slowFor >= ARRIVE_SUSTAIN_MS)
    {
      arrive(ctx, left);
      return;
    }
    if (!sAsked && slowFor >= ASK_SUSTAIN_MS && !sListeners.isEmpty())
    {
      sAsked = true;
      Logger.i(TAG, "Asking whether the driver has arrived (" + Math.round(left) + " m left)");
      for (Listener l : sListeners)
        l.onArrivalQuestion();
    }
  }

  /** Android Auto session ended (car switched off or unplugged). */
  @MainThread
  public static void onCarDisconnected(@NonNull Context ctx)
  {
    final double left = remainingMeters();
    if (left >= 0 && left <= CAR_OFF_M)
      arrive(ctx, left);
  }

  /** "End" in the arrival question. */
  @MainThread
  public static void endTrip(@NonNull Context ctx)
  {
    if (tripInProgress())
      arrive(ctx, Math.max(0, remainingMeters()));
  }

  /** "Continue" in the arrival question: keep navigating, do not ask again on this trip. */
  @MainThread
  public static void continueTrip()
  {
    sAsked = true;
    sSlowSinceMs = -1;
  }

  private static void arrive(@NonNull Context ctx, double left)
  {
    reset();
    Logger.i(TAG, "Arrived (" + Math.round(left) + " m left on the route), ending navigation");
    final Context app = ctx.getApplicationContext();
    PiMapsAlertGate.speak(PiMapsVoiceText.get(app, R.string.pimaps_arrived), PiMapsAlertGate.PRIORITY_CLOSED);
    Toast.makeText(app, R.string.pimaps_arrived, Toast.LENGTH_LONG).show();
    // Not from inside the location callback: cancelling stops the service that is listening right now.
    new Handler(Looper.getMainLooper()).post(() -> {
      if (tripInProgress())
        RoutingController.get().cancel();
    });
  }
}
