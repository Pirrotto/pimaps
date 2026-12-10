package app.organicmaps.sdk.maplayer.traffic;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import app.organicmaps.sdk.util.log.Logger;
import java.util.ArrayList;
import java.util.List;

@SuppressWarnings("unused")
@MainThread
public enum TrafficManager {
  INSTANCE;

  private static final String TAG = TrafficManager.class.getSimpleName();

  @NonNull
  private final TrafficState.StateChangeListener mStateChangeListener = new TrafficStateListener();

  @NonNull
  private TrafficState mState = TrafficState.DISABLED;

  @NonNull
  private final List<TrafficCallback> mCallbacks = new ArrayList<>();

  private boolean mInitialized = false;
  // PiMaps: told after the traffic layer is switched on or off (e.g. to drop TomTom incidents when off).
  @NonNull
  private final List<Runnable> mPiMapsEnabledListeners = new ArrayList<>();

  // PiMaps: the TomTom key lives in its own preferences file, left out of cloud backup and device transfer
  // (res/xml/backup_content*.xml list only bookmarks/ and settings.ini).
  private static final String KEY_PREFS = "pimaps_private";
  private static final String KEY_TOMTOM = "tomtom_api_key";
  @androidx.annotation.Nullable
  private SharedPreferences mKeyPrefs;

  public void initialize(@NonNull Context context)
  {
    Logger.d(TAG, "Initialization of traffic manager and setting the listener for traffic state changes");
    TrafficState.nativeSetListener(mStateChangeListener);
    mInitialized = true;
    mKeyPrefs = context.getApplicationContext().getSharedPreferences(KEY_PREFS, Context.MODE_PRIVATE);
    synchronized (this)
    {
      final int pending = mPendingRequests;
      mPendingRequests = 0;
      countRequests(pending);
    }
    // Older versions kept the key in settings.ini (backed up): move it here once.
    final String legacy = TrafficState.nativeTakeLegacyApiKey();
    if (!legacy.isEmpty() && mKeyPrefs.getString(KEY_TOMTOM, "").isEmpty())
    {
      mKeyPrefs.edit().putString(KEY_TOMTOM, legacy.trim()).apply();
      Logger.i(TAG, "TomTom key moved out of settings.ini");
    }
    TrafficState.nativeSetApiKey(mKeyPrefs.getString(KEY_TOMTOM, ""));
  }

  public void toggle()
  {
    checkInitialization();

    if (isEnabled())
      disable();
    else
      enable();
  }

  private void enable()
  {
    Logger.d(TAG, "Enable traffic");
    TrafficState.nativeEnable();
  }

  private void disable()
  {
    checkInitialization();

    Logger.d(TAG, "Disable traffic");
    TrafficState.nativeDisable();
  }

  public boolean isEnabled()
  {
    checkInitialization();
    return TrafficState.nativeIsEnabled();
  }

  /** PiMaps: TomTom API key used for real-time traffic. An empty key turns downloads off. */
  public void setApiKey(@NonNull String key)
  {
    final String trimmed = key.trim();
    if (mKeyPrefs != null)
      mKeyPrefs.edit().putString(KEY_TOMTOM, trimmed).apply();
    TrafficState.nativeSetApiKey(trimmed);
  }

  @NonNull
  public String getApiKey()
  {
    return TrafficState.nativeGetApiKey();
  }

  // PiMaps: every TomTom request of the day (flow tiles of the core, corridor included; incidents; key tests),
  // kept with its local date (yyyy-MM-dd) in the SharedPreferences, so it goes back to 0 only on a new day, not when
  // the app restarts or is updated.
  private static final String KEY_REQUESTS_DATE = "tomtom_requests_date";
  private static final String KEY_REQUESTS_COUNT = "tomtom_requests_count";
  private static final int REQUESTS_LOG_STEP = 50;
  private int mPendingRequests;  // counted before initialize()

  @NonNull
  private static String today()
  {
    return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date());
  }

  /** PiMaps: |n| TomTom requests were sent. Any thread. */
  public synchronized void countRequests(int n)
  {
    if (n <= 0)
      return;
    if (mKeyPrefs == null)
    {
      mPendingRequests += n;
      return;
    }
    final String date = today();
    final int before = date.equals(mKeyPrefs.getString(KEY_REQUESTS_DATE, "")) ? mKeyPrefs.getInt(KEY_REQUESTS_COUNT, 0)
                                                                                : 0;
    final int after = before + n;
    mKeyPrefs.edit().putString(KEY_REQUESTS_DATE, date).putInt(KEY_REQUESTS_COUNT, after).apply();
    if (after / REQUESTS_LOG_STEP != before / REQUESTS_LOG_STEP)
      Logger.i(TAG, "PiMaps: TomTom requests today " + after);
  }

  /** PiMaps: called by the core (traffic thread) for its flow tile requests. */
  @androidx.annotation.Keep
  @SuppressWarnings("unused")
  static void onNativeRequests(int n)
  {
    INSTANCE.countRequests(n);
  }

  /** PiMaps: TomTom requests sent today (local day), also before the last restart. */
  public synchronized int getRequestsToday()
  {
    if (mKeyPrefs == null)
      return mPendingRequests;
    return today().equals(mKeyPrefs.getString(KEY_REQUESTS_DATE, "")) ? mKeyPrefs.getInt(KEY_REQUESTS_COUNT, 0) : 0;
  }

  /** PiMaps: status of the last real-time traffic update, for display in settings. */
  @NonNull
  public String getDiagnostics()
  {
    return TrafficState.nativeGetDiagnostics();
  }

  /** PiMaps: download traffic only while a route is active. */
  public void setOnlyInNavigation(boolean onlyInNavigation)
  {
    TrafficState.nativeSetOnlyInNavigation(onlyInNavigation);
  }

  public boolean isOnlyInNavigation()
  {
    return TrafficState.nativeIsOnlyInNavigation();
  }

  public boolean hasApiKey()
  {
    return !getApiKey().isEmpty();
  }

  public void attach(@NonNull TrafficCallback callback)
  {
    checkInitialization();

    if (mCallbacks.contains(callback))
    {
      throw new IllegalStateException("A callback '" + callback
                                      + "' is already attached. Check that the 'detachAll' method was called.");
    }
    Logger.d(TAG, "Attach callback '" + callback + "'");
    mCallbacks.add(callback);
    postPendingState();
  }

  private void postPendingState()
  {
    mStateChangeListener.onTrafficStateChanged(mState.ordinal());
  }

  public void detachAll()
  {
    checkInitialization();

    if (mCallbacks.isEmpty())
    {
      Logger.w(TAG,
               "There are no attached callbacks. Invoke the 'detachAll' method "
                   + "only when it's really needed!",
               new Throwable());
      return;
    }

    for (TrafficCallback callback : mCallbacks)
      Logger.d(TAG, "Detach callback '" + callback + "'");
    mCallbacks.clear();
  }

  private void checkInitialization()
  {
    if (!mInitialized)
      throw new AssertionError("Traffic manager is not initialized!");
  }

  public void setEnabled(boolean enabled)
  {
    checkInitialization();

    if (isEnabled() == enabled)
      return;

    if (enabled)
      enable();
    else
      disable();
    for (Runnable listener : new ArrayList<>(mPiMapsEnabledListeners))
      listener.run();
  }

  /** PiMaps: runs on the main thread after every change of {@link #isEnabled()}; added once per instance. */
  @MainThread
  public void addEnabledListener(@NonNull Runnable listener)
  {
    if (!mPiMapsEnabledListeners.contains(listener))
      mPiMapsEnabledListeners.add(listener);
  }

  private class TrafficStateListener implements TrafficState.StateChangeListener
  {
    @Override
    @MainThread
    public void onTrafficStateChanged(int index)
    {
      TrafficState newTrafficState = TrafficState.values()[index];
      Logger.d(TAG, "onTrafficStateChanged current state = " + mState + " new value = " + newTrafficState);

      if (mState == newTrafficState)
        return;

      mState = newTrafficState;
      mState.activate(mCallbacks);
    }
  }

  public interface TrafficCallback
  {
    void onEnabled();
    void onDisabled();
    void onWaitingData();
    void onOutdated();
    void onNetworkError();
    void onNoData();
    void onExpiredData();
    void onExpiredApp();
  }
}
