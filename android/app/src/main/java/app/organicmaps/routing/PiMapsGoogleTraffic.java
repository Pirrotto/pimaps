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
import androidx.preference.PreferenceManager;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.log.Logger;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;

/**
 * PiMaps: live traffic from Google's public Maps web endpoints, the same way the Google Maps website asks for a
 * driving route while logged out (no key, no account). The congested stretches of Google's route are matched onto
 * PiMaps' own route in the core, so the line colours, the delay and the jam warnings use them.
 * <p>
 * This is not an official Google API: it can stop working whenever Google changes its site, and Google may block it.
 * It runs only while navigating and only when the user leaves "Traffico Google" on. Google sees the position and the
 * destination of each request, as with the website.
 */
public final class PiMapsGoogleTraffic
{
  private static final String TAG = PiMapsGoogleTraffic.class.getSimpleName();

  /**
   * On only after the user accepted the explanation dialog (Settings > Navigation). The key changed when the
   * consent dialog was introduced, so nobody keeps an old "on" without having accepted it.
   */
  public static final String PREF_ENABLED = "pref_pimaps_google_traffic_consent";
  private static final String PREF_COUNT_DAY = "pimaps_google_count_day";
  private static final String PREF_COUNT = "pimaps_google_count";

  private static final long REFRESH_MS = 2 * 60_000;
  private static final long RETRY_AFTER_ERROR_MS = 5 * 60_000;
  /** A new destination (stop added, route changed) asks again at once. */
  private static final double DEST_CHANGE_M = 150;

  private static final String UA =
      "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36";
  private static final String SEC_CH_UA = "\"Google Chrome\";v=\"159\", \"Not/A)Brand\";v=\"8\", \"Chromium\";v=\"159\"";
  private static final String WARM_URL = "https://www.google.com/maps?hl=en&gl=us";
  private static final String REFERER = "https://www.google.com/maps/";
  private static final String DIRECTIONS_URL = "https://www.google.com/maps/preview/directions?authuser=0&hl=en&gl=us";
  /** Driving request; {OLAT},{OLNG} origin, {DLAT},{DLNG} destination, viewport centred on the trip. */
  private static final String DIRECTIONS_PB =
      "!1m4!3m2!3d{OLAT}!4d{OLNG}!6e2!1m4!3m2!3d{DLAT}!4d{DLNG}!6e2!3m12!1m3!1d24960.741896132306!2d{CLNG}!3d{CLAT}"
      + "!2m3!1f0.0!2f0.0!3f0.0!3m2!1i1024!2i768!4f13.1!6m56!1m5!18b1!30b1!31m1!1b1!34e1!2m4!5m1!6e2!20e3!39b1!6m27"
      + "!32i1!49b1!63m0!66b1!85b1!114b1!149b1!206b1!209b1!212b1!216b1!222b1!223b1!232b1!234b1!235b1!244b1!246b1"
      + "!250b1!253b1!260b1!266b1!270b1!273b1!279b1!281b1!291m0!10b1!12b1!13b1!14b1!16b1!17m1!3e1!20m5!1e0!2e3!5e2"
      + "!6b1!14b1!46m1!1b0!96b1!99b1!15i10142!20m28!1m6!1m2!1i0!2i0!2m2!1i530!2i768!1m6!1m2!1i974!2i0!2m2!1i1024"
      + "!2i768!1m6!1m2!1i0!2i0!2m2!1i1024!2i20!1m6!1m2!1i0!2i748!2m2!1i1024!2i768!27b1!40i783!47m2!8b1!10e2";

  // traffic::SpeedGroup values.
  private static final int GROUP_G1 = 1;
  private static final int GROUP_G2 = 2;
  private static final int GROUP_G3 = 3;
  private static final int GROUP_G5 = 5;

  private static final PiMapsGoogleTraffic sInstance = new PiMapsGoogleTraffic();

  private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
  private final Handler mMain = new Handler(Looper.getMainLooper());
  /** Cookies of the logged-out session (consent pre-accepted, then what Google sets). Worker thread only. */
  private final Map<String, String> mCookies = new LinkedHashMap<>();
  private boolean mWarmed;
  /** The session was already reset after the last trip (onNavigationEnded); false again at the next request. */
  private boolean mSessionCleared = true;

  @Nullable
  private Context mAppContext;
  private boolean mBusy;
  private boolean mHasSpans;
  private long mNextFetchAt;
  private double mLastDestLat = Double.NaN;
  private double mLastDestLon = Double.NaN;
  @NonNull
  private volatile String mStatus = "";
  /** Google's own delay (in traffic minus usual time) of the last answer, and when it arrived. */
  private int mGoogleDelaySec = -1;
  private long mGoogleDelayAt;
  private static final long DELAY_FRESH_MS = 5 * 60_000;
  private static final String PREF_LAST_STATUS = "pimaps_google_last_status";
  // Robustness: after FAILS_TO_SUSPEND server errors in a row (HTTP 4xx/5xx, unreadable reply, captcha) Google is
  // suspended until local midnight; a new consent lifts it. Network errors (tunnel, no signal) do not count.
  private static final int FAILS_TO_SUSPEND = 3;
  private static final String PREF_FAILS = "pimaps_google_fails";
  private static final String PREF_SUSPENDED_UNTIL = "pimaps_google_suspended_until";
  private static final String PREF_SUSPEND_REASON = "pimaps_google_suspend_reason";

  /** Bumped when the user turns Google off: answers of requests still out are then thrown away. */
  private int mGeneration;

  private PiMapsGoogleTraffic() {}

  @NonNull
  public static PiMapsGoogleTraffic get()
  {
    return sInstance;
  }

  public static boolean isEnabled(@NonNull Context ctx)
  {
    return PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(PREF_ENABLED, false);
  }

  /** Suspended until local midnight after repeated server errors. */
  public static boolean isSuspended(@NonNull Context ctx)
  {
    return System.currentTimeMillis()
        < PreferenceManager.getDefaultSharedPreferences(ctx).getLong(PREF_SUSPENDED_UNTIL, 0);
  }

  /** A new consent: forget the errors and the suspension. */
  public static void resetSuspension(@NonNull Context ctx)
  {
    PreferenceManager.getDefaultSharedPreferences(ctx)
        .edit()
        .remove(PREF_FAILS)
        .remove(PREF_SUSPENDED_UNTIL)
        .remove(PREF_SUSPEND_REASON)
        .apply();
  }

  /** Counts a server error; the third in a row suspends Google until local midnight. */
  private static void countServerError(@NonNull Context ctx, @NonNull String reason)
  {
    final SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(ctx);
    final int fails = p.getInt(PREF_FAILS, 0) + 1;
    final SharedPreferences.Editor e = p.edit().putInt(PREF_FAILS, fails);
    if (fails >= FAILS_TO_SUSPEND)
    {
      final java.util.Calendar midnight = java.util.Calendar.getInstance();
      midnight.add(java.util.Calendar.DAY_OF_YEAR, 1);
      midnight.set(java.util.Calendar.HOUR_OF_DAY, 0);
      midnight.set(java.util.Calendar.MINUTE, 0);
      midnight.set(java.util.Calendar.SECOND, 0);
      midnight.set(java.util.Calendar.MILLISECOND, 0);
      e.putLong(PREF_SUSPENDED_UNTIL, midnight.getTimeInMillis())
          .putString(PREF_SUSPEND_REASON, reason)
          .putInt(PREF_FAILS, 0);
      Logger.i(TAG, "Google traffic suspended until midnight after " + fails + " errors (" + reason + ")");
    }
    e.apply();
  }

  /** Last result for the settings diagnostics line (survives restarts), empty before the first request. */
  @NonNull
  public String getStatus(@NonNull Context ctx)
  {
    final int n = getRequestsToday(ctx);
    final SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(ctx);
    if (isSuspended(ctx))
      return ctx.getString(app.organicmaps.R.string.pimaps_status_google,
                           ctx.getString(app.organicmaps.R.string.pimaps_status_google_suspended,
                                         p.getString(PREF_SUSPEND_REASON, "?")),
                           n);
    String last = mStatus;
    if (last.isEmpty())
      last = PreferenceManager.getDefaultSharedPreferences(ctx).getString(PREF_LAST_STATUS, "");
    if (last.isEmpty() && n == 0)
      return "";
    return ctx.getString(app.organicmaps.R.string.pimaps_status_google, last.isEmpty() ? "-" : last, n);
  }

  /**
   * Delay to show for the trip. Google's figure is used when it is fresh and the trip has no intermediate stops
   * (Google is asked for the direct trip); otherwise PiMaps' own estimate from the route colours.
   */
  @MainThread
  public int effectiveDelaySec(int ownDelaySec, boolean hasIntermediateStops)
  {
    if (hasIntermediateStops || mGoogleDelaySec < 0
        || SystemClock.elapsedRealtime() - mGoogleDelayAt > DELAY_FRESH_MS)
      return ownDelaySec;
    return mGoogleDelaySec;
  }

  /** Called on every location update while navigating. */
  @MainThread
  public void onLocation(@NonNull Context ctx, @NonNull Location location)
  {
    final RoutingController rc = RoutingController.get();
    if (!rc.isNavigating())
    {
      onNavigationEnded();
      return;
    }
    if (!isEnabled(ctx) || isSuspended(ctx))
    {
      // Off, or suspended after repeated errors: no requests, the route uses TomTom only.
      clear();
      return;
    }
    final MapObject end = rc.getEndPoint();
    if (end == null || mBusy)
      return;

    final long now = SystemClock.elapsedRealtime();
    boolean destChanged = Double.isNaN(mLastDestLat);
    if (!destChanged)
    {
      final float[] d = new float[1];
      Location.distanceBetween(mLastDestLat, mLastDestLon, end.getLat(), end.getLon(), d);
      destChanged = d[0] > DEST_CHANGE_M;
    }
    if (!destChanged && now < mNextFetchAt)
      return;

    mBusy = true;
    mSessionCleared = false;
    mAppContext = ctx.getApplicationContext();
    mLastDestLat = end.getLat();
    mLastDestLon = end.getLon();
    final double oLat = location.getLatitude();
    final double oLon = location.getLongitude();
    final double dLat = end.getLat();
    final double dLon = end.getLon();
    final Context app = ctx.getApplicationContext();
    final int generation = mGeneration;
    mExecutor.execute(() -> {
      final Result r = fetch(app, oLat, oLon, dLat, dLon);
      r.generation = generation;
      mMain.post(() -> onResult(r));
    });
  }

  /**
   * The user switched Google off: no more requests, the session cookies (consent included) are dropped, answers
   * still on their way are ignored and the route goes back to TomTom alone. Turning it on asks for consent again.
   */
  @MainThread
  public void revoke()
  {
    mGeneration++;
    mBusy = false;
    mStatus = "";
    clear();
    mExecutor.execute(() -> {
      mCookies.clear();
      mWarmed = false;
    });
  }

  /**
   * Navigation ended: forget the spans and start the next trip as a new session (no cookies, not warmed), so two
   * trips cannot be linked through the session.
   */
  @MainThread
  public void onNavigationEnded()
  {
    // Once per trip: location updates outside navigation must not queue work again and again.
    if (mSessionCleared)
      return;
    mSessionCleared = true;
    clear();
    mExecutor.execute(() -> {
      mCookies.clear();
      mWarmed = false;
    });
  }

  /** Navigation ended or the option was switched off: forget the spans so the route shows map traffic only. */
  @MainThread
  public void clear()
  {
    mGoogleDelaySec = -1;
    mLastDestLat = Double.NaN;
    mLastDestLon = Double.NaN;
    mNextFetchAt = 0;
    if (mHasSpans)
    {
      mHasSpans = false;
      Framework.nativeSetExternalTraffic(new double[0], new int[0], new int[0], false);
    }
  }

  @MainThread
  private void onResult(@NonNull Result r)
  {
    // Switched off (or off and on again) while this request was out: drop it.
    if (r.generation != mGeneration || mAppContext == null || !isEnabled(mAppContext))
      return;
    mBusy = false;
    // The log keeps the technical line; the settings show a localized one with the time of the answer.
    if (mAppContext != null)
    {
      final String time = new java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(new java.util.Date());
      mStatus = r.ok ? mAppContext.getString(app.organicmaps.R.string.pimaps_status_google_ok, time, r.slowStretches,
                                             Math.round(Math.max(0, r.delaySec) / 60f))
                     : mAppContext.getString(app.organicmaps.R.string.pimaps_status_google_error, time, r.status);
    }
    if (!mStatus.isEmpty() && mAppContext != null)
      PreferenceManager.getDefaultSharedPreferences(mAppContext).edit().putString(PREF_LAST_STATUS, mStatus).apply();
    if (r.ok)
      PreferenceManager.getDefaultSharedPreferences(mAppContext).edit().remove(PREF_FAILS).apply();
    else if (r.serverError)
      countServerError(mAppContext, r.status);
    if (r.ok)
    {
      mGoogleDelaySec = r.delaySec;
      mGoogleDelayAt = SystemClock.elapsedRealtime();
    }
    // One line per request so a shared log shows whether Google answers (no coordinates are logged).
    Logger.i(TAG, "Google traffic: " + (r.ok ? "" : "failed, ") + r.status);
    mNextFetchAt = SystemClock.elapsedRealtime() + (r.ok ? REFRESH_MS : RETRY_AFTER_ERROR_MS);
    // Navigation may have stopped while the request was out.
    if (!RoutingController.get().isNavigating())
      return;
    if (!r.ok)
    {
      // Google is the main source; when its last good answer is too old, TomTom takes over on the whole route.
      if (mHasSpans && SystemClock.elapsedRealtime() - mGoogleDelayAt > DELAY_FRESH_MS)
      {
        mHasSpans = false;
        mGoogleDelaySec = -1;
        Framework.nativeSetExternalTraffic(new double[0], new int[0], new int[0], false);
        Logger.i(TAG, "Google traffic stale: TomTom is used on the whole route");
      }
      return;
    }
    Framework.nativeSetExternalTraffic(r.latLons, r.counts, r.groups, true /* primary */);
    mHasSpans = r.counts.length > 0;
  }

  private static final class Result
  {
    boolean ok;
    /** HTTP 4xx/5xx, unreadable reply or captcha: counts towards the suspension (network errors do not). */
    boolean serverError;
    int generation;
    int delaySec = -1;
    int slowStretches;
    @NonNull
    String status = "";
    @NonNull
    double[] latLons = new double[0];
    @NonNull
    int[] counts = new int[0];
    @NonNull
    int[] groups = new int[0];
  }

  @NonNull
  private Result fetch(@NonNull Context ctx, double oLat, double oLon, double dLat, double dLon)
  {
    return fetch(ctx, oLat, oLon, dLat, dLon, null);
  }

  /**
   * PiMaps (alternative routes): one request for route option |index| of the preview, from its first to its last
   * point, through |via| (lat, lon) when given, so Google answers for that way. Only with Google on, accepted and
   * not suspended; errors count towards the suspension like the others.
   */
  @MainThread
  public void fetchForRouteOption(@NonNull Context ctx, int index, @NonNull double[] points, @Nullable double[] via)
  {
    if (!isEnabled(ctx) || isSuspended(ctx) || points.length < 4)
      return;
    final Context app = ctx.getApplicationContext();
    mAppContext = app;
    final int generation = mGeneration;
    final int n = points.length;
    mExecutor.execute(() -> {
      final Result r = fetch(app, points[0], points[1], points[n - 2], points[n - 1], via);
      r.generation = generation;
      mMain.post(() -> onRouteOptionResult(index, r));
    });
  }

  @MainThread
  private void onRouteOptionResult(int index, @NonNull Result r)
  {
    if (r.generation != mGeneration || mAppContext == null || !isEnabled(mAppContext))
      return;
    Logger.i(TAG, "Google traffic for route option " + index + ": " + (r.ok ? "" : "failed, ") + r.status);
    if (r.ok)
      PreferenceManager.getDefaultSharedPreferences(mAppContext).edit().remove(PREF_FAILS).apply();
    else if (r.serverError)
      countServerError(mAppContext, r.status);
    if (r.ok && !RoutingController.get().isNavigating())
      Framework.nativeSetRouteOptionTraffic(index, r.latLons, r.counts, r.groups);
  }

  @NonNull
  private Result fetch(@NonNull Context ctx, double oLat, double oLon, double dLat, double dLon,
                       @Nullable double[] via)
  {
    final Result r = new Result();
    try
    {
      // Only reached when the user has accepted: the cookies say the consent page was answered, as a browser
      // that accepted it would.
      if (mCookies.isEmpty())
      {
        mCookies.put("SOCS", "CAESHAgBEhIaAB");
        mCookies.put("CONSENT", "YES+");
      }
      if (!mWarmed)
      {
        // Like a browser opening maps.google.com first: picks up the session cookies the data requests expect.
        request(ctx, WARM_URL, true);
        mWarmed = true;
      }
      // A via point is one more waypoint between origin and destination.
      final String template = via == null || via.length < 2
                                ? DIRECTIONS_PB
                                : DIRECTIONS_PB.replace("!6e2!1m4!3m2!3d{DLAT}",
                                                        "!6e2!1m4!3m2!3d" + fmt(via[0]) + "!4d" + fmt(via[1])
                                                            + "!6e2!1m4!3m2!3d{DLAT}");
      final String pb = template.replace("{OLAT}", fmt(oLat))
                            .replace("{OLNG}", fmt(oLon))
                            .replace("{DLAT}", fmt(dLat))
                            .replace("{DLNG}", fmt(dLon))
                            .replace("{CLAT}", fmt((oLat + dLat) / 2))
                            .replace("{CLNG}", fmt((oLon + dLon) / 2));
      final Response resp = request(ctx, DIRECTIONS_URL + "&pb=" + URLEncoder.encode(pb, "UTF-8"), false);
      if (resp.code != 200)
      {
        // A refused session is often fixed by a fresh one.
        mWarmed = false;
        r.status = "HTTP " + resp.code;
        r.serverError = resp.code >= 400;
        return r;
      }
      if (resp.body.contains("/sorry/") || resp.body.toLowerCase(Locale.ROOT).contains("captcha"))
      {
        mWarmed = false;
        r.status = "captcha";
        r.serverError = true;
        return r;
      }
      try
      {
        parse(stripGuard(resp.body), r);
      }
      catch (Exception e)
      {
        r.status = "unreadable reply";
        r.serverError = true;
        return r;
      }
      r.ok = true;
    }
    catch (Exception e)
    {
      // Connection problems (tunnel, no signal): not Google's fault, not counted.
      Logger.w(TAG, "Google traffic failed: " + e.getClass().getSimpleName());
      r.status = e.getClass().getSimpleName();
    }
    return r;
  }

  /**
   * Reads the first route of a directions reply: the geometry ({@code root[0][7][0]}, E7 latitude and longitude
   * deltas, first value absolute), times ({@code route[0][3][0]} typical, {@code route[0][10][0][0]} in traffic) and
   * congested stretches ({@code route[3][5][0]}, each {@code [level, startMetres, lengthMetres]} along that geometry).
   */
  private static void parse(@NonNull String json, @NonNull Result r) throws Exception
  {
    final JSONArray root = new JSONArray(json);
    final JSONArray routes = root.getJSONArray(0).getJSONArray(1);
    final JSONArray route = routes.getJSONArray(0);
    final JSONArray geom = root.getJSONArray(0).getJSONArray(7).getJSONArray(0);
    final JSONArray dLat = geom.getJSONArray(0);
    final JSONArray dLon = geom.getJSONArray(1);
    final int n = Math.min(dLat.length(), dLon.length());
    if (n < 2)
      throw new IllegalStateException("no geometry");
    final double[] lat = new double[n];
    final double[] lon = new double[n];
    final double[] along = new double[n];
    long la = 0, lo = 0;
    for (int i = 0; i < n; i++)
    {
      la += dLat.getLong(i);
      lo += dLon.getLong(i);
      lat[i] = la / 1e7;
      lon[i] = lo / 1e7;
      if (i > 0)
        along[i] = along[i - 1] + distance(lat[i - 1], lon[i - 1], lat[i], lon[i]);
    }

    final JSONArray summary = route.getJSONArray(0);
    final double typical = summary.optJSONArray(3) != null ? summary.getJSONArray(3).optDouble(0, 0) : 0;
    double inTraffic = typical;
    final JSONArray live = summary.optJSONArray(10);
    if (live != null && live.optJSONArray(0) != null)
      inTraffic = live.getJSONArray(0).optDouble(0, typical);

    final List<Double> coords = new ArrayList<>();
    final List<Integer> counts = new ArrayList<>();
    final List<Integer> groups = new ArrayList<>();
    // Google's whole route as free flow first: where PiMaps' route follows it, Google's answer replaces TomTom
    // (the congested stretches below then override it). Points closer than 25 m are dropped to keep it light.
    int coverage = 0;
    double lastLat = Double.NaN, lastLon = Double.NaN;
    for (int i = 0; i < n; i++)
    {
      if (i > 0 && i < n - 1 && distance(lastLat, lastLon, lat[i], lon[i]) < 25)
        continue;
      coords.add(lat[i]);
      coords.add(lon[i]);
      lastLat = lat[i];
      lastLon = lon[i];
      coverage++;
    }
    counts.add(coverage);
    groups.add(GROUP_G5);
    final JSONArray block = route.optJSONArray(3);
    final JSONArray spans = block != null && block.optJSONArray(5) != null ? block.getJSONArray(5).optJSONArray(0) : null;
    if (spans != null)
    {
      for (int s = 0; s < spans.length(); s++)
      {
        final JSONArray span = spans.optJSONArray(s);
        if (span == null)
          continue;
        final int level = span.optInt(0, 0);
        final double start = span.optDouble(1, -1);
        final double len = span.optDouble(2, 0);
        if (level < 1 || start < 0 || len <= 0)
          continue;
        final int before = coords.size();
        cut(lat, lon, along, start, start + len, coords);
        final int pts = (coords.size() - before) / 2;
        if (pts < 2)
        {
          while (coords.size() > before)
            coords.remove(coords.size() - 1);
          continue;
        }
        counts.add(pts);
        groups.add(level == 1 ? GROUP_G3 : level == 2 ? GROUP_G2 : GROUP_G1);
      }
    }

    r.latLons = new double[coords.size()];
    for (int i = 0; i < coords.size(); i++)
      r.latLons[i] = coords.get(i);
    r.counts = new int[counts.size()];
    r.groups = new int[groups.size()];
    for (int i = 0; i < counts.size(); i++)
    {
      r.counts[i] = counts.get(i);
      r.groups[i] = groups.get(i);
    }
    r.delaySec = (int) Math.round(Math.max(0, inTraffic - typical));
    final long delayMin = Math.round(r.delaySec / 60.0);
    r.slowStretches = counts.size() - 1;
    r.status = String.format(Locale.US, "HTTP 200, %d slow stretches, +%d min", r.slowStretches, delayMin);
  }

  /** Appends the part of the polyline between {@code from} and {@code to} metres as lat,lon pairs. */
  private static void cut(@NonNull double[] lat, @NonNull double[] lon, @NonNull double[] along, double from, double to,
                          @NonNull List<Double> out)
  {
    final int n = lat.length;
    to = Math.min(to, along[n - 1]);
    if (from >= to)
      return;
    boolean started = false;
    for (int i = 1; i < n; i++)
    {
      final double a = along[i - 1];
      final double b = along[i];
      if (b < from)
        continue;
      if (a >= to)
        break;
      final double segLen = b - a;
      if (!started)
      {
        final double t = segLen > 0 ? Math.min(1, Math.max(0, (from - a) / segLen)) : 0;
        out.add(lat[i - 1] + (lat[i] - lat[i - 1]) * t);
        out.add(lon[i - 1] + (lon[i] - lon[i - 1]) * t);
        started = true;
      }
      if (b <= to)
      {
        out.add(lat[i]);
        out.add(lon[i]);
      }
      else
      {
        final double t = segLen > 0 ? (to - a) / segLen : 1;
        out.add(lat[i - 1] + (lat[i] - lat[i - 1]) * t);
        out.add(lon[i - 1] + (lon[i] - lon[i - 1]) * t);
        break;
      }
    }
  }

  private static final class Response
  {
    int code;
    @NonNull
    String body = "";
  }

  @NonNull
  private Response request(@NonNull Context ctx, @NonNull String url, boolean document) throws Exception
  {
    HttpURLConnection conn = null;
    try
    {
      conn = (HttpURLConnection) new URL(url).openConnection();
      conn.setConnectTimeout(10_000);
      conn.setReadTimeout(15_000);
      conn.setInstanceFollowRedirects(true);
      conn.setRequestProperty("User-Agent", UA);
      conn.setRequestProperty("Accept-Language", acceptLanguage());
      conn.setRequestProperty("Sec-CH-UA", SEC_CH_UA);
      conn.setRequestProperty("Sec-CH-UA-Mobile", "?0");
      conn.setRequestProperty("Sec-CH-UA-Platform", "\"Windows\"");
      if (document)
      {
        conn.setRequestProperty("Accept",
                                "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8");
        conn.setRequestProperty("Sec-Fetch-Dest", "document");
        conn.setRequestProperty("Sec-Fetch-Mode", "navigate");
        conn.setRequestProperty("Sec-Fetch-Site", "none");
      }
      else
      {
        conn.setRequestProperty("Accept", "*/*");
        conn.setRequestProperty("Sec-Fetch-Dest", "empty");
        conn.setRequestProperty("Sec-Fetch-Mode", "cors");
        conn.setRequestProperty("Sec-Fetch-Site", "same-origin");
        conn.setRequestProperty("Referer", REFERER);
        conn.setRequestProperty("Downlink", "10");
        conn.setRequestProperty("RTT", "50");
      }
      conn.setRequestProperty("Cookie", cookieHeader());
      countRequest(ctx);
      final Response resp = new Response();
      resp.code = conn.getResponseCode();
      keepCookies(conn);
      if (resp.code == 200)
        resp.body = readAll(conn.getInputStream());
      return resp;
    }
    finally
    {
      if (conn != null)
        conn.disconnect();
    }
  }

  @NonNull
  private String cookieHeader()
  {
    final StringBuilder sb = new StringBuilder();
    for (Map.Entry<String, String> e : mCookies.entrySet())
    {
      if (sb.length() > 0)
        sb.append("; ");
      sb.append(e.getKey()).append('=').append(e.getValue());
    }
    return sb.toString();
  }

  private void keepCookies(@NonNull HttpURLConnection conn)
  {
    final List<String> set = conn.getHeaderFields().get("Set-Cookie");
    if (set == null)
      return;
    for (String c : set)
    {
      final int semi = c.indexOf(';');
      final String pair = semi >= 0 ? c.substring(0, semi) : c;
      final int eq = pair.indexOf('=');
      if (eq <= 0)
        continue;
      final String name = pair.substring(0, eq).trim();
      final String value = pair.substring(eq + 1).trim();
      // Never trade the accepted consent for a pending one.
      if (name.equals("CONSENT") && !value.startsWith("YES"))
        continue;
      mCookies.put(name, value);
    }
  }

  @NonNull
  private static String acceptLanguage()
  {
    final Locale l = Locale.getDefault();
    final String tag = l.toLanguageTag();
    if (l.getLanguage().equals("en"))
      return tag + ",en;q=0.9";
    return tag + "," + l.getLanguage() + ";q=0.9,en-US;q=0.8,en;q=0.7";
  }

  /** Google's replies start with an anti-hijacking prefix before the JSON. */
  @NonNull
  private static String stripGuard(@NonNull String body)
  {
    String t = body;
    if (t.startsWith(")]}'"))
      t = t.substring(4);
    int i = 0;
    while (i < t.length() && (t.charAt(i) == '\n' || t.charAt(i) == '\r' || t.charAt(i) == ',' || t.charAt(i) == ' '))
      i++;
    return t.substring(i);
  }

  @NonNull
  private static String fmt(double v)
  {
    // PiMaps: 4 decimals (~11 m) are enough for a route and say less about where exactly the user is.
    return String.format(Locale.US, "%.4f", v);
  }

  private static double distance(double lat1, double lon1, double lat2, double lon2)
  {
    final double r = 6371000.0;
    final double p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
    final double dp = p2 - p1, dl = Math.toRadians(lon2 - lon1);
    final double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
    return 2 * r * Math.asin(Math.min(1, Math.sqrt(a)));
  }

  @NonNull
  private static String readAll(@NonNull InputStream in) throws Exception
  {
    try (InputStream is = in; ByteArrayOutputStream out = new ByteArrayOutputStream())
    {
      final byte[] buf = new byte[16384];
      int k;
      while ((k = is.read(buf)) > 0)
        out.write(buf, 0, k);
      return out.toString("UTF-8");
    }
  }

  private static synchronized void countRequest(@NonNull Context ctx)
  {
    final SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(ctx);
    final long day = System.currentTimeMillis() / 86_400_000L;
    final int n = p.getLong(PREF_COUNT_DAY, -1) == day ? p.getInt(PREF_COUNT, 0) : 0;
    p.edit().putLong(PREF_COUNT_DAY, day).putInt(PREF_COUNT, n + 1).apply();
  }

  private static int getRequestsToday(@NonNull Context ctx)
  {
    final SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(ctx);
    final long day = System.currentTimeMillis() / 86_400_000L;
    return p.getLong(PREF_COUNT_DAY, -1) == day ? p.getInt(PREF_COUNT, 0) : 0;
  }
}
