package app.organicmaps.routing;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.DrawableRes;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.maplayer.traffic.TrafficManager;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.log.Logger;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * PiMaps: road incidents shown on the map, announced by voice and as a popup when they lie on the route ahead.
 * Sources: TomTom Traffic Incidents (with the user's own TomTom key) and the user's own reports, which are kept
 * on this phone only.
 */
public final class PiMapsIncidents
{
  private static final String TAG = PiMapsIncidents.class.getSimpleName();

  // Must match pimaps::IncidentKind in libs/map/pimaps_incidents.hpp.
  public static final int KIND_ACCIDENT = 0;
  public static final int KIND_ROADWORKS = 1;
  public static final int KIND_CLOSED = 2;
  public static final int KIND_HAZARD = 3;
  public static final int KIND_POLICE = 4;
  public static final int KIND_CAMERA = 5;
  public static final int KIND_JAM = 6;

  /** Kinds the user can report, in menu order. */
  public static final int[] REPORTABLE = {KIND_POLICE, KIND_ACCIDENT, KIND_HAZARD, KIND_ROADWORKS, KIND_CAMERA,
                                          KIND_CLOSED};

  private static final long REFRESH_MS = 5 * 60_000;
  private static final double REFRESH_MOVE_M = 8000;
  private static final double HALF_LAT_DEG = 0.12;  // about 13 km
  private static final double ALERT_DISTANCE_M = 800;
  /** Incidents farther than this in a straight line are skipped before any route maths. */
  private static final double PREFILTER_M = 1200;
  /** Re-check the country for enforcement warnings after moving this far. */
  private static final double COUNTRY_RECHECK_M = 2000;
  private static final String BASE_CLASSIC = "https://api.tomtom.com/traffic/services/5/incidentDetails?";
  private static final String BASE_ORBIS = "https://api.tomtom.com/maps/orbis/traffic/incidentDetails?apiVersion=1&";
  private static final int MAX_TOMTOM = 80;
  private static final String PREFS = "pimaps_reports";
  private static final String PREFS_KEY = "reports";

  public static final class Incident
  {
    @NonNull
    public final String id;
    public final double lat;
    public final double lon;
    public final int kind;
    @NonNull
    public final String description;
    public final long expiresAtMs;  // wall clock; 0 = from TomTom (no own expiry)
    public final boolean mine;
    /** Direction of travel the incident applies to, degrees from north; NaN when unknown. */
    public final double headingDeg;
    /**
     * Points along a TomTom line (its start, then 30, 60 and 100 m in), each as lat, lon, heading, metres in; null
     * for points and lines shorter than 30 m.
     */
    @Nullable
    final double[] line;
    /** TomTom's magnitudeOfDelay (0 unknown, 1 minor, 2 moderate, 3 major, 4 undefined), -1 for own reports. */
    final int magnitude;

    Incident(@NonNull String id, double lat, double lon, int kind, @NonNull String description, long expiresAtMs,
             boolean mine)
    {
      this(id, lat, lon, kind, description, expiresAtMs, mine, Double.NaN);
    }

    Incident(@NonNull String id, double lat, double lon, int kind, @NonNull String description, long expiresAtMs,
             boolean mine, double headingDeg)
    {
      this(id, lat, lon, kind, description, expiresAtMs, mine, headingDeg, null, -1);
    }

    Incident(@NonNull String id, double lat, double lon, int kind, @NonNull String description, long expiresAtMs,
             boolean mine, double headingDeg, @Nullable double[] line, int magnitude)
    {
      this.line = line;
      this.magnitude = magnitude;
      this.headingDeg = headingDeg;
      this.id = id;
      this.lat = lat;
      this.lon = lon;
      this.kind = kind;
      this.description = description;
      this.expiresAtMs = expiresAtMs;
      this.mine = mine;
    }
  }

  public interface Listener
  {
    /** Main thread. */
    void onIncidentAhead(@NonNull Incident incident, int distanceM);
  }

  private static final PiMapsIncidents INSTANCE = new PiMapsIncidents();

  @NonNull
  public static PiMapsIncidents get()
  {
    return INSTANCE;
  }

  private final Handler mMain = new Handler(Looper.getMainLooper());
  private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
  private final List<Listener> mListeners = new CopyOnWriteArrayList<>();
  private List<Incident> mTomTom = new ArrayList<>();
  private final List<Incident> mMine = new ArrayList<>();
  private final Set<String> mAnnounced = new HashSet<>();
  // PiMaps: incidents already logged as discarded (see logDiscarded).
  private final Set<String> mDiscardLogged = new HashSet<>();
  private boolean mMineLoaded;
  @Nullable
  private Context mAppContext;
  private boolean mFetching;
  /** Drops the TomTom incidents as soon as the traffic layer is switched off. */
  private final Runnable mTrafficToggled = () -> {
    if (!isTrafficOn())
      clearTomTom();
  };
  private boolean mTrafficListenerAdded;
  private long mLastFetchMs = -REFRESH_MS;
  @Nullable
  private Location mLastFetchCenter;
  @Nullable
  private Location mLastLocation;
  // Enforcement (police / speed camera) country check cache.
  @Nullable
  private Location mCountryCheckedAt;
  private boolean mEnforcementProhibitedHere = true;
  // TomTom endpoint memory: per key, which endpoint works, or that the key is refused by both.
  @Nullable
  private volatile String mWorkingKey;
  @Nullable
  private volatile String mWorkingBase;
  @Nullable
  private volatile String mDeniedKey;
  // Requests sent today (shown in the traffic diagnostics).
  private volatile int mRequestsToday;
  private volatile long mRequestsDay;

  private PiMapsIncidents() {}

  public void addListener(@NonNull Listener listener)
  {
    if (!mListeners.contains(listener))
      mListeners.add(listener);
  }

  public void removeListener(@NonNull Listener listener)
  {
    mListeners.remove(listener);
  }

  // ---------------------------------------------------------------- refresh

  /** Call with fresh locations (navigation) or once when the map opens. Cheap when nothing needs doing. */
  @MainThread
  public void onLocation(@NonNull Context context, @Nullable Location location)
  {
    mAppContext = context.getApplicationContext();
    loadMine(context);
    if (location == null || !coreReady(context))
      return;
    mLastLocation = new Location(location);
    if (!mTrafficListenerAdded)
    {
      TrafficManager.INSTANCE.addEnabledListener(mTrafficToggled);
      mTrafficListenerAdded = true;
    }
    // Traffic off: nothing is downloaded from TomTom, only the user's own reports are shown.
    if (!isTrafficOn())
    {
      clearTomTom();
      return;
    }
    // "Traffic only while navigating": no incident downloads outside navigation either.
    if (TrafficManager.INSTANCE.isOnlyInNavigation() && !RoutingController.get().isNavigating())
    {
      pushMarks();
      return;
    }
    final long now = SystemClock.elapsedRealtime();
    final boolean moved = mLastFetchCenter == null || mLastFetchCenter.distanceTo(location) > REFRESH_MOVE_M;
    if (mFetching || (!moved && now - mLastFetchMs < REFRESH_MS))
      return;
    final String key;
    try
    {
      key = TrafficManager.INSTANCE.getApiKey();
    }
    catch (Throwable e)
    {
      return;  // core not ready yet
    }
    if (key == null || key.isEmpty())
    {
      pushMarks();
      return;
    }
    mFetching = true;
    mLastFetchMs = now;
    mLastFetchCenter = new Location(location);
    final double lat = location.getLatitude();
    final double lon = location.getLongitude();
    final String lang = tomTomLanguage(Locale.getDefault());
    mExecutor.execute(() -> {
      final List<Incident> result = fetchTomTom(key, lat, lon, lang);
      mMain.post(() -> {
        mFetching = false;
        // Switched off meanwhile: the answer is dropped.
        if (result != null && isTrafficOn())
          mTomTom = result;
        pushMarks();
      });
    });
  }

  private static boolean isTrafficOn()
  {
    try
    {
      return TrafficManager.INSTANCE.isEnabled();
    }
    catch (Throwable e)
    {
      return false;  // not initialized yet
    }
  }

  /** Forgets the TomTom incidents (and when they were fetched); the user's own reports stay on the map. */
  @MainThread
  private void clearTomTom()
  {
    mTomTom = new ArrayList<>();
    mLastFetchCenter = null;
    mLastFetchMs = -REFRESH_MS;
    pushMarks();
  }

  private static boolean coreReady(@NonNull Context context)
  {
    try
    {
      return app.organicmaps.MwmApplication.from(context).getOrganicMaps().arePlatformAndCoreInitialized();
    }
    catch (Throwable e)
    {
      return false;
    }
  }

  /** Worker thread. Classic Traffic API first, then Orbis; the working endpoint is remembered per key. */
  @Nullable
  private List<Incident> fetchTomTom(@NonNull String key, double lat, double lon, @NonNull String lang)
  {
    if (key.equals(mDeniedKey))
      return null;  // both endpoints refused this key: wait for a new one
    if (!key.equals(mWorkingKey))
    {
      mWorkingKey = key;
      mWorkingBase = null;
    }
    final String[] bases = mWorkingBase != null ? new String[] {mWorkingBase} : new String[] {BASE_CLASSIC, BASE_ORBIS};
    boolean allDenied = true;
    for (String base : bases)
    {
      final int[] code = new int[1];
      final List<Incident> r = fetchTomTom(key, lat, lon, lang, base, code);
      if (r != null)
      {
        mWorkingBase = base;
        return r;
      }
      if (code[0] < 0)
        return null;  // network error: try again next cycle, same endpoint, no fallback
      allDenied &= code[0] == 401 || code[0] == 403;
      if (code[0] != 400 && code[0] != 401 && code[0] != 403 && code[0] != 404)
        return null;  // server-side error (5xx, 429): not an endpoint problem
    }
    if (allDenied && bases.length == 2)
      mDeniedKey = key;
    return null;
  }

  private static final String PREF_COUNT_DAY = "pimaps_incident_count_day";
  private static final String PREF_COUNT = "pimaps_incident_count";

  /** Counts a TomTom incident request; kept across app restarts so "today" really means today. */
  private synchronized void countRequest()
  {
    // PiMaps: also in the daily total of TomTom requests (Settings, key row).
    app.organicmaps.sdk.maplayer.traffic.TrafficManager.INSTANCE.countRequests(1);
    final long day = System.currentTimeMillis() / 86_400_000L;
    if (day != mRequestsDay)
    {
      mRequestsDay = day;
      mRequestsToday = 0;
      final Context ctx = mAppContext;
      if (ctx != null)
      {
        final SharedPreferences p = androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx);
        if (p.getLong(PREF_COUNT_DAY, -1) == day)
          mRequestsToday = p.getInt(PREF_COUNT, 0);
      }
    }
    mRequestsToday++;
    final Context ctx = mAppContext;
    if (ctx != null)
      androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx)
          .edit()
          .putLong(PREF_COUNT_DAY, day)
          .putInt(PREF_COUNT, mRequestsToday)
          .apply();
  }

  /** Incident requests sent today (UTC day), including before the last app restart. */
  public int getRequestsToday()
  {
    final long day = System.currentTimeMillis() / 86_400_000L;
    if (day == mRequestsDay)
      return mRequestsToday;
    final Context ctx = mAppContext;
    if (ctx == null)
      return 0;
    final SharedPreferences p = androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx);
    return p.getLong(PREF_COUNT_DAY, -1) == day ? p.getInt(PREF_COUNT, 0) : 0;
  }

  @Nullable
  private List<Incident> fetchTomTom(@NonNull String key, double lat, double lon, @NonNull String lang,
                                     @NonNull String base, @NonNull int[] outCode)
  {
    outCode[0] = -1;
    final double halfLon = HALF_LAT_DEG / Math.max(0.2, Math.cos(Math.toRadians(lat)));
    final String bbox = String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", lon - halfLon, lat - HALF_LAT_DEG,
                                      lon + halfLon, lat + HALF_LAT_DEG);
    final String fields =
        "{incidents{type,geometry{type,coordinates},properties{id,iconCategory,magnitudeOfDelay,events{description}}}}";
    HttpURLConnection conn = null;
    try
    {
      final String url = base + "key="
                       + URLEncoder.encode(key, "UTF-8") + "&bbox=" + bbox
                       + "&fields=" + URLEncoder.encode(fields, "UTF-8") + "&language=" + URLEncoder.encode(lang, "UTF-8")
                       + "&timeValidityFilter=present";
      conn = (HttpURLConnection) new URL(url).openConnection();
      conn.setConnectTimeout(10_000);
      conn.setReadTimeout(15_000);
      countRequest();
      final int code = conn.getResponseCode();
      outCode[0] = code;
      if (code != 200)
      {
        String err = "";
        try
        {
          if (conn.getErrorStream() != null)
            err = readAll(conn.getErrorStream());
        }
        catch (Exception ignored) {}
        Logger.w(TAG, "TomTom incidents HTTP " + code + " " + err.substring(0, Math.min(300, err.length())));
        return null;
      }
      final String body = readAll(conn.getInputStream());
      final JSONArray arr = new JSONObject(body).optJSONArray("incidents");
      final List<Incident> out = new ArrayList<>();
      if (arr == null)
        return out;
      for (int i = 0; i < arr.length(); i++)
      {
        final JSONObject inc = arr.optJSONObject(i);
        if (inc == null)
          continue;
        final JSONObject props = inc.optJSONObject("properties");
        final JSONObject geom = inc.optJSONObject("geometry");
        if (props == null || geom == null)
          continue;
        final int kind = kindFromTomTom(props.optInt("iconCategory", 0));
        if (kind < 0)
          continue;
        final double[] start = firstCoordinate(geom);
        if (start == null)
          continue;
        final double heading = lineHeading(geom);
        String description = "";
        final JSONArray events = props.optJSONArray("events");
        if (events != null && events.length() > 0 && events.optJSONObject(0) != null)
          description = events.optJSONObject(0).optString("description", "");
        final String id = "tt:" + props.optString("id", start[0] + "," + start[1]);
        out.add(new Incident(id, start[0], start[1], kind, description, 0, false, heading, linePoints(geom),
                             props.optInt("magnitudeOfDelay", 0)));
      }
      final int total = out.size();
      if (total > MAX_TOMTOM)
      {
        // PiMaps: TomTom's order is not by distance; keep the nearest ones, not the first ones in the reply.
        final double cosLat = Math.cos(Math.toRadians(lat));
        out.sort((a, b) -> Double.compare(flatDistanceSq(a, lat, lon, cosLat), flatDistanceSq(b, lat, lon, cosLat)));
        out.subList(MAX_TOMTOM, total).clear();
      }
      Logger.i(TAG, "TomTom incidents: " + out.size() + (total > out.size() ? " nearest of " + total : ""));
      return out;
    }
    catch (Exception e)
    {
      Logger.w(TAG, "TomTom incidents failed: " + e);
      if (outCode[0] == 200)
        outCode[0] = 500;  // bad body: not a network problem
      return null;
    }
    finally
    {
      if (conn != null)
        conn.disconnect();
    }
  }

  /** Squared distance in degrees of latitude, good enough to rank incidents a few km apart. */
  private static double flatDistanceSq(@NonNull Incident i, double lat, double lon, double cosLat)
  {
    final double dLat = i.lat - lat;
    final double dLon = (i.lon - lon) * cosLat;
    return dLat * dLat + dLon * dLon;
  }

  /** TomTom accepts only its own list of language tags (e.g. "it-IT", not "it-CH"). */
  @NonNull
  private static String tomTomLanguage(@NonNull Locale locale)
  {
    final String l = locale.getLanguage();
    final String[][] map = {{"it", "it-IT"}, {"de", "de-DE"}, {"fr", "fr-FR"}, {"es", "es-ES"}, {"pt", "pt-PT"},
                            {"nl", "nl-NL"}, {"pl", "pl-PL"}, {"cs", "cs-CZ"}, {"sk", "sk-SK"}, {"hu", "hu-HU"},
                            {"ro", "ro-RO"}, {"ru", "ru-RU"}, {"tr", "tr-TR"}, {"sv", "sv-SE"}, {"da", "da-DK"},
                            {"fi", "fi-FI"}, {"nb", "nb-NO"}, {"el", "el-GR"}};
    for (String[] m : map)
      if (m[0].equals(l))
        return m[1];
    return "en-GB";
  }

  /** TomTom iconCategory -> our kind, or -1 to skip (jams are already drawn as traffic colours). */
  private static int kindFromTomTom(int category)
  {
    switch (category)
    {
    case 1: return KIND_ACCIDENT;
    case 7:
    case 9: return KIND_ROADWORKS;
    case 8: return KIND_CLOSED;
    case 2:
    case 3:
    case 4:
    case 5:
    case 10:
    case 11:
    case 14: return KIND_HAZARD;
    default: return -1;
    }
  }

  /** {lat, lon} of the first point; TomTom gives [lon, lat]. */
  @Nullable
  private static double[] firstCoordinate(@NonNull JSONObject geom)
  {
    final JSONArray coords = geom.optJSONArray("coordinates");
    if (coords == null || coords.length() == 0)
      return null;
    final JSONArray first = coords.optJSONArray(0);
    if (first != null && first.length() >= 2)
      return new double[] {first.optDouble(1), first.optDouble(0)};
    if (coords.length() >= 2)
      return new double[] {coords.optDouble(1), coords.optDouble(0)};
    return null;
  }

  /** PiMaps: where along an incident line its points are checked against the route. */
  private static final double[] LINE_POINTS_IN_M = {0, 30, 60, 100};
  /** PiMaps: a point incident (no line) is on the route within this distance of it (was 40 m). */
  private static final double POINT_OFFSET_M = 20;
  /** PiMaps: incidents this close (straight line) but not on the route are logged once, without coordinates. */
  private static final double DISCARD_LOG_M = 150;

  /**
   * PiMaps: points of a LineString incident at {@link #LINE_POINTS_IN_M} from its start, each as lat, lon, heading
   * of the line there, metres in; null for points and lines shorter than 30 m (checked as points).
   */
  @Nullable
  private static double[] linePoints(@NonNull JSONObject geom)
  {
    if (!"LineString".equals(geom.optString("type")))
      return null;
    final JSONArray coords = geom.optJSONArray("coordinates");
    if (coords == null || coords.length() < 2)
      return null;
    final List<double[]> pts = new ArrayList<>();  // lat, lon
    for (int i = 0; i < coords.length(); i++)
    {
      final JSONArray c = coords.optJSONArray(i);
      if (c != null && c.length() >= 2)
        pts.add(new double[] {c.optDouble(1), c.optDouble(0)});
    }
    final double[] out = new double[4 * LINE_POINTS_IN_M.length];
    int found = 0;
    double walked = 0;
    final float[] r = new float[2];
    for (int i = 1; i < pts.size() && found < LINE_POINTS_IN_M.length; i++)
    {
      final double[] a = pts.get(i - 1);
      final double[] b = pts.get(i);
      Location.distanceBetween(a[0], a[1], b[0], b[1], r);
      final double len = r[0];
      if (len <= 0)
        continue;
      final double heading = (r[1] + 360) % 360;
      while (found < LINE_POINTS_IN_M.length && LINE_POINTS_IN_M[found] <= walked + len)
      {
        final double t = (LINE_POINTS_IN_M[found] - walked) / len;
        out[4 * found] = a[0] + (b[0] - a[0]) * t;
        out[4 * found + 1] = a[1] + (b[1] - a[1]) * t;
        out[4 * found + 2] = heading;
        out[4 * found + 3] = LINE_POINTS_IN_M[found];
        ++found;
      }
      walked += len;
    }
    if (found < 2)
      return null;
    return found == LINE_POINTS_IN_M.length ? out : java.util.Arrays.copyOf(out, 4 * found);
  }

  /**
   * Direction of a LineString incident (TomTom draws it in the driving direction it applies to), from its first
   * point to a point about 50 m further on; NaN for points or very short lines.
   */
  private static double lineHeading(@NonNull JSONObject geom)
  {
    if (!"LineString".equals(geom.optString("type")))
      return Double.NaN;
    final JSONArray coords = geom.optJSONArray("coordinates");
    if (coords == null || coords.length() < 2)
      return Double.NaN;
    final JSONArray a = coords.optJSONArray(0);
    if (a == null || a.length() < 2)
      return Double.NaN;
    final Location from = new Location("tt");
    from.setLatitude(a.optDouble(1));
    from.setLongitude(a.optDouble(0));
    for (int i = 1; i < coords.length(); i++)
    {
      final JSONArray b = coords.optJSONArray(i);
      if (b == null || b.length() < 2)
        continue;
      final Location to = new Location("tt");
      to.setLatitude(b.optDouble(1));
      to.setLongitude(b.optDouble(0));
      if (from.distanceTo(to) >= 50 || i == coords.length() - 1)
        return (from.bearingTo(to) + 360) % 360;
    }
    return Double.NaN;
  }

  @NonNull
  private static String readAll(@NonNull InputStream in) throws java.io.IOException
  {
    try (InputStream is = in)
    {
      final ByteArrayOutputStream bos = new ByteArrayOutputStream();
      final byte[] buf = new byte[16384];
      int n;
      while ((n = is.read(buf)) > 0)
        bos.write(buf, 0, n);
      return bos.toString(StandardCharsets.UTF_8.name());
    }
  }

  // ---------------------------------------------------------------- police / speed camera warnings

  public static boolean isEnforcementKind(int kind)
  {
    return kind == KIND_POLICE || kind == KIND_CAMERA;
  }

  /**
   * The single gate for every police / speed-camera feature (reports, voice, popup, map pins, and any future
   * speed-camera function): the user must have opted in, and the current country must allow it.
   */
  @MainThread
  public boolean isEnforcementAllowed(@NonNull Context context)
  {
    if (!androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).getBoolean(
            context.getString(R.string.pref_pimaps_enforcement_alerts), false))
      return false;
    final Location here = mLastLocation != null
                            ? mLastLocation
                            : app.organicmaps.MwmApplication.from(context).getLocationHelper().getSavedLocation();
    if (here == null || !coreReady(context))
      return false;  // unknown position: stay on the safe side
    if (mCountryCheckedAt == null || mCountryCheckedAt.distanceTo(here) > COUNTRY_RECHECK_M)
    {
      mEnforcementProhibitedHere = Framework.nativeIsEnforcementAlertProhibited(here.getLatitude(), here.getLongitude());
      mCountryCheckedAt = new Location(here);
    }
    return !mEnforcementProhibitedHere;
  }

  /** Kinds offered in the report menus right now. */
  @NonNull
  public int[] reportableKinds(@NonNull Context context)
  {
    final boolean enforcement = isEnforcementAllowed(context);
    final List<Integer> out = new ArrayList<>();
    for (int k : REPORTABLE)
      if (enforcement || !isEnforcementKind(k))
        out.add(k);
    final int[] arr = new int[out.size()];
    for (int i = 0; i < arr.length; i++)
      arr[i] = out.get(i);
    return arr;
  }

  // ---------------------------------------------------------------- map marks

  /** After a settings change (e.g. police / speed camera alerts switched on or off). */
  @MainThread
  public void refreshMarks()
  {
    pushMarks();
  }

  @MainThread
  private void pushMarks()
  {
    dropExpired();
    if (mAppContext == null || !coreReady(mAppContext))
      return;
    final List<Incident> all = new ArrayList<>(mTomTom);
    all.addAll(mMine);
    if (!isEnforcementAllowed(mAppContext))
      for (int i = all.size() - 1; i >= 0; i--)
        if (isEnforcementKind(all.get(i).kind))
          all.remove(i);
    final double[] lats = new double[all.size()];
    final double[] lons = new double[all.size()];
    final int[] kinds = new int[all.size()];
    final int[] magnitudes = new int[all.size()];
    for (int i = 0; i < all.size(); i++)
    {
      lats[i] = all.get(i).lat;
      lons[i] = all.get(i).lon;
      kinds[i] = all.get(i).kind;
      magnitudes[i] = all.get(i).magnitude;
    }
    try
    {
      Framework.nativeSetIncidents(lats, lons, kinds, magnitudes);
    }
    catch (Throwable e)
    {
      Logger.w(TAG, "Can't set incident marks: " + e);
    }
  }

  // ---------------------------------------------------------------- alerts

  /** Navigation only: voice + popup for incidents on the road ahead. */
  @MainThread
  public void checkAhead(@NonNull Context context, @Nullable Location location)
  {
    if (location == null)
      return;
    Incident best = null;
    double bestDist = Double.MAX_VALUE;
    final boolean enforcement = isEnforcementAllowed(context);
    final List<Incident> all = new ArrayList<>(mTomTom);
    all.addAll(mMine);
    final float[] dist = new float[1];
    for (Incident inc : all)
    {
      if (mAnnounced.contains(inc.id) || (!enforcement && isEnforcementKind(inc.kind))
          || !PiMapsAlertGate.isImportant(inc))
        continue;
      // Cheap straight-line filter first; the route maths only runs for nearby incidents.
      Location.distanceBetween(location.getLatitude(), location.getLongitude(), inc.lat, inc.lon, dist);
      if (dist[0] > PREFILTER_M)
        continue;
      final double d;
      if (inc.line != null)
      {
        // A line counts only where it runs along the route, not where it just starts next to it (dev-40: a closure
        // on the next exit of a roundabout announced as "road closed").
        final double[] r = Framework.nativeGetIncidentLineAheadOnRoute(inc.line, ALERT_DISTANCE_M + 200);
        d = r[0];
        if (d < 0)
          logDiscarded(inc, dist[0], (int) r[1] + " of " + inc.line.length / 4 + " line points on the route");
      }
      else
      {
        d = Framework.nativeGetDistanceAheadOnRoute(inc.lat, inc.lon,
                                                     Double.isNaN(inc.headingDeg) ? -1 : inc.headingDeg,
                                                     POINT_OFFSET_M, ALERT_DISTANCE_M + 200);
        if (d < 0)
          logDiscarded(inc, dist[0], "point not within " + (int) POINT_OFFSET_M + " m of the route ahead");
      }
      if (d < 0 || d > ALERT_DISTANCE_M)
        continue;
      if (d < 100)
      {
        // First seen when already on top of it (e.g. a report made where navigation starts): too late to warn.
        mAnnounced.add(inc.id);
        continue;
      }
      if (d < bestDist)
      {
        bestDist = d;
        best = inc;
      }
    }
    if (best == null)
      return;
    final int meters = Math.max(50, (int) (Math.round(bestDist / 50.0) * 50));
    // Spoken in the voice language.
    final String text = PiMapsVoiceText.get(context, R.string.pimaps_incident_alert,
                                            PiMapsVoiceText.get(context, titleRes(best.kind)), meters);
    // One alert at a time: if something more important was just said, try again on the next fix.
    if (!PiMapsAlertGate.speak(text, PiMapsAlertGate.priorityOf(best.kind)))
      return;
    mAnnounced.add(best.id);
    Logger.i(TAG, "Incident alert: " + text);
    for (Listener l : mListeners)
      l.onIncidentAhead(best, meters);
  }

  /** PiMaps: a nearby incident that is not on the route ahead, once per incident; no coordinates. */
  private void logDiscarded(@NonNull Incident inc, double straightM, @NonNull String why)
  {
    if (straightM > DISCARD_LOG_M || !mDiscardLogged.add(inc.id))
      return;
    Logger.d(TAG, "Incident discarded: kind " + inc.kind + ", " + Math.round(straightM) + " m away, " + why);
  }

  // ---------------------------------------------------------------- own reports

  @MainThread
  public boolean report(@NonNull Context context, int kind, @Nullable Location where)
  {
    mAppContext = context.getApplicationContext();
    loadMine(context);
    if (where == null)
      return false;
    if (isEnforcementKind(kind) && !isEnforcementAllowed(context))
      return false;
    final long expires = System.currentTimeMillis() + lifetimeMs(kind);
    final double heading = where.hasBearing() && where.getSpeed() > 2 ? where.getBearing() : Double.NaN;
    mMine.add(new Incident("me:" + UUID.randomUUID(), where.getLatitude(), where.getLongitude(), kind, "", expires,
                           true, heading));
    saveMine(context);
    pushMarks();
    return true;
  }

  /** The user's own reports that have not expired yet, newest first. */
  @MainThread
  @NonNull
  public List<Incident> getMyReports(@NonNull Context context)
  {
    mAppContext = context.getApplicationContext();
    loadMine(context);
    final long now = System.currentTimeMillis();
    final List<Incident> out = new ArrayList<>();
    for (int i = mMine.size() - 1; i >= 0; i--)
      if (mMine.get(i).expiresAtMs > now)
        out.add(mMine.get(i));
    return out;
  }

  @MainThread
  public void removeReport(@NonNull Context context, @NonNull String id)
  {
    mAppContext = context.getApplicationContext();
    loadMine(context);
    for (int i = mMine.size() - 1; i >= 0; i--)
      if (mMine.get(i).id.equals(id))
        mMine.remove(i);
    saveMine(context);
    pushMarks();
  }

  private static long lifetimeMs(int kind)
  {
    final long hour = 3_600_000L;
    switch (kind)
    {
    case KIND_POLICE:
    case KIND_CAMERA: return 2 * hour;
    case KIND_ACCIDENT: return 3 * hour;
    case KIND_HAZARD: return 6 * hour;
    case KIND_CLOSED: return 24 * hour;
    case KIND_ROADWORKS: return 7 * 24 * hour;
    default: return 2 * hour;
    }
  }

  private void dropExpired()
  {
    final long now = System.currentTimeMillis();
    for (int i = mMine.size() - 1; i >= 0; i--)
      if (mMine.get(i).expiresAtMs < now)
        mMine.remove(i);
  }

  private void loadMine(@NonNull Context context)
  {
    if (mMineLoaded)
      return;
    mMineLoaded = true;
    try
    {
      final String json = prefs(context).getString(PREFS_KEY, "[]");
      final JSONArray arr = new JSONArray(json);
      for (int i = 0; i < arr.length(); i++)
      {
        final JSONObject o = arr.getJSONObject(i);
        mMine.add(new Incident(o.getString("id"), o.getDouble("lat"), o.getDouble("lon"), o.getInt("kind"), "",
                               o.getLong("exp"), true, o.optDouble("hdg", Double.NaN)));
      }
      dropExpired();
    }
    catch (Exception e)
    {
      Logger.w(TAG, "Can't read reports: " + e);
    }
  }

  private void saveMine(@NonNull Context context)
  {
    dropExpired();
    try
    {
      final JSONArray arr = new JSONArray();
      for (Incident inc : mMine)
      {
        final JSONObject o = new JSONObject();
        o.put("id", inc.id);
        o.put("lat", inc.lat);
        o.put("lon", inc.lon);
        o.put("kind", inc.kind);
        o.put("exp", inc.expiresAtMs);
        if (!Double.isNaN(inc.headingDeg))
          o.put("hdg", inc.headingDeg);
        arr.put(o);
      }
      prefs(context).edit().putString(PREFS_KEY, arr.toString()).apply();
    }
    catch (Exception e)
    {
      Logger.w(TAG, "Can't save reports: " + e);
    }
  }

  @NonNull
  private static SharedPreferences prefs(@NonNull Context context)
  {
    return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
  }

  // ---------------------------------------------------------------- UI helpers

  @StringRes
  public static int titleRes(int kind)
  {
    switch (kind)
    {
    case KIND_ACCIDENT: return R.string.pimaps_incident_accident;
    case KIND_ROADWORKS: return R.string.pimaps_incident_roadworks;
    case KIND_CLOSED: return R.string.pimaps_incident_closed;
    case KIND_POLICE: return R.string.pimaps_incident_police;
    case KIND_CAMERA: return R.string.pimaps_incident_camera;
    case KIND_JAM: return R.string.pimaps_incident_jam;
    default: return R.string.pimaps_incident_hazard;
    }
  }

  @DrawableRes
  public static int iconRes(int kind)
  {
    switch (kind)
    {
    case KIND_ACCIDENT: return R.drawable.ic_pimaps_incident_accident;
    case KIND_ROADWORKS: return R.drawable.ic_pimaps_incident_roadworks;
    case KIND_CLOSED: return R.drawable.ic_pimaps_incident_closed;
    case KIND_POLICE: return R.drawable.ic_pimaps_incident_police;
    case KIND_CAMERA: return R.drawable.ic_pimaps_incident_camera;
    default: return R.drawable.ic_pimaps_incident_hazard;
    }
  }
}
