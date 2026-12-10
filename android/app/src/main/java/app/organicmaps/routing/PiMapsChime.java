package app.organicmaps.routing;

import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;
import app.organicmaps.R;
import app.organicmaps.sdk.sound.TtsPlayer;
import app.organicmaps.sdk.util.log.Logger;

/**
 * PiMaps: a short, soft sound (res/raw/pimaps_chime.wav, two notes, under 0.4 s) when PiMaps asks about a faster
 * route or a possible closure, also with the voice off. Off by default (Settings → Navigation). When it may play is
 * decided by {@link PiMapsChimeRules}; this class only plays it:
 * <ul>
 *   <li>as navigation guidance (USAGE_ASSISTANCE_NAVIGATION_GUIDANCE, CONTENT_TYPE_SONIFICATION): navigation volume,
 *       through the car on Android Auto;</li>
 *   <li>with transient ducking focus, released as soon as it ends (music goes down and comes back);</li>
 *   <li>after the voice: if the voice is speaking it waits up to {@link #MAX_WAIT_MS}, then gives up;</li>
 *   <li>never in Do not disturb "total silence" or "alarms only", nor with the ringer on silent.</li>
 * </ul>
 */
public final class PiMapsChime
{
  private static final String TAG = PiMapsChime.class.getSimpleName();
  public static final String PREF_ENABLED = "pref_pimaps_route_chime";
  private static final long MAX_WAIT_MS = 5_000;
  private static final long WAIT_STEP_MS = 200;

  private static final AudioAttributes ATTRIBUTES =
      new AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
          .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
          .build();

  private static final PiMapsChime sInstance = new PiMapsChime();

  private final PiMapsChimeRules mRules = new PiMapsChimeRules();
  private final Handler mHandler = new Handler(Looper.getMainLooper());
  @Nullable
  private MediaPlayer mPlayer;
  @Nullable
  private Object mFocusRequest;  // AudioFocusRequest on API 26+
  @Nullable
  private AudioManager.OnAudioFocusChangeListener mFocusListener;

  private PiMapsChime() {}

  /** Whether the question is still waiting for an answer (asked again right before the sound). */
  public interface StillOpen
  {
    boolean get();
  }

  @NonNull
  public static PiMapsChime get()
  {
    return sInstance;
  }

  public static boolean isEnabled(@NonNull Context context)
  {
    return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF_ENABLED, false);
  }

  /**
   * A question was just shown. Plays the sound if the rules allow it; {@code stillOpen} is asked again right before
   * playing (the voice may delay it), so a question answered meanwhile on the other screen stays silent.
   */
  @MainThread
  public void onQuestion(@NonNull Context context, @NonNull PiMapsChimeRules.Event event, long questionId,
                         double distanceM, @NonNull StillOpen stillOpen)
  {
    final Context app = context.getApplicationContext();
    tryPlay(app, event, questionId, distanceM, stillOpen, SystemClock.elapsedRealtime());
  }

  /** Navigation ended: questions of the next trip may sound again. */
  @MainThread
  public void resetTrip()
  {
    mRules.resetTrip();
  }

  /** "Listen" in the settings: plays it once, whatever the rules. */
  @MainThread
  public void preview(@NonNull Context context)
  {
    play(context.getApplicationContext());
  }

  private void tryPlay(@NonNull Context app, @NonNull PiMapsChimeRules.Event event, long id, double distanceM,
                       @NonNull StillOpen stillOpen, long firstAskMs)
  {
    final long now = SystemClock.elapsedRealtime();
    if (!mRules.shouldPlay(isEnabled(app), TtsPlayer.isEnabled(), event, id, distanceM, !stillOpen.get(),
                           now))
      return;
    if (TtsPlayer.INSTANCE.isSpeaking())
    {
      if (now - firstAskMs >= MAX_WAIT_MS)
      {
        Logger.i(TAG, "Sound skipped: the voice spoke for more than 5 s");
        return;
      }
      mHandler.postDelayed(() -> tryPlay(app, event, id, distanceM, stillOpen, firstAskMs), WAIT_STEP_MS);
      return;
    }
    if (isSilenced(app))
    {
      Logger.i(TAG, "Sound skipped: phone silenced");
      return;
    }
    mRules.played(event, id, now);
    Logger.i(TAG, "Route-change sound (" + event + ")");
    play(app);
  }

  private static boolean isSilenced(@NonNull Context app)
  {
    final NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
    if (nm != null && Build.VERSION.SDK_INT >= 23)
    {
      final int filter = nm.getCurrentInterruptionFilter();
      if (filter == NotificationManager.INTERRUPTION_FILTER_NONE
          || filter == NotificationManager.INTERRUPTION_FILTER_ALARMS)
        return true;
    }
    final AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
    return am != null && am.getRingerMode() == AudioManager.RINGER_MODE_SILENT;
  }

  private void play(@NonNull Context app)
  {
    stopPlayer();
    final AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
    try
    {
      final MediaPlayer player = new MediaPlayer();
      player.setAudioAttributes(ATTRIBUTES);
      try (android.content.res.AssetFileDescriptor afd = app.getResources().openRawResourceFd(R.raw.pimaps_chime))
      {
        player.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
      }
      player.setOnCompletionListener(mp -> {
        stopPlayer();
        abandonFocus(am);
      });
      player.setOnErrorListener((mp, what, extra) -> {
        stopPlayer();
        abandonFocus(am);
        return true;
      });
      player.prepare();
      requestFocus(am);
      mPlayer = player;
      player.start();
    }
    catch (Exception e)
    {
      Logger.w(TAG, "Route-change sound not played", e);
      stopPlayer();
      abandonFocus(am);
    }
  }

  private void stopPlayer()
  {
    if (mPlayer == null)
      return;
    try
    {
      mPlayer.release();
    }
    catch (Exception ignored)
    {
      // Already released.
    }
    mPlayer = null;
  }

  private void requestFocus(@Nullable AudioManager am)
  {
    if (am == null)
      return;
    if (Build.VERSION.SDK_INT >= 26)
    {
      final AudioFocusRequest request =
          new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(ATTRIBUTES)
              .build();
      mFocusRequest = request;
      am.requestAudioFocus(request);
    }
    else
    {
      mFocusListener = focusChange -> {};
      am.requestAudioFocus(mFocusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
    }
  }

  private void abandonFocus(@Nullable AudioManager am)
  {
    if (am == null)
      return;
    if (Build.VERSION.SDK_INT >= 26 && mFocusRequest instanceof AudioFocusRequest)
      am.abandonAudioFocusRequest((AudioFocusRequest) mFocusRequest);
    else if (mFocusListener != null)
      am.abandonAudioFocus(mFocusListener);
    mFocusRequest = null;
    mFocusListener = null;
  }
}
