package app.organicmaps.sdk.location;

import static android.Manifest.permission.ACCESS_COARSE_LOCATION;
import static android.Manifest.permission.ACCESS_FINE_LOCATION;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.text.TextUtils;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresPermission;
import androidx.annotation.UiThread;
import androidx.core.content.ContextCompat;
import androidx.core.location.GnssStatusCompat;
import androidx.core.location.LocationManagerCompat;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.bookmarks.data.FeatureId;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.routing.JunctionInfo;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.sdk.util.LocationUtils;
import app.organicmaps.sdk.util.NetworkPolicy;
import app.organicmaps.sdk.util.log.Logger;
import java.util.HashMap;
import org.chromium.base.ObserverList;

public class LocationHelper implements BaseLocationProvider.Listener
{
  private static final long INTERVAL_MS = 500;
  private static final long INTERVAL_TRACK_RECORDING = 1000;

  private static final long AGPS_EXPIRATION_TIME_MS = 16 * 60 * 60 * 1000; // 16 hours
  private static final long LOCATION_UPDATE_TIMEOUT_MS = 30 * 1000; // 30 seconds

  @NonNull
  private final Context mContext;
  @NonNull
  private final SensorHelper mSensorHelper;

  private static final String TAG = LocationState.LOCATION_TAG;

  private final ObserverList<LocationListener> mListeners = new ObserverList<>();
  private final ObserverList.RewindableIterator<LocationListener> mListenersIterator = mListeners.rewindableIterator();

  @Nullable
  private Location mSavedLocation;
  private MapObject mMyPosition;
  @NonNull
  private BaseLocationProvider mLocationProvider;
  private long mInterval;
  private boolean mInFirstRun;
  private boolean mActive;
  private Handler mHandler;
  private Runnable mLocationTimeoutRunnable = this::notifyLocationUpdateTimeout;

  // PiMaps (tunnels): when GPS disappears during car navigation near or inside a tunnel of the route
  // (RoutingSession::GetTunnelAhead), keep moving along the route until the tunnel exit plus a margin.
  private static final long TUNNEL_TICK_MS = 1000;
  // Fixes come about once a second: after 2 s without one, near or in a tunnel, the arrow moves on its own.
  private static final long TUNNEL_START_GAP_MS = 2000;
  // Estimate only when GPS drops at most this far before a tunnel entrance on the route, or inside a tunnel.
  private static final double TUNNEL_ENTRY_WINDOW_M = 150;
  // The estimate goes at most this far past the tunnel exit; then it stops and any fix is accepted.
  private static final double TUNNEL_EXIT_MARGIN_M = 200;
  // Upper bound of the estimate for this tunnel, in metres from the last real fix (set when it starts).
  private double mTunnelLimitM;
  // The estimate for this GPS gap reached its limit (or was never possible): wait for a real fix.
  private boolean mTunnelGapDone;
  private static final long TUNNEL_MAX_GAP_MS = 3 * 60 * 1000;
  // Time limit of the current estimate: for a tunnel of the route, the distance to its exit plus the margin at
  // 15 km/h (13 min of Gotthard queue), never below TUNNEL_MAX_GAP_MS; outside an estimate TUNNEL_MAX_GAP_MS.
  private long mTunnelMaxGapMs = TUNNEL_MAX_GAP_MS;
  private static final float TUNNEL_MIN_SPEED_MPS = 4.0f; // ~15 km/h: stopped in a queue = no prediction.
  // PiMaps (tunnels): the car's own speed (wheels, via Android Auto) works without sky; used while fresh.
  private static final long CAR_SPEED_MAX_AGE_MS = 3000;
  private float mCarSpeedMps = -1f;
  private long mCarSpeedAtMs;
  // Traffic ahead slower than this share of the measured speed counts as a queue (see onTunnelTick).
  private static final double TUNNEL_QUEUE_RATIO = 0.6;
  // Speed limit of the road ahead, plus 5%, caps the entry speed when the car's speed is unknown.
  private static final double TUNNEL_LIMIT_MARGIN = 1.05;
  private static final double TUNNEL_LIMIT_LOOKAHEAD_M = 200;
  // Never estimate more than this far from the last real fix: a queue in the tunnel would otherwise put the
  // position kilometres ahead of the car (early turn announcements, reroute when GPS comes back).
  private double mTunnelDistanceM;
  // PiMaps (tunnels): check that the route position follows the estimate (dev-41: it ran up to twice as far).
  private static final double TUNNEL_ITER_AHEAD_LOG_M = 50;
  private double mTunnelStartRouteM = -1;
  private int mTunnelTicks;
  private double mTunnelLastStepM;
  private double mTunnelLastPointM = -1;
  private double mTunnelLastIterBeforeM = -1;
  private boolean mTunnelIterLogged;
  private boolean mTunnelActive;
  // PiMaps (tunnels): an estimated position was sent since the last real fix (also once the estimate stopped at its
  // limit), and how far it went; the first real fix then goes to the core as a tunnel exit.
  private boolean mEstimatedSinceRealFix;
  private double mTunnelLengthM;
  // PiMaps: positions dropped since the last summary line.
  private static final long DROPPED_SUMMARY_MS = 60_000;
  private long mDroppedSummaryAtMs;
  private int mDroppedOtherSource;
  private int mDroppedDuplicates;
  private double mEstimatedSinceRealFixM;
  // PiMaps (closures): the core was told positions are estimated; cleared at the next real fix (not when the
  // estimate stops), so the stretch covered without GPS never counts as driven through.
  private boolean mEstimateReported;
  // PiMaps: a coarse fix (cell towers / Wi-Fi, hundreds of metres) inside a tunnel would make the arrow jump
  // ahead and end the estimate; only fixes at least this good end it.
  private static final float TUNNEL_EXIT_MAX_ACCURACY_M = 50f;
  // PiMaps: a source this precise replaces a much worse current one at once, instead of being rejected until the
  // next provider decision (the car's GPS coming back after a tunnel was ignored for 3 s).
  private static final float PRECISE_SOURCE_ACCURACY_M = 20f;
  // PiMaps (tunnels): when the car's GPS goes silent at or in a tunnel of the route, the phone keeps sending
  // positions it makes up from its own sensors; another source is taken there only as TunnelFixFilter allows.
  public static final String TUNNEL_PROVIDER = "pimaps_tunnel";
  @Nullable
  private Location mLastRealLocation;
  // PiMaps (tunnels): the last fix of at most TunnelFixFilter.GOOD_ACCURACY_M; its source is trusted near a tunnel.
  @Nullable
  private Location mLastGoodFix;
  private long mLastNotifyElapsedMs;
  private final Runnable mTunnelRunnable = this::onTunnelTick;

  private static final double INTERVAL_PROVIDER_DECISION = 3.0; // seconds
  private final HashMap<String, Integer> mProviderLocationCounts = new HashMap<>();
  private final HashMap<String, Float> mProviderAccuracyMeans = new HashMap<>();
  private double mTimeAtLastProviderChange = Double.NaN;
  private String mCurrentProvider = null;

  @NonNull
  private final GnssStatusCompat.Callback mGnssStatusCallback = new GnssStatusCompat.Callback() {
    @Override
    public void onStarted()
    {
      Logger.d(TAG);
    }

    @Override
    public void onStopped()
    {
      Logger.d(TAG);
    }

    @Override
    public void onFirstFix(int ttffMillis)
    {
      Logger.d(TAG, "ttffMillis = " + ttffMillis);
    }

    @Override
    public void onSatelliteStatusChanged(@NonNull GnssStatusCompat status)
    {
      int used = 0;
      boolean fixed = false;
      for (int i = 0; i < status.getSatelliteCount(); i++)
      {
        if (status.usedInFix(i))
        {
          used++;
          fixed = true;
        }
      }
      Logger.d(TAG, "total = " + status.getSatelliteCount() + " used = " + used + " fixed = " + fixed);
    }
  };

  public LocationHelper(@NonNull Context context, @NonNull SensorHelper sensorHelper,
                        @NonNull LocationProviderFactory locationProviderFactory)
  {
    mContext = context;
    mSensorHelper = sensorHelper;
    mLocationProvider = locationProviderFactory.getProvider(mContext, this);
    mHandler = new Handler();
  }

  /**
   * @return MapObject.MY_POSITION, null if location is not yet determined or "My position" button is switched off.
   */
  @Nullable
  public MapObject getMyPosition()
  {
    if (!isActive())
    {
      mMyPosition = null;
      return null;
    }

    if (mSavedLocation == null)
      return null;

    if (mMyPosition == null)
      mMyPosition = MapObject.createMapObject(FeatureId.EMPTY, MapObject.MY_POSITION, "", "",
                                              mSavedLocation.getLatitude(), mSavedLocation.getLongitude());

    return mMyPosition;
  }

  /**
   * Obtains last known location.
   * @return {@code null} if no location is saved.
   */
  @Nullable
  public Location getSavedLocation()
  {
    return mSavedLocation;
  }

  /**
   * Indicates about whether a location provider is polling location updates right now or not.
   */
  public boolean isActive()
  {
    return mActive;
  }

  private void notifyLocationUpdated()
  {
    if (mSavedLocation == null)
      throw new IllegalStateException("No saved location");

    mHandler.removeCallbacks(mLocationTimeoutRunnable);
    mHandler.postDelayed(mLocationTimeoutRunnable, LOCATION_UPDATE_TIMEOUT_MS); // Reset the timeout.
    mLastNotifyElapsedMs = SystemClock.elapsedRealtime();

    mListenersIterator.rewind();
    while (mListenersIterator.hasNext())
      mListenersIterator.next().onLocationUpdated(mSavedLocation);

    // If we are still in the first run mode, i.e. user is staying on the first run screens,
    // not on the map, we mustn't post location update to the core. Only this preserving allows us
    // to play nice zoom animation once a user will leave first screens and will see a map.
    if (mInFirstRun)
    {
      Logger.d(TAG, "Location update is obtained and must be ignored, because the app is in a first run mode");
      return;
    }

    LocationState.nativeLocationUpdated(mSavedLocation.getTime(), mSavedLocation.getLatitude(),
                                        mSavedLocation.getLongitude(), mSavedLocation.getAccuracy(),
                                        mSavedLocation.getAltitude(), mSavedLocation.getSpeed(),
                                        mSavedLocation.getBearing());
  }

  private void notifyLocationUpdateTimeout()
  {
    mHandler.removeCallbacks(mLocationTimeoutRunnable);
    if (!isActive())
    {
      Logger.w(TAG, "Provider is not active");
      return;
    }

    Logger.d(TAG);
    mListenersIterator.rewind();
    while (mListenersIterator.hasNext())
      mListenersIterator.next().onLocationUpdateTimeout();
  }

  @Override
  public void onLocationChanged(@NonNull Location location)
  {
    if (!isActive())
    {
      Logger.w(TAG, "Provider is not active");
      return;
    }

    if (!LocationUtils.isAccuracySatisfied(location))
    {
      Logger.w(TAG, "Unsatisfied accuracy for location = " + location);
      return;
    }

    // PiMaps (tunnels): while estimating, ignore coarse fixes; keep estimating until a usable one arrives.
    if (mTunnelActive && location.getAccuracy() > TUNNEL_EXIT_MAX_ACCURACY_M)
    {
      Logger.d(TAG, "Tunnel: ignored coarse fix, accuracy " + Math.round(location.getAccuracy()) + " m");
      return;
    }

    // PiMaps (tunnels): near or in a tunnel, a fix from another source than the last good one (at most 10 m, in
    // the last 60 s) must be precise and agree with the car's speed (dev-40: fused fixes of 52-72 m at 26-32 m/s
    // in a queue at 16 km/h made the route be re-planned).
    final Location good = mLastGoodFix;
    final boolean otherThanGood = good != null
                               && location.getElapsedRealtimeNanos() - good.getElapsedRealtimeNanos()
                                      <= TunnelFixFilter.GOOD_FIX_MAX_AGE_MS * 1_000_000L
                               && !TextUtils.equals(location.getProvider(), good.getProvider());
    if (otherThanGood || (mTunnelActive && mLastRealLocation != null
                          && !TextUtils.equals(location.getProvider(), mLastRealLocation.getProvider())))
    {
      final boolean atTunnel = mTunnelActive || isAtTunnel();
      if (atTunnel)
      {
        final float carSpeed = freshCarSpeed(SystemClock.elapsedRealtime());
        if (otherThanGood
            && !TunnelFixFilter.acceptOtherSource(location.getAccuracy(), location.hasSpeed(), location.getSpeed(),
                                                  carSpeed))
        {
          Logger.d(TAG, "Tunnel: ignored " + location.getProvider() + " fix, accuracy "
                            + Math.round(location.getAccuracy()) + " m");
          return;
        }
        // During an estimate the other source ends it only with a known direction and a plausible speed.
        if (mTunnelActive)
        {
          final boolean hasBAcc = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasBearingAccuracy();
          final float bAcc = hasBAcc ? location.getBearingAccuracyDegrees() : 0f;
          if (!TunnelFixFilter.closesEstimate(hasBAcc, bAcc, location.hasSpeed(), location.getSpeed(), carSpeed))
          {
            Logger.d(TAG, "Tunnel: ignored implausible " + location.getProvider() + " fix");
            return;
          }
        }
      }
    }

    updateProviderDecision(location);
    // PiMaps: switch at once to a precise source when the current one is much worse (or silent).
    if (mCurrentProvider != null && !mCurrentProvider.equals(location.getProvider())
        && location.getAccuracy() <= PRECISE_SOURCE_ACCURACY_M
        && (mSavedLocation == null || mTunnelActive || mSavedLocation.getAccuracy() > 2 * location.getAccuracy()))
    {
      Logger.d(TAG, "Switched to precise source " + location.getProvider());
      mCurrentProvider = location.getProvider();
      mTimeAtLastProviderChange = location.getElapsedRealtimeNanos();
      mProviderLocationCounts.clear();
      mProviderAccuracyMeans.clear();
    }
    if (mCurrentProvider != null && !mCurrentProvider.equals(location.getProvider()))
    {
      // PiMaps: counted, and summed up once a minute (one line per position filled the log).
      mDroppedOtherSource++;
      logDroppedSummary();
      return;
    }

    Logger.d(TAG, "provider = " + mLocationProvider.getClass().getSimpleName() + " location = " + location);

    // Duplicate filtering
    // Android location system sometimes sends exact duplicate updates
    // Especially when TrackerService subscribes to updates also
    if (mSavedLocation != null)
    {
      // Check for exact duplicates (same timestamp and coordinates)
      boolean isExactDuplicate = location.getElapsedRealtimeNanos() == mSavedLocation.getElapsedRealtimeNanos()
                              && location.getLatitude() == mSavedLocation.getLatitude()
                              && location.getLongitude() == mSavedLocation.getLongitude();
      if (isExactDuplicate)
      {
        mDroppedDuplicates++;
        logDroppedSummary();
        return;
      }
    }

    // PiMaps (tunnels): read before the estimate state is reset below. An estimate that already stopped at its
    // limit (or after too long) leaves mTunnelActive false, but the position is still ahead of the car.
    final boolean estimated = mEstimatedSinceRealFix;
    final double estimatedM = mEstimatedSinceRealFixM;
    mEstimatedSinceRealFix = false;
    mEstimatedSinceRealFixM = 0;
    mSavedLocation = location;
    mLastRealLocation = location;
    if (location.getAccuracy() <= TunnelFixFilter.GOOD_ACCURACY_M)
      mLastGoodFix = location;
    mTunnelGapDone = false;
    mMyPosition = null;
    if (mEstimateReported)
    {
      mEstimateReported = false;
      Framework.nativeSetEstimatedPosition(false);
    }
    endTunnelEstimate("GPS back");
    mTunnelDistanceM = 0;
    mTunnelLimitM = 0;
    mTunnelMaxGapMs = TUNNEL_MAX_GAP_MS;
    if (estimated && !mInFirstRun)
    {
      // PiMaps (tunnels): first real fix after an estimate. If it is behind the estimated position, the core
      // moves back onto the route instead of treating it as leaving the route.
      final double back = Framework.nativeOnTunnelExit(location.getLatitude(), location.getLongitude(),
                                                       location.getAccuracy(), location.getSpeed(),
                                                       location.getBearing(), estimatedM);
      if (back >= 0)
        Logger.i(TAG, "Tunnel exit: moved back " + Math.round(back) + " m onto the route");
      else
        Logger.i(TAG, "Tunnel exit: fix not behind the estimate (at or ahead of it, or off the route)");
    }
    notifyLocationUpdated();
  }

  /** PiMaps: one line a minute for the positions dropped (other source, exact duplicates). */
  private void logDroppedSummary()
  {
    final long now = SystemClock.elapsedRealtime();
    if (mDroppedSummaryAtMs == 0)
      mDroppedSummaryAtMs = now;
    if (now - mDroppedSummaryAtMs < DROPPED_SUMMARY_MS)
      return;
    Logger.i(TAG, "Positions dropped in the last " + Math.round((now - mDroppedSummaryAtMs) / 1000.0) + " s: "
                      + mDroppedOtherSource + " from another source, " + mDroppedDuplicates + " duplicates");
    mDroppedSummaryAtMs = now;
    mDroppedOtherSource = 0;
    mDroppedDuplicates = 0;
  }

  /** PiMaps (tunnels): the estimate stops; one line with how far it went and why. */
  private void endTunnelEstimate(@NonNull String reason)
  {
    if (mTunnelActive)
      Logger.i(TAG, "Tunnel: estimate ended, " + Math.round(mTunnelDistanceM) + " m estimated, reason: " + reason);
    mTunnelActive = false;
  }

  /**
   * PiMaps (tunnels): once per tunnel, a line if the route position runs more than TUNNEL_ITER_AHEAD_LOG_M ahead of
   * the estimate, with how far the last predicted point was from it before and after it was matched.
   */
  private void checkTunnelIterator()
  {
    if (mTunnelIterLogged || mTunnelStartRouteM < 0)
      return;
    final double iter = Framework.nativeGetRoutePositionM();
    if (iter < 0)
      return;
    final double ahead = (iter - mTunnelStartRouteM) - mTunnelDistanceM;
    if (ahead <= TUNNEL_ITER_AHEAD_LOG_M)
      return;
    mTunnelIterLogged = true;
    Logger.w(TAG, "Tunnel: route iterator " + Math.round(ahead) + " m ahead of the estimate, tick " + mTunnelTicks
                      + ", step " + Math.round(mTunnelLastStepM) + " m, predicted point "
                      + Math.round(mTunnelLastPointM - mTunnelLastIterBeforeM) + " m from the iterator before matching, "
                      + Math.round(mTunnelLastPointM - iter) + " m after");
  }

  /** PiMaps (tunnels): the car's speed from its own sensors (Android Auto), metres per second. */
  public void setCarSpeed(float metersPerSecond)
  {
    mCarSpeedMps = metersPerSecond;
    mCarSpeedAtMs = SystemClock.elapsedRealtime();
  }

  /** The car's speed if it came in the last few seconds, otherwise -1. */
  private float freshCarSpeed(long now)
  {
    return mCarSpeedMps >= 0 && now - mCarSpeedAtMs <= CAR_SPEED_MAX_AGE_MS ? mCarSpeedMps : -1f;
  }

  /** PiMaps (tunnels): car navigation, and a tunnel of the route starts within the window ahead or is under us. */
  private static boolean isAtTunnel()
  {
    if (!RoutingController.get().isVehicleNavigation())
      return false;
    final double[] tunnel = Framework.nativeGetTunnelAhead(TUNNEL_ENTRY_WINDOW_M);
    return tunnel != null && tunnel.length >= 3 && tunnel[1] > tunnel[2];
  }

  /**
   * PiMaps (tunnels): runs every second. If car navigation is active and no usable GPS fix has arrived for a
   * few seconds while the car was moving, advance the position along the route at the last known speed.
   * Each step moves from the previous (real or predicted) point, so distances are not counted twice.
   */
  private void onTunnelTick()
  {
    mHandler.postDelayed(mTunnelRunnable, TUNNEL_TICK_MS);
    final Location real = mLastRealLocation;
    if (!isActive() || real == null || mInFirstRun)
      return;
    if (!RoutingController.get().isVehicleNavigation())
      return;

    final long now = SystemClock.elapsedRealtime();
    final long sinceReal = now - real.getElapsedRealtimeNanos() / 1_000_000L;
    if (sinceReal > mTunnelMaxGapMs && mTunnelActive)
    {
      // Far too long without GPS: give up the estimate so coarse fixes are accepted again.
      endTunnelEstimate("too long");
      mTunnelGapDone = true;
      mTunnelMaxGapMs = TUNNEL_MAX_GAP_MS;
    }
    if (sinceReal < TUNNEL_START_GAP_MS || sinceReal > mTunnelMaxGapMs)
      return;
    if (mTunnelGapDone)
      return;
    if (mTunnelActive)
      checkTunnelIterator();
    // The car's wheel speed when Android Auto sends it (it follows every change in the tunnel), otherwise the
    // last speed measured by GPS.
    final float carSpeed = freshCarSpeed(now);
    final float speed = carSpeed >= 0 ? carSpeed : (real.hasSpeed() ? real.getSpeed() : 0f);
    if (speed < TUNNEL_MIN_SPEED_MPS)
    {
      // Stopped or crawling: the arrow waits. Restart the clock so moving again does not jump ahead, also before an
      // estimate has started (dev-40: 51 s stopped, then the first step covered all of them).
      mLastNotifyElapsedMs = now;
      return;
    }

    if (!mTunnelActive)
    {
      // Start only near or inside a tunnel of the route: elsewhere a lost fix is a phone problem, not a tunnel.
      final double[] tunnel = Framework.nativeGetTunnelAhead(TUNNEL_ENTRY_WINDOW_M);
      if (tunnel == null || tunnel.length < 3 || tunnel[1] <= tunnel[2])
      {
        mTunnelGapDone = true;
        return;
      }
      // tunnel = {startM, endM, currentM} from the start of the route; the limit counts from the last fix.
      mTunnelLimitM = tunnel[1] + TUNNEL_EXIT_MARGIN_M - tunnel[2];
      mTunnelLengthM = tunnel[1] - tunnel[0];
      mTunnelDistanceM = 0;
      mTunnelMaxGapMs = Math.max(TUNNEL_MAX_GAP_MS, (long) (mTunnelLimitM / TUNNEL_MIN_SPEED_MPS * 1000.0));
    }
    if (mTunnelDistanceM >= mTunnelLimitM)
    {
      // Past the exit plus margin: stop estimating and take whatever fix comes next.
      endTunnelEstimate("limit reached");
      mTunnelGapDone = true;
      mTunnelMaxGapMs = TUNNEL_MAX_GAP_MS;
      return;
    }

    // PiMaps: at most two ticks per step, and the start gap for the first one (TunnelClock).
    final double dtSec = TunnelClock.stepSeconds(now, mLastNotifyElapsedMs, !mTunnelActive, TUNNEL_TICK_MS,
                                                 TUNNEL_START_GAP_MS);
    if (dtSec <= 0)
      return;
    // The traffic speed on the road ahead replaces the measured one only for a real queue: it is the router's
    // free-flow speed times the traffic ratio, often well below what cars do (73 instead of 92 km/h), and the
    // arrow fell behind, so turns after the tunnel were announced late.
    // With the car's own speed there is nothing to guess. Without it, the entry speed is capped by the speed limit
    // of the road in the tunnel (+5%): cars slow down in tunnels, and the arrow ran ahead.
    float useSpeed = speed;
    String source = carSpeed >= 0 ? "car" : "GPS";
    if (carSpeed < 0)
    {
      final double limit = Framework.nativeGetSpeedLimitAhead(TUNNEL_LIMIT_LOOKAHEAD_M);
      if (limit > 0 && limit * TUNNEL_LIMIT_MARGIN < useSpeed)
      {
        useSpeed = (float) (limit * TUNNEL_LIMIT_MARGIN);
        source = "limit";
      }
    }
    final double trafficSpeed = carSpeed >= 0 ? -1 : Framework.nativeGetExpectedSpeedAhead();
    if (trafficSpeed > 0 && trafficSpeed < TUNNEL_QUEUE_RATIO * useSpeed)
      useSpeed = (float) trafficSpeed;
    final double step = Math.min(useSpeed * dtSec, mTunnelLimitM - mTunnelDistanceM);
    final double iterBefore = Framework.nativeGetRoutePositionM();
    final double[] predicted = Framework.nativePredictPositionOnRoute(step);
    if (predicted == null || predicted.length < 3)
      return;
    if (predicted.length >= 5)
    {
      if (!mTunnelActive)
      {
        mTunnelStartRouteM = predicted[4];
        mTunnelTicks = 0;
        mTunnelIterLogged = false;
      }
      mTunnelLastPointM = predicted[3];
      mTunnelLastIterBeforeM = iterBefore;
    }
    ++mTunnelTicks;
    mTunnelLastStepM = step;

    final Location loc = new Location(TUNNEL_PROVIDER);
    loc.setLatitude(predicted[0]);
    loc.setLongitude(predicted[1]);
    loc.setBearing((float) predicted[2]);
    loc.setSpeed(useSpeed);
    loc.setAccuracy(Math.min(30f, Math.max(10f, real.getAccuracy())));
    if (real.hasAltitude())
      loc.setAltitude(real.getAltitude());
    loc.setTime(System.currentTimeMillis());
    loc.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
    mTunnelDistanceM += step;
    if (!mTunnelActive)
      Logger.i(TAG, "Tunnel: estimate started, tunnel " + Math.round(mTunnelLengthM) + " m, speed "
                        + Math.round(useSpeed * 3.6) + " km/h, source: " + source);
    mTunnelActive = true;
    mEstimatedSinceRealFix = true;
    mEstimatedSinceRealFixM += step;
    if (!mEstimateReported)
    {
      mEstimateReported = true;
      Framework.nativeSetEstimatedPosition(true);
    }
    // No exact coordinates in the log: logs can be shared from the settings.
    Logger.d(TAG, "Tunnel prediction " + Math.round(sinceReal / 1000.0) + " s without GPS, "
                      + Math.round(mTunnelDistanceM) + " m estimated, " + Math.round(useSpeed * 3.6) + " km/h"
                      + (carSpeed >= 0 ? " (car speed)" : ""));
    mSavedLocation = loc;
    mMyPosition = null;
    notifyLocationUpdated();
  }

  private void updateProviderDecision(Location location)
  {
    if (Double.isNaN(mTimeAtLastProviderChange))
      mTimeAtLastProviderChange = location.getElapsedRealtimeNanos() * 1.0E-9;

    String provider = location.getProvider();

    Integer cnt = mProviderLocationCounts.getOrDefault(provider, 0);
    Float avg = mProviderAccuracyMeans.getOrDefault(provider, 0.0f);

    if (cnt == null || avg == null)
    {
      mProviderLocationCounts.clear();
      mProviderAccuracyMeans.clear();
      return;
    }

    int count = cnt;
    float average = avg;

    float accuracy = location.getAccuracy();
    int newCount = count + 1;
    float newAverage = (count * average + accuracy) / newCount;

    mProviderLocationCounts.put(provider, newCount);
    mProviderAccuracyMeans.put(provider, newAverage);

    double currentTime = location.getElapsedRealtimeNanos();
    double timeDiff = (currentTime - mTimeAtLastProviderChange) * 1.0E-9;

    if (timeDiff > INTERVAL_PROVIDER_DECISION)
    {
      mCurrentProvider = getMinAccuracyProvider();
      Logger.d(TAG, "Selected: " + mCurrentProvider + ", with acc. " + mProviderAccuracyMeans.get(mCurrentProvider));
      mTimeAtLastProviderChange = currentTime;
      mProviderLocationCounts.clear();
      mProviderAccuracyMeans.clear();
    }
  }

  private String getMinAccuracyProvider()
  {
    String minAccuracyProvider = null;
    float minAccuracy = Float.MAX_VALUE;
    for (String p : mProviderAccuracyMeans.keySet())
    {
      Float pAcc = mProviderAccuracyMeans.get(p);
      if (pAcc == null)
        continue;
      float pAccuracy = pAcc;

      if (pAccuracy < minAccuracy)
      {
        minAccuracy = pAccuracy;
        minAccuracyProvider = p;
      }
    }
    return minAccuracyProvider;
  }

  // Used by GoogleFusedLocationProvider.
  @SuppressWarnings("unused")
  @Override
  @UiThread
  public void onLocationResolutionRequired(@NonNull PendingIntent pendingIntent)
  {
    Logger.d(TAG);

    if (!isActive())
    {
      Logger.w(TAG, "Provider is not active");
      return;
    }

    // Stop provider until location resolution is granted.
    stop();
    LocationState.nativeOnLocationError(LocationState.ERROR_GPS_OFF);

    mListenersIterator.rewind();
    while (mListenersIterator.hasNext())
      mListenersIterator.next().onLocationResolutionRequired(pendingIntent);
  }

  // Used by GoogleFusedLocationProvider.
  @SuppressWarnings("unused")
  @RequiresPermission(anyOf = {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION})
  @Override
  @UiThread
  public void onFusedLocationUnsupported()
  {
    // Try to downgrade to the native provider first and restart the service before notifying the user.
    Logger.d(TAG, "provider = " + mLocationProvider.getClass().getSimpleName() + " is not supported,"
                      + " downgrading to use native provider");
    mLocationProvider.stop();
    mLocationProvider = new AndroidNativeProvider(mContext, this);
    mActive = true;
    mLocationProvider.start(mInterval);
  }

  // RouteSimulationProvider doesn't really require location permissions.
  @SuppressLint("MissingPermission")
  public void startNavigationSimulation(JunctionInfo[] points)
  {
    Logger.i(TAG);
    mLocationProvider.stop();
    mLocationProvider = new RouteSimulationProvider(mContext, this, points);
    mActive = true;
    mLocationProvider.start(mInterval);
  }

  @Override
  @UiThread
  public void onLocationDisabled()
  {
    Logger.d(TAG, "provider = " + mLocationProvider.getClass().getSimpleName()
                      + " settings = " + LocationUtils.areLocationServicesTurnedOn(mContext));

    stop();
    LocationState.nativeOnLocationError(LocationState.ERROR_GPS_OFF);

    mListenersIterator.rewind();
    while (mListenersIterator.hasNext())
      mListenersIterator.next().onLocationDisabled();
  }

  /**
   * Registers listener to obtain location updates.
   *
   * @param listener    listener to be registered.
   */
  @UiThread
  public void addListener(@NonNull LocationListener listener)
  {
    Logger.d(TAG, "listener: " + listener + " count was: " + mListeners.size());

    mListeners.addObserver(listener);
    if (mSavedLocation != null)
      listener.onLocationUpdated(mSavedLocation);
  }

  /**
   * Removes given location listener.
   * @param listener listener to unregister.
   */
  @UiThread
  public void removeListener(@NonNull LocationListener listener)
  {
    Logger.d(TAG, "listener: " + listener + " count was: " + mListeners.size());
    mListeners.removeObserver(listener);
  }

  private long calcLocationUpdatesInterval()
  {
    if (TrackRecorder.nativeIsTrackRecordingEnabled())
      return INTERVAL_TRACK_RECORDING;

    return INTERVAL_MS;
  }

  /**
   * Restart the location with a new refresh interval if changed.
   */
  @RequiresPermission(anyOf = {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION})
  public void restartWithNewMode()
  {
    if (!isActive())
    {
      start();
      return;
    }

    final long newInterval = calcLocationUpdatesInterval();
    if (newInterval == mInterval)
      return;

    Logger.i(TAG, "update refresh interval: old = " + mInterval + " new = " + newInterval);
    mLocationProvider.stop();
    mInterval = newInterval;
    mLocationProvider.start(newInterval);
  }

  /**
   * Starts polling location updates.
   */
  @RequiresPermission(anyOf = {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION})
  public void start()
  {
    if (isActive())
    {
      Logger.d(TAG, "Already started");
      return;
    }

    Logger.i(TAG);
    checkForAgpsUpdates();

    if (LocationUtils.checkFineLocationPermission(mContext))
      mSensorHelper.start();

    final long oldInterval = mInterval;
    mInterval = calcLocationUpdatesInterval();
    Logger.i(TAG, "provider = " + mLocationProvider.getClass().getSimpleName() + " mInFirstRun = " + mInFirstRun
                      + " oldInterval = " + oldInterval + " interval = " + mInterval);
    mActive = true;
    mLocationProvider.start(mInterval);
    mHandler.postDelayed(mLocationTimeoutRunnable, LOCATION_UPDATE_TIMEOUT_MS);
    mHandler.removeCallbacks(mTunnelRunnable);
    mHandler.postDelayed(mTunnelRunnable, TUNNEL_TICK_MS);
    subscribeToGnssStatusUpdates();
  }

  /**
   * Stops the polling location updates.
   */
  public void stop()
  {
    if (!isActive())
    {
      Logger.d(TAG, "Already stopped");
      return;
    }

    Logger.i(TAG);
    mLocationProvider.stop();
    unsubscribeFromGnssStatusUpdates();
    mSensorHelper.stop();
    mHandler.removeCallbacks(mLocationTimeoutRunnable);
    mHandler.removeCallbacks(mTunnelRunnable);
    mActive = false;
  }

  /**
   * Resume location services when entering the foreground.
   */
  public void resumeLocationInForeground()
  {
    if (isActive())
      return;
    else if (!Map.isEngineCreated())
    {
      // LocationState.nativeGetMode() is initialized only after drape creation.
      // https://github.com/organicmaps/organicmaps/issues/1128#issuecomment-1784435190
      Logger.d(TAG, "Engine is not created yet.");
      return;
    }
    else if (LocationState.getMode() == LocationState.NOT_FOLLOW_NO_POSITION)
    {
      Logger.i(TAG, "Location updates are stopped by the user manually.");
      return;
    }
    else if (!LocationUtils.checkLocationPermission(mContext))
    {
      Logger.i(TAG, "Permissions ACCESS_FINE_LOCATION and ACCESS_COARSE_LOCATION are not granted");
      return;
    }

    start();
  }

  private void checkForAgpsUpdates()
  {
    if (!NetworkPolicy.getCurrentNetworkUsageStatus())
      return;

    long previousTimestamp = Config.getAgpsTimestamp();
    long currentTimestamp = System.currentTimeMillis();
    if (previousTimestamp + AGPS_EXPIRATION_TIME_MS > currentTimestamp)
    {
      Logger.d(TAG, "A-GPS should be up to date");
      return;
    }

    Logger.d(TAG, "Requesting new A-GPS data");
    Config.setAgpsTimestamp(currentTimestamp);
    final LocationManager manager = (LocationManager) mContext.getSystemService(Context.LOCATION_SERVICE);
    manager.sendExtraCommand(LocationManager.GPS_PROVIDER, "force_xtra_injection", null);
    manager.sendExtraCommand(LocationManager.GPS_PROVIDER, "force_time_injection", null);
  }

  private void subscribeToGnssStatusUpdates()
  {
    // Subscribe to the low-level GNSS status to keep the green dot location indicator always firing.
    // https://github.com/organicmaps/organicmaps/issues/5999#issuecomment-1793713369
    if (!LocationUtils.checkFineLocationPermission(mContext))
      return;
    final LocationManager locationManager = (LocationManager) mContext.getSystemService(Context.LOCATION_SERVICE);
    LocationManagerCompat.registerGnssStatusCallback(locationManager, ContextCompat.getMainExecutor(mContext),
                                                     mGnssStatusCallback);
  }

  private void unsubscribeFromGnssStatusUpdates()
  {
    final LocationManager locationManager = (LocationManager) mContext.getSystemService(Context.LOCATION_SERVICE);
    LocationManagerCompat.unregisterGnssStatusCallback(locationManager, mGnssStatusCallback);
  }

  @UiThread
  public boolean isInFirstRun()
  {
    return mInFirstRun;
  }

  @UiThread
  public void onEnteredIntoFirstRun()
  {
    Logger.i(TAG);
    mInFirstRun = true;
  }

  @UiThread
  public void onExitFromFirstRun()
  {
    Logger.i(TAG);
    if (!mInFirstRun)
      throw new AssertionError("Must be called only after 'onEnteredIntoFirstRun' method!");

    mInFirstRun = false;

    // If there is a location we need just to pass it to the listeners, so that
    // my position state machine will be switched to the FOLLOW state.
    if (mSavedLocation != null)
    {
      notifyLocationUpdated();
      Logger.d(TAG, "Current location is available, so play the nice zoom animation");
      Framework.nativeRunFirstLaunchAnimation();
    }
  }
}
