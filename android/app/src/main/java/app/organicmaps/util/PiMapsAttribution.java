package app.organicmaps.util;

import android.content.Context;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import app.organicmaps.BuildConfig;
import app.organicmaps.R;
import app.organicmaps.routing.PiMapsGoogleTraffic;
import app.organicmaps.sdk.maplayer.traffic.TrafficManager;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * PiMaps: which data sources the map shows right now and the attribution text for them ("© OpenStreetMap ·
 * Traffic © TomTom · Google"). Shared by the phone and the Android Auto screen; the views only draw it.
 * <p>
 * Call {@link #refresh} whenever a source may have changed (traffic layer, TomTom key, Google consent); listeners
 * are told only when the text really changes, so they can show the attribution again.
 */
public final class PiMapsAttribution
{
  public interface Listener
  {
    /** The sources changed: show {@code text} again (it fades by itself afterwards). */
    void onAttributionChanged(@NonNull String text);
  }

  /** How long the attribution stays before it fades. */
  public static final long VISIBLE_MS = 5000;
  /** Fade-out duration (opacity only). */
  public static final long FADE_MS = 300;

  private static final PiMapsAttribution sInstance = new PiMapsAttribution();

  private final List<Listener> mListeners = new CopyOnWriteArrayList<>();
  @NonNull
  private String mText = "";
  private boolean mTrafficListenerAdded;

  private PiMapsAttribution() {}

  @NonNull
  public static PiMapsAttribution get()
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

  /** The current text; computes it the first time. */
  @MainThread
  @NonNull
  public String text(@NonNull Context context)
  {
    if (mText.isEmpty())
      mText = build(context);
    return mText;
  }

  /** Recomputes the text and tells the listeners if it changed. */
  @MainThread
  public void refresh(@NonNull Context context)
  {
    watchTrafficLayer(context.getApplicationContext());
    final String text = build(context);
    if (text.equals(mText))
      return;
    mText = text;
    for (Listener l : mListeners)
      l.onAttributionChanged(text);
  }

  /** Once per process: switching the traffic layer refreshes the text (application context, no leaks). */
  private void watchTrafficLayer(@NonNull Context appContext)
  {
    if (mTrafficListenerAdded)
      return;
    try
    {
      TrafficManager.INSTANCE.addEnabledListener(() -> refresh(appContext));
      mTrafficListenerAdded = true;
    }
    catch (Throwable e)
    {
      // Core not ready yet: tried again at the next refresh.
    }
  }

  @NonNull
  private static String build(@NonNull Context context)
  {
    final StringBuilder sb = new StringBuilder(context.getString(R.string.pimaps_attribution_osm));
    if (isTomTomOn())
      sb.append(" · ").append(context.getString(R.string.pimaps_attribution_tomtom));
    if (BuildConfig.PIMAPS_GOOGLE_TRAFFIC && PiMapsGoogleTraffic.isEnabled(context))
      sb.append(" · ").append(context.getString(R.string.pimaps_attribution_google));
    return sb.toString();
  }

  private static boolean isTomTomOn()
  {
    try
    {
      return TrafficManager.INSTANCE.isEnabled() && !TrafficManager.INSTANCE.getApiKey().isEmpty();
    }
    catch (Throwable e)
    {
      return false;  // core not ready yet
    }
  }
}
