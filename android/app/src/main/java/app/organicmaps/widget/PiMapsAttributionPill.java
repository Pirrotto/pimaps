package app.organicmaps.widget;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.appcompat.widget.AppCompatTextView;
import androidx.core.content.ContextCompat;
import app.organicmaps.R;
import app.organicmaps.util.PiMapsAttribution;
import app.organicmaps.util.PiMapsMotion;

/**
 * PiMaps: the small attribution pill on the map ("© OpenStreetMap · Traffic © TomTom"), for the phone and the
 * Android Auto screen. Glass surface with a thin light border, or in Eco mode a plain semi-transparent surface;
 * at least 11sp, high contrast by day and by night. It appears with {@link #show}, fades (opacity only) after
 * {@link PiMapsAttribution#VISIBLE_MS} or at the first touch or move of the map ({@link #fade}).
 */
public final class PiMapsAttributionPill extends AppCompatTextView
{
  private final Runnable mFadeRunnable = this::fade;
  private boolean mNight;

  public PiMapsAttributionPill(@NonNull Context context, boolean night)
  {
    super(context);
    mNight = night;
    final float density = getResources().getDisplayMetrics().density;
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
    setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    setSingleLine(true);
    final int h = Math.round(10 * density);
    final int v = Math.round(4 * density);
    setPadding(h, v, h, v);
    setAlpha(0f);
    setVisibility(View.GONE);
    applyColors();
  }

  /** Day or night colours (the car screen has its own night mode). */
  public void setNight(boolean night)
  {
    if (mNight == night)
      return;
    mNight = night;
    applyColors();
  }

  private void applyColors()
  {
    final Context ctx = getContext();
    final boolean eco = PiMapsMotion.isEco(ctx);
    final float density = getResources().getDisplayMetrics().density;
    final GradientDrawable bg = new GradientDrawable();
    bg.setCornerRadius(12 * density);
    if (eco)
    {
      // Eco / high-FPS: semi-transparent fill only, no border.
      bg.setColor(ContextCompat.getColor(ctx, mNight ? R.color.pimaps_attribution_bg_eco_night
                                                     : R.color.pimaps_attribution_bg_eco_day));
    }
    else
    {
      bg.setColor(ContextCompat.getColor(ctx, mNight ? R.color.pimaps_attribution_bg_night
                                                     : R.color.pimaps_attribution_bg_day));
      bg.setStroke(Math.max(1, Math.round(density)),
                   ContextCompat.getColor(ctx, mNight ? R.color.pimaps_attribution_border_night
                                                      : R.color.pimaps_attribution_border_day));
    }
    setBackground(bg);
    setTextColor(ContextCompat.getColor(ctx, mNight ? R.color.pimaps_attribution_text_night
                                                    : R.color.pimaps_attribution_text_day));
  }

  /** Shows {@code text} and fades it out after a few seconds. */
  public void show(@NonNull String text)
  {
    setText(text);
    applyColors();
    removeCallbacks(mFadeRunnable);
    animate().cancel();
    setVisibility(View.VISIBLE);
    setAlpha(1f);
    postDelayed(mFadeRunnable, PiMapsAttribution.VISIBLE_MS);
  }

  /** Fades out (300 ms, opacity only); at once in reduced-motion mode. Nothing to do when already hidden. */
  public void fade()
  {
    removeCallbacks(mFadeRunnable);
    if (getVisibility() != View.VISIBLE)
      return;
    if (PiMapsMotion.isReduced(getContext()))
    {
      setAlpha(0f);
      setVisibility(View.GONE);
      return;
    }
    animate().alpha(0f).setDuration(PiMapsAttribution.FADE_MS).withEndAction(() -> setVisibility(View.GONE)).start();
  }

  public boolean isVisibleNow()
  {
    return getVisibility() == View.VISIBLE && getAlpha() > 0f;
  }
}
