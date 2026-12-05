package app.organicmaps.util;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Build;
import android.util.TypedValue;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;
import app.organicmaps.sdk.util.log.Logger;

/**
 * PiMaps: responsive typography with Roboto Flex (variable font, SIL Open Font License, bundled by the build in
 * assets/fonts). Distances and times use a high optical size and weight so they read at a glance; "high legibility"
 * makes everything heavier and wider. Without the font file or before Android 8 the system font is used, bold.
 */
public final class PiMapsType
{
  private static final String TAG = PiMapsType.class.getSimpleName();

  public static final String PREF_HIGH_LEGIBILITY = "pref_pimaps_high_legibility";
  private static final String FONT_ASSET = "fonts/RobotoFlex.ttf";

  /** Big glanceable numbers (next-turn distance, arrival time). */
  public static final int ROLE_DISPLAY = 0;
  /** Street names and titles. */
  public static final int ROLE_TITLE = 1;
  /** Secondary text. */
  public static final int ROLE_BODY = 2;

  @Nullable
  private static Typeface sBase;
  private static boolean sLoaded;

  private PiMapsType() {}

  public static boolean isHighLegibility(@NonNull Context ctx)
  {
    return PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(PREF_HIGH_LEGIBILITY, false);
  }

  @Nullable
  private static Typeface base(@NonNull Context ctx)
  {
    if (!sLoaded)
    {
      sLoaded = true;
      try
      {
        sBase = Typeface.createFromAsset(ctx.getAssets(), FONT_ASSET);
      }
      catch (Exception e)
      {
        Logger.w(TAG, "Roboto Flex not bundled, using the system font");
        sBase = null;
      }
    }
    return sBase;
  }

  /** Applies the role's weight, width and optical size; {@code night} adds a little weight for lower contrast. */
  public static void apply(@NonNull TextView tv, int role, boolean night)
  {
    final Context ctx = tv.getContext();
    final boolean high = isHighLegibility(ctx);
    int wght;
    int wdth;
    int opsz;
    switch (role)
    {
    case ROLE_DISPLAY:
      wght = high ? 820 : 720;
      wdth = high ? 112 : 100;
      opsz = 120;
      break;
    case ROLE_TITLE:
      wght = high ? 640 : 560;
      wdth = high ? 110 : 100;
      opsz = 36;
      break;
    default:
      wght = high ? 520 : 430;
      wdth = high ? 108 : 100;
      opsz = 16;
      break;
    }
    if (night)
      wght += 30;

    final Typeface tf = base(ctx);
    if (tf != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
    {
      tv.setTypeface(tf);
      tv.setFontVariationSettings(String.format(java.util.Locale.US, "'wght' %d, 'wdth' %d, 'opsz' %d", wght, wdth, opsz));
    }
    else
    {
      tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, wght >= 600 ? Typeface.BOLD : Typeface.NORMAL));
    }
  }

  /** Scales the current text size once by 15 % in high-legibility mode (call once per view). */
  public static void scaleForLegibility(@NonNull TextView tv)
  {
    if (!isHighLegibility(tv.getContext()) || tv.getTag(app.organicmaps.R.id.pimaps_type_scaled) != null)
      return;
    tv.setTag(app.organicmaps.R.id.pimaps_type_scaled, Boolean.TRUE);
    tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, tv.getTextSize() * 1.15f);
  }
}
