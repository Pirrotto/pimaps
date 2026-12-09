package app.organicmaps.routing;

import android.content.Context;
import android.content.res.Resources;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.preference.PreferenceManager;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.util.log.Logger;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * PiMaps (alternative routes): the route options of the current preview, shared by the phone and Android Auto.
 * The core computes and keeps them (RoutingSession); this class only reads them, selects one, formats the texts
 * and asks Google once per option for its traffic (when Google is on and accepted). No view code here.
 */
public final class PiMapsRouteOptions
{
  private static final String TAG = PiMapsRouteOptions.class.getSimpleName();
  public static final String PREF_ENABLED = "pref_pimaps_route_alternatives";

  // Same bits as RoutingSession::RouteOption::Label.
  public static final int LABEL_FASTEST = 1;
  public static final int LABEL_LESS_TRAFFIC = 2;
  public static final int LABEL_SHORTEST = 4;

  /** Traffic delay levels for the colour of "+N min traffic". */
  public static final int DELAY_NEUTRAL = 0;
  public static final int DELAY_AMBER = 1;
  public static final int DELAY_RED = 2;

  private static final int FIELDS = 7;
  private static final PiMapsRouteOptions sInstance = new PiMapsRouteOptions();

  /** One option as the core describes it. */
  public static final class Option
  {
    public final int index;
    public final int timeSec;
    public final double lengthM;
    public final int trafficDelaySec;
    public final boolean toll;
    public final boolean motorway;
    public final boolean ferry;
    public final int labels;

    Option(int index, double[] v, int at)
    {
      this.index = index;
      timeSec = (int) Math.round(v[at]);
      lengthM = v[at + 1];
      trafficDelaySec = (int) Math.round(Math.max(0, v[at + 2]));
      toll = v[at + 3] != 0;
      motorway = v[at + 4] != 0;
      ferry = v[at + 5] != 0;
      labels = (int) v[at + 6];
    }

    /** Fingerprint for "already asked Google about this one". */
    @NonNull
    String key()
    {
      return index + ":" + timeSec + ":" + Math.round(lengthM);
    }
  }

  public interface Listener
  {
    @MainThread
    void onRouteOptionsChanged(@NonNull List<Option> options, int selected);
  }

  private final List<Listener> mListeners = new CopyOnWriteArrayList<>();
  @NonNull
  private List<Option> mOptions = Collections.emptyList();
  private int mSelected;
  private final Set<String> mGoogleAsked = new HashSet<>();
  private Context mAppContext;

  @NonNull
  public static PiMapsRouteOptions get()
  {
    return sInstance;
  }

  public static boolean isEnabled(@NonNull Context ctx)
  {
    return PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(PREF_ENABLED, true);
  }

  /** Once the core is up: hands the setting to it and listens to the options. */
  @MainThread
  public void init(@NonNull Context ctx)
  {
    mAppContext = ctx.getApplicationContext();
    Framework.nativeSetAlternativesEnabled(isEnabled(mAppContext));
    Framework.nativeSetRouteOptionsListener(this::reload);
  }

  /** The setting changed: used from the next route built. */
  @MainThread
  public void onSettingChanged(boolean enabled)
  {
    Framework.nativeSetAlternativesEnabled(enabled);
  }

  public void addListener(@NonNull Listener l)
  {
    mListeners.add(l);
    l.onRouteOptionsChanged(mOptions, mSelected);
  }

  public void removeListener(@NonNull Listener l)
  {
    mListeners.remove(l);
  }

  @NonNull
  public List<Option> getOptions()
  {
    return mOptions;
  }

  public int getSelected()
  {
    return mSelected;
  }

  /** More than one route to choose from. */
  public boolean hasChoice()
  {
    return mOptions.size() > 1;
  }

  /** The previewed route becomes option |index| (no recalculation). */
  @MainThread
  public boolean select(int index)
  {
    if (index == mSelected)
      return true;
    final boolean ok = Framework.nativeSelectRouteOption(index);
    Logger.i(TAG, "Route option " + index + (ok ? " selected" : " not selectable"));
    return ok;
  }

  @MainThread
  private void reload()
  {
    final double[] v = Framework.nativeGetRouteOptions();
    final List<Option> options = new ArrayList<>();
    for (int at = 0, i = 0; at + FIELDS <= v.length; at += FIELDS, i++)
      options.add(new Option(i, v, at));
    final int previous = mSelected;
    mOptions = Collections.unmodifiableList(options);
    mSelected = options.isEmpty() ? 0 : Math.min(Framework.nativeGetSelectedRouteOption(), options.size() - 1);
    // Another route is now the previewed one: what the app read from the old one is refreshed.
    if (!options.isEmpty() && previous != mSelected)
      app.organicmaps.sdk.routing.RoutingController.get().onRouteOptionSelected();
    if (options.size() < 2)
      mGoogleAsked.clear();
    else
      askGoogle(options);
    for (Listener l : mListeners)
      l.onRouteOptionsChanged(mOptions, mSelected);
  }

  /** One Google request per option, only in the preview, only with Google on, accepted and not suspended. */
  private void askGoogle(@NonNull List<Option> options)
  {
    if (mAppContext == null || !PiMapsGoogleTraffic.isEnabled(mAppContext)
        || PiMapsGoogleTraffic.isSuspended(mAppContext))
      return;
    final double[] first = Framework.nativeGetRouteOptionPoints(0);
    for (Option o : options)
    {
      if (!mGoogleAsked.add(o.key()))
        continue;
      final double[] points = o.index == 0 ? first : Framework.nativeGetRouteOptionPoints(o.index);
      if (points.length < 4)
        continue;
      final double[] via = o.index == 0 ? null : farthestPoint(points, first);
      PiMapsGoogleTraffic.get().fetchForRouteOption(mAppContext, o.index, points, via);
    }
  }

  /**
   * The point of |points| farthest from the line |from| (both lat,lon pairs): where the alternative differs most,
   * used as a via point so Google answers for this way and not for its own. Sampled, a few hundred points at most.
   */
  @NonNull
  static double[] farthestPoint(@NonNull double[] points, @NonNull double[] from)
  {
    final int n = points.length / 2;
    final int m = from.length / 2;
    final int stepP = Math.max(1, n / 200);
    final int stepF = Math.max(1, m / 400);
    final double cos = Math.cos(Math.toRadians(points[0]));
    double best = -1;
    double[] out = {points[n], points[n + 1]};
    for (int i = 0; i < n; i += stepP)
    {
      final double lat = points[2 * i];
      final double lon = points[2 * i + 1];
      double min = Double.MAX_VALUE;
      for (int j = 0; j < m; j += stepF)
      {
        final double dLat = lat - from[2 * j];
        final double dLon = (lon - from[2 * j + 1]) * cos;
        min = Math.min(min, dLat * dLat + dLon * dLon);
      }
      if (min > best)
      {
        best = min;
        out = new double[] {lat, lon};
      }
    }
    return out;
  }

  // Texts -------------------------------------------------------------------------------------------------------

  /** Short label of an option ("Fastest", "Less traffic" ...), or "" when it has none. */
  @NonNull
  public static String label(@NonNull Context ctx, @NonNull Option o)
  {
    final List<String> parts = new ArrayList<>();
    if ((o.labels & LABEL_FASTEST) != 0)
      parts.add(ctx.getString(R.string.pimaps_route_fastest));
    if ((o.labels & LABEL_LESS_TRAFFIC) != 0)
      parts.add(ctx.getString(R.string.pimaps_route_less_traffic));
    if ((o.labels & LABEL_SHORTEST) != 0)
      parts.add(ctx.getString(R.string.pimaps_route_shortest));
    return String.join(" · ", parts);
  }

  /** Arrival time if leaving now, in the phone's format. */
  @NonNull
  public static String arrival(@NonNull Context ctx, @NonNull Option o)
  {
    final DateFormat df = android.text.format.DateFormat.getTimeFormat(ctx);
    return df.format(new Date(System.currentTimeMillis() + o.timeSec * 1000L));
  }

  /** "1 h 05 min" / "34 min". */
  @NonNull
  public static String duration(@NonNull Context ctx, int seconds)
  {
    final int min = Math.max(1, Math.round(seconds / 60f));
    if (min < 60)
      return ctx.getString(R.string.pimaps_route_minutes_short, min);
    return ctx.getString(R.string.pimaps_route_hours_short, min / 60, min % 60);
  }

  /** "41 km" / "850 m" (metric; the app's units for the main route are handled by the core elsewhere). */
  @NonNull
  public static String distance(@NonNull Context ctx, @NonNull Option o)
  {
    if (o.lengthM < 1000)
      return ctx.getString(R.string.pimaps_route_meters_short, (int) Math.round(o.lengthM));
    final double km = o.lengthM / 1000.0;
    return km < 10 ? ctx.getString(R.string.pimaps_route_km_decimal, km)
                   : ctx.getString(R.string.pimaps_route_km_short, (int) Math.round(km));
  }

  /** "+N min traffic", or "" under a minute. */
  @NonNull
  public static String delay(@NonNull Context ctx, @NonNull Option o)
  {
    final int min = Math.round(o.trafficDelaySec / 60f);
    return min < 1 ? "" : ctx.getString(R.string.pimaps_route_traffic_delay, min);
  }

  public static int delayLevel(@NonNull Option o)
  {
    final int min = Math.round(o.trafficDelaySec / 60f);
    if (min > 15)
      return DELAY_RED;
    if (min >= 5)
      return DELAY_AMBER;
    return DELAY_NEUTRAL;
  }

  /** Full spoken description, e.g. "Fastest, arrival 18:42, 34 minutes, 41 kilometres, 5 minutes of traffic". */
  @NonNull
  public static String contentDescription(@NonNull Context ctx, @NonNull Option o)
  {
    final Resources res = ctx.getResources();
    final List<String> parts = new ArrayList<>();
    final String label = label(ctx, o);
    if (!label.isEmpty())
      parts.add(label.replace(" · ", ", "));
    parts.add(ctx.getString(R.string.pimaps_route_cd_arrival, arrival(ctx, o)));
    final int min = Math.max(1, Math.round(o.timeSec / 60f));
    parts.add(res.getQuantityString(R.plurals.pimaps_minutes, min, min));
    final int km = (int) Math.max(1, Math.round(o.lengthM / 1000.0));
    parts.add(res.getQuantityString(R.plurals.pimaps_route_cd_km, km, km));
    final int delayMin = Math.round(o.trafficDelaySec / 60f);
    if (delayMin >= 1)
      parts.add(res.getQuantityString(R.plurals.pimaps_route_cd_traffic, delayMin, delayMin));
    addIf(ctx, parts, o.toll, R.string.pimaps_route_toll);
    addIf(ctx, parts, o.motorway, R.string.pimaps_route_motorway);
    addIf(ctx, parts, o.ferry, R.string.pimaps_route_ferry);
    return String.join(", ", parts);
  }

  private static void addIf(@NonNull Context ctx, @NonNull List<String> parts, boolean on, @StringRes int res)
  {
    if (on)
      parts.add(ctx.getString(res).toLowerCase(Locale.getDefault()));
  }
}
