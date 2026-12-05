package app.organicmaps.util;

import android.animation.TimeInterpolator;
import android.content.Context;
import android.provider.Settings;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;

/**
 * PiMaps: the motion rules of the "depth and glass" design. Panels and popups arrive on a soft spring (450 ms, light
 * overshoot) and leave quickly (180 ms); only translation, scale and alpha are animated, which the GPU composites
 * without relayout. With the phone's "remove animations" or PiMaps' Eco mode everything is instant.
 */
public final class PiMapsMotion
{
  public static final String PREF_ECO = "pref_pimaps_eco";

  private static final long IN_MS = 450;
  private static final long OUT_MS = 180;

  /** Critically under-damped spring, normalised to t in [0, 1]: settles with one small overshoot. */
  private static final TimeInterpolator SPRING = t -> {
    final double damping = 6.0;
    final double frequency = 9.0;
    return (float) (1 - Math.exp(-damping * t) * Math.cos(frequency * t));
  };

  private PiMapsMotion() {}

  /** Eco / high-FPS mode: no animations and opaque surfaces. */
  public static boolean isEco(@NonNull Context ctx)
  {
    return PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(PREF_ECO, false);
  }

  /** True when motion should be skipped (Eco mode or the system animator scale set to 0). */
  public static boolean isReduced(@NonNull Context ctx)
  {
    if (isEco(ctx))
      return true;
    try
    {
      return Settings.Global.getFloat(ctx.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
    }
    catch (Exception e)
    {
      return false;
    }
  }

  /** Drops in from slightly above with a spring. */
  public static void springIn(@NonNull View v)
  {
    v.animate().cancel();
    if (isReduced(v.getContext()))
    {
      v.setAlpha(1f);
      v.setTranslationY(0f);
      v.setScaleX(1f);
      v.setScaleY(1f);
      return;
    }
    final float dy = -24 * v.getResources().getDisplayMetrics().density;
    v.setAlpha(0f);
    v.setTranslationY(dy);
    v.setScaleX(0.96f);
    v.setScaleY(0.96f);
    v.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(IN_MS).setInterpolator(SPRING).start();
  }

  /** Fades and lifts away, then runs {@code end}. */
  public static void springOut(@NonNull View v, @Nullable Runnable end)
  {
    v.animate().cancel();
    if (isReduced(v.getContext()) || !v.isAttachedToWindow())
    {
      if (end != null)
        end.run();
      return;
    }
    final float dy = -16 * v.getResources().getDisplayMetrics().density;
    v.animate().alpha(0f).translationY(dy).setDuration(OUT_MS).withEndAction(() -> {
      if (end != null)
        end.run();
    }).start();
  }

  /** Small press feedback for buttons: 96 % while pressed. */
  @SuppressWarnings("ClickableViewAccessibility")
  public static void pressFeedback(@NonNull View v)
  {
    v.setOnTouchListener((view, e) -> {
      if (isReduced(view.getContext()))
        return false;
      switch (e.getActionMasked())
      {
      case android.view.MotionEvent.ACTION_DOWN:
        view.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start();
        break;
      case android.view.MotionEvent.ACTION_UP:
      case android.view.MotionEvent.ACTION_CANCEL:
        view.animate().scaleX(1f).scaleY(1f).setDuration(250).setInterpolator(SPRING).start();
        break;
      default: break;
      }
      return false;
    });
  }
}
