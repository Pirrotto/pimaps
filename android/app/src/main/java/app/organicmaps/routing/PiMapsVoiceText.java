package app.organicmaps.routing;

import android.content.Context;
import android.content.res.Configuration;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.PluralsRes;
import androidx.annotation.StringRes;
import app.organicmaps.sdk.sound.TtsPlayer;
import app.organicmaps.sdk.util.Config;
import java.util.Locale;

/**
 * PiMaps: texts that are spoken (alerts, questions, arrival) in the language chosen for the voice, like the CoMaps
 * turn instructions, even when the app itself shows another language. Texts on screen keep using the app language.
 * When the voice language has no PiMaps translation, Android falls back to English as for any resource.
 */
public final class PiMapsVoiceText
{
  @Nullable
  private static Locale sCachedLocale;
  @Nullable
  private static Context sCachedContext;

  private PiMapsVoiceText() {}

  /** Spoken string {@code resId} in the voice language, formatted with {@code args}. */
  @NonNull
  public static String get(@NonNull Context context, @StringRes int resId, Object... args)
  {
    final Context voice = voiceContext(context);
    return args.length == 0 ? voice.getString(resId) : voice.getString(resId, args);
  }

  /** Spoken plural {@code resId} for {@code quantity} in the voice language, formatted with {@code args}. */
  @NonNull
  public static String plural(@NonNull Context context, @PluralsRes int resId, int quantity, Object... args)
  {
    return voiceContext(context).getResources().getQuantityString(resId, quantity, args);
  }

  /** The voice language: the one chosen for the voice instructions, else the voice in use, else the app's. */
  @Nullable
  static Locale voiceLocale()
  {
    try
    {
      final String tag = Config.TTS.getLanguage();
      if (tag != null && !tag.isEmpty())
        return Locale.forLanguageTag(tag);
    }
    catch (Throwable e)
    {
      // Preferences not ready: try the engine.
    }
    try
    {
      return TtsPlayer.INSTANCE.getVoiceLocale();
    }
    catch (Throwable e)
    {
      return null;
    }
  }

  @NonNull
  private static synchronized Context voiceContext(@NonNull Context context)
  {
    final Locale locale = voiceLocale();
    if (locale == null)
      return context;
    if (locale.equals(sCachedLocale) && sCachedContext != null)
      return sCachedContext;
    final Configuration config = new Configuration(context.getApplicationContext().getResources().getConfiguration());
    config.setLocale(locale);
    sCachedContext = context.getApplicationContext().createConfigurationContext(config);
    sCachedLocale = locale;
    return sCachedContext;
  }
}
