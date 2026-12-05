package app.organicmaps.routing;

import android.os.SystemClock;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.util.log.Logger;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * PiMaps: while driving, traffic never changes the route by itself. When the traffic on the rest of the route costs
 * at least {@link #MIN_DELAY_SEC}, the phone and Android Auto show the same question ("+7 min of traffic: look for a
 * faster way?") with the reason; only a yes re-plans. A no is respected until the delay grows by
 * {@link #GROWTH_SEC} more.
 */
public final class PiMapsReroutePrompt
{
  private static final String TAG = PiMapsReroutePrompt.class.getSimpleName();

  public interface Listener
  {
    /** Show the question; {@code delaySec} is the traffic delay on the rest of the route. */
    void onRerouteSuggested(int delaySec);
  }

  private static final int MIN_DELAY_SEC = 300;
  private static final int GROWTH_SEC = 300;
  private static final long MIN_INTERVAL_MS = 10 * 60_000;

  private static final PiMapsReroutePrompt sInstance = new PiMapsReroutePrompt();

  private final List<Listener> mListeners = new CopyOnWriteArrayList<>();
  private long mLastAskedMs = -MIN_INTERVAL_MS;
  private int mDeclinedAtDelay = -1;

  private PiMapsReroutePrompt() {}

  @NonNull
  public static PiMapsReroutePrompt get()
  {
    return sInstance;
  }

  public void addListener(@NonNull Listener l)
  {
    if (!mListeners.contains(l))
      mListeners.add(l);
  }

  public void removeListener(@NonNull Listener l)
  {
    mListeners.remove(l);
  }

  /** Called on every location update while navigating. */
  @MainThread
  public void onLocation()
  {
    final int delay = Framework.nativeGetTrafficDelaySeconds();
    if (delay < MIN_DELAY_SEC || mListeners.isEmpty())
      return;
    if (mDeclinedAtDelay >= 0 && delay < mDeclinedAtDelay + GROWTH_SEC)
      return;
    final long now = SystemClock.elapsedRealtime();
    if (now - mLastAskedMs < MIN_INTERVAL_MS)
      return;
    mLastAskedMs = now;
    Logger.i(TAG, "Suggesting a traffic reroute, delay " + delay + " s");
    for (Listener l : mListeners)
      l.onRerouteSuggested(delay);
  }

  /** The driver said yes. */
  @MainThread
  public void accept()
  {
    mDeclinedAtDelay = -1;
    Framework.nativeRebuildRouteForTraffic();
  }

  /** The driver said no (or let the question expire). */
  @MainThread
  public void decline()
  {
    mDeclinedAtDelay = Math.max(0, Framework.nativeGetTrafficDelaySeconds());
  }

  /** Navigation ended. */
  @MainThread
  public void reset()
  {
    mLastAskedMs = -MIN_INTERVAL_MS;
    mDeclinedAtDelay = -1;
  }
}
