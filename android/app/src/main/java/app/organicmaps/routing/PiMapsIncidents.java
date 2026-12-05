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
import app.organicmaps.sdk.sound.TtsPlayer;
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

    Incident(@NonNull String id, double lat, double lon, int kind, @NonNull String description, long expiresAtMs,
             boolean mine)
    {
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
  private boolean mMineLoaded;
  @Nullable
  private Context mAppContext;
  private boolean mFetching;
  private long mLastFetchMs = -REFRESH_MS;
  @Nullable
  private Location mLastFetchCenter;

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
        if (result != null)
          mTomTom = result;
        pushMarks();
      });
    });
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

  @Nullable
  private static List<Incident> fetchTomTom(@NonNull String key, double lat, double lon, @NonNull String lang)
  {
    // Classic Traffic API first, then the Orbis one (some newer keys only allow Orbis).
    List<Incident> r = fetchTomTom(key, lat, lon, lang, "https://api.tomtom.com/traffic/services/5/incidentDetails?");
    if (r == null)
      r = fetchTomTom(key, lat, lon, lang, "https://api.tomtom.com/maps/orbis/traffic/incidentDetails?apiVersion=1&");
    return r;
  }

  @Nullable
  private static List<Incident> fetchTomTom(@NonNull String key, double lat, double lon, @NonNull String lang,
                                            @NonNull String base)
  {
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
      final int code = conn.getResponseCode();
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
      for (int i = 0; i < arr.length() && out.size() < MAX_TOMTOM; i++)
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
        String description = "";
        final JSONArray events = props.optJSONArray("events");
        if (events != null && events.length() > 0 && events.optJSONObject(0) != null)
          description = events.optJSONObject(0).optString("description", "");
        final String id = "tt:" + props.optString("id", start[0] + "," + start[1]);
        out.add(new Incident(id, start[0], start[1], kind, description, 0, false));
      }
      Logger.i(TAG, "TomTom incidents: " + out.size());
      return out;
    }
    catch (Exception e)
    {
      Logger.w(TAG, "TomTom incidents failed: " + e);
      return null;
    }
    finally
    {
      if (conn != null)
        conn.disconnect();
    }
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

  // ---------------------------------------------------------------- map marks

  @MainThread
  private void pushMarks()
  {
    dropExpired();
    if (mAppContext == null || !coreReady(mAppContext))
      return;
    final List<Incident> all = new ArrayList<>(mTomTom);
    all.addAll(mMine);
    final double[] lats = new double[all.size()];
    final double[] lons = new double[all.size()];
    final int[] kinds = new int[all.size()];
    for (int i = 0; i < all.size(); i++)
    {
      lats[i] = all.get(i).lat;
      lons[i] = all.get(i).lon;
      kinds[i] = all.get(i).kind;
    }
    try
    {
      Framework.nativeSetIncidents(lats, lons, kinds);
    }
    catch (Throwable e)
    {
      Logger.w(TAG, "Can't set incident marks: " + e);
    }
  }

  // ---------------------------------------------------------------- alerts

  /** Navigation only: voice + popup for incidents on the road ahead. */
  @MainThread
  public void checkAhead(@NonNull Context context)
  {
    Incident best = null;
    double bestDist = Double.MAX_VALUE;
    final List<Incident> all = new ArrayList<>(mTomTom);
    all.addAll(mMine);
    for (Incident inc : all)
    {
      if (mAnnounced.contains(inc.id))
        continue;
      final double d = Framework.nativeGetDistanceAheadOnRoute(inc.lat, inc.lon);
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
    mAnnounced.add(best.id);
    final int meters = Math.max(50, (int) (Math.round(bestDist / 50.0) * 50));
    final String text = context.getString(R.string.pimaps_incident_alert, context.getString(titleRes(best.kind)), meters);
    Logger.i(TAG, "Incident alert: " + text);
    TtsPlayer.INSTANCE.playTurnNotifications(new String[] {text});
    for (Listener l : mListeners)
      l.onIncidentAhead(best, meters);
  }

  // ---------------------------------------------------------------- own reports

  @MainThread
  public boolean report(@NonNull Context context, int kind, @Nullable Location where)
  {
    mAppContext = context.getApplicationContext();
    loadMine(context);
    if (where == null)
      return false;
    final long expires = System.currentTimeMillis() + lifetimeMs(kind);
    mMine.add(new Incident("me:" + UUID.randomUUID(), where.getLatitude(), where.getLongitude(), kind, "", expires,
                           true));
    saveMine(context);
    pushMarks();
    return true;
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
                               o.getLong("exp"), true));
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
