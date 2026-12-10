package app.organicmaps.routing;

import android.content.Context;
import android.os.SystemClock;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.util.log.Logger;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * PiMaps: while driving, traffic never changes the route by itself. Every 2 min the core looks for a route from
 * here with the traffic known now (RoutingSession::CheckFasterRoute); only a real gain on a really different way is
 * asked about ("Arrive 6 min earlier / Avoiding the queue on A1"), on the phone and on Android Auto. Only a yes
 * re-plans; a no is remembered by the core for 10 min (see FasterRouteDecider).
 * <p>
 * A closure reported by TomTom where Google sees traffic flowing is uncertain: it is asked about once ("Possible
 * closure (reported by TomTom)") and avoided only on a yes. If a kept closure later looks real (TomTom closed,
 * Google stopped), the driver is asked once more ("The closure seems confirmed").
 */
public final class PiMapsReroutePrompt
{
  private static final String TAG = PiMapsReroutePrompt.class.getSimpleName();

  public interface Listener
  {
    /**
     * Show the faster-route question: {@code gainSec} earlier, {@code reason} the short why ("Avoiding the queue on
     * A1"). Answer with {@link #accept} or {@link #decline} (also when it expires).
     */
    void onRerouteSuggested(int gainSec, @NonNull String reason);

    /**
     * Show the uncertain-closure question; {@code distanceM} is how far ahead the closure starts. Answer with
     * {@link #acceptClosure} ("Avoid") or {@link #keepClosure} ("Keep route", and no answer) passing {@code id}.
     */
    void onClosureSuggested(int distanceM, long id);

    /**
     * Show the second question on a kept closure that now looks real. Answer with {@link #acceptConfirmedClosure}
     * ("Avoid") or {@link #keepConfirmedClosure} ("Keep route", and no answer) passing {@code id}.
     */
    void onConfirmedClosureSuggested(int distanceM, long id);

    /**
     * A closure question ({@code id}, either one) got its answer on some screen, or expired: close it on this
     * screen without running any action.
     */
    void onClosureAnswered(long id);
  }

  /** How far ahead an uncertain closure is asked about. */
  private static final double CLOSURE_AHEAD_M = 3000;
  private long mAskedClosureId = -1;
  /** The closure question already answered (phone or car screen): the other screen's answer is ignored. */
  private long mAnsweredClosureId = -1;
  /** Same two, for the second question on a kept closure ("seems confirmed"). */
  private long mAskedConfirmedId = -1;
  private long mAnsweredConfirmedId = -1;

  /** PiMaps (A4): how often the core looks for a faster route from here (it decides if it is worth asking). */
  private static final long CHECK_INTERVAL_MS = 120_000;
  private long mLastCheckMs = -CHECK_INTERVAL_MS;
  private long mShownOfferId = -1;

  private static final PiMapsReroutePrompt sInstance = new PiMapsReroutePrompt();

  private final List<Listener> mListeners = new CopyOnWriteArrayList<>();
  /** Not in the first minutes of a trip: the route was just planned with the traffic of that moment. */
  private static final long QUIET_AFTER_START_MS = 3 * 60_000;
  private long mStartedMs = -1;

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
  public void onLocation(@NonNull Context context)
  {
    final long nowMs = SystemClock.elapsedRealtime();
    if (mStartedMs < 0)
      mStartedMs = nowMs;
    // An uncertain closure ahead is asked about at once, also in the first minutes, and only once.
    final long[] closure = Framework.nativeGetUncertainClosureAhead(CLOSURE_AHEAD_M);
    if (closure != null && closure[0] > 0 && closure[1] != mAskedClosureId && !mListeners.isEmpty())
    {
      mAskedClosureId = closure[1];
      Logger.i(TAG, "Uncertain closure in " + closure[0] + " m, asking");
      // Spoken once here, so phone and car screen do not both say it.
      PiMapsAlertGate.speak(PiMapsVoiceText.get(context, R.string.pimaps_closure_uncertain),
                            PiMapsAlertGate.PRIORITY_CLOSED);
      for (Listener l : mListeners)
        l.onClosureSuggested((int) closure[0], closure[1]);
      final long closureId = closure[1];
      PiMapsChime.get().onQuestion(context, PiMapsChimeRules.Event.CLOSURE_UNCERTAIN, closureId, closure[0],
                                   () -> mAnsweredClosureId != closureId);
      return;
    }
    // A kept closure that now looks real: asked once more, at once, and never again for it on this trip.
    final long[] confirmed = Framework.nativeGetConfirmedKeptClosureAhead(CLOSURE_AHEAD_M);
    if (confirmed != null && confirmed[0] > 0 && confirmed[1] != mAskedConfirmedId && !mListeners.isEmpty())
    {
      mAskedConfirmedId = confirmed[1];
      Logger.i(TAG, "Kept closure looks confirmed, in " + confirmed[0] + " m, asking again");
      PiMapsAlertGate.speak(PiMapsVoiceText.get(context, R.string.pimaps_closure_confirmed),
                            PiMapsAlertGate.PRIORITY_CLOSED);
      for (Listener l : mListeners)
        l.onConfirmedClosureSuggested((int) confirmed[0], confirmed[1]);
      final long confirmedId = confirmed[1];
      PiMapsChime.get().onQuestion(context, PiMapsChimeRules.Event.CLOSURE_CONFIRMED, confirmedId, confirmed[0],
                                   () -> mAnsweredConfirmedId != confirmedId);
      return;
    }
    if (nowMs - mStartedMs < QUIET_AFTER_START_MS)
      return;
    if (nowMs - mLastCheckMs >= CHECK_INTERVAL_MS)
    {
      mLastCheckMs = nowMs;
      Framework.nativeCheckFasterRoute();
    }
    final double[] offer = Framework.nativeGetFasterRouteOffer();
    if (offer == null || offer.length < 3 || mListeners.isEmpty())
      return;
    final long id = (long) offer[0];
    if (id == mShownOfferId)
      return;
    mShownOfferId = id;
    final int gain = (int) Math.round(offer[1]);
    final String reason = reason(context, offer[2], Framework.nativeGetFasterRouteRoad());
    Logger.i(TAG, "Suggesting a faster route, " + gain + " s earlier");
    for (Listener l : mListeners)
      l.onRerouteSuggested(gain, reason);
    PiMapsChime.get().onQuestion(context, PiMapsChimeRules.Event.FASTER_ROUTE, id, 0, () -> {
      final double[] open = Framework.nativeGetFasterRouteOffer();
      return open != null && open.length > 0 && (long) open[0] == id;
    });
  }

  /** The why of the faster-route question: the road of the queue, else its length, else a plain line. */
  @NonNull
  static String reason(@NonNull Context context, double jamLengthM, @NonNull String road)
  {
    if (!road.isEmpty())
      return context.getString(R.string.pimaps_faster_why_road, road);
    if (jamLengthM >= 100)
      return context.getString(R.string.pimaps_faster_why_length, formatDistance((int) Math.round(jamLengthM)));
    return context.getString(R.string.pimaps_faster_why_other);
  }

  /** The driver said yes. */
  @MainThread
  public void accept()
  {
    // A second answer (the other screen) finds no question left in the core and does nothing.
    Framework.nativeAnswerFasterRoute(true);
  }

  /** "Avoid" on the uncertain closure {@code id}: plan again, the router keeps TomTom's closure. */
  @MainThread
  public void acceptClosure(long id)
  {
    if (id == mAnsweredClosureId)
      return;
    mAnsweredClosureId = id;
    Framework.nativeRebuildRouteAvoidingClosure();
    notifyClosureAnswered(id);
  }

  /**
   * "Keep route" (or no answer) on the uncertain closure {@code id}: it counts as open for the rest of the trip,
   * so a later re-plan does not avoid it without asking.
   */
  @MainThread
  public void keepClosure(long id)
  {
    if (id == mAnsweredClosureId)
      return;
    mAnsweredClosureId = id;
    final boolean kept = Framework.nativeKeepUncertainClosure(id);
    Logger.i(TAG, "Uncertain closure kept on the route: " + kept);
    notifyClosureAnswered(id);
  }

  /** "Avoid" on the kept closure {@code id} that seems confirmed: closed again, then plan again. */
  @MainThread
  public void acceptConfirmedClosure(long id)
  {
    if (id == mAnsweredConfirmedId)
      return;
    mAnsweredConfirmedId = id;
    Framework.nativeAnswerConfirmedKeptClosure(id, true);
    Framework.nativeRebuildRouteAvoidingClosure();
    notifyClosureAnswered(id);
  }

  /** "Keep route" (or no answer) on the kept closure {@code id} that seems confirmed: it stays kept. */
  @MainThread
  public void keepConfirmedClosure(long id)
  {
    if (id == mAnsweredConfirmedId)
      return;
    mAnsweredConfirmedId = id;
    Framework.nativeAnswerConfirmedKeptClosure(id, false);
    notifyClosureAnswered(id);
  }

  private void notifyClosureAnswered(long id)
  {
    for (Listener l : mListeners)
      l.onClosureAnswered(id);
  }

  /** The driver said no (or let the question expire). */
  @MainThread
  public void decline()
  {
    Framework.nativeAnswerFasterRoute(false);
  }

  /** "350 m", "1,2 km": the distance in the closure question (rounded to 50 m below 1 km). */
  @NonNull
  public static String formatDistance(int meters)
  {
    if (meters < 1000)
      return Math.max(50, Math.round(meters / 50f) * 50) + " m";
    return String.format(java.util.Locale.getDefault(), "%.1f km", meters / 1000f);
  }

  /** Navigation ended. */
  @MainThread
  public void reset()
  {
    PiMapsChime.get().resetTrip();
    mStartedMs = -1;
    mLastCheckMs = -CHECK_INTERVAL_MS;
    mShownOfferId = -1;
    mAskedClosureId = -1;
    mAnsweredClosureId = -1;
    mAskedConfirmedId = -1;
    mAnsweredConfirmedId = -1;
  }
}
