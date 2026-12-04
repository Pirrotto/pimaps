package app.organicmaps.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import app.organicmaps.R;
import app.organicmaps.sdk.bookmarks.data.FeatureId;
import app.organicmaps.sdk.bookmarks.data.MapObject;

/**
 * PiMaps: "Home" and "Work" addresses, stored only on this device (private SharedPreferences).
 */
public final class HomeWork
{
  public static final String HOME = "home";
  public static final String WORK = "work";

  private static final String PREFS = "pimaps_places";

  private HomeWork() {}

  @NonNull
  private static SharedPreferences prefs(@NonNull Context context)
  {
    return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
  }

  @StringRes
  public static int labelRes(@NonNull String type)
  {
    return HOME.equals(type) ? R.string.pimaps_home : R.string.pimaps_work;
  }

  public static void save(@NonNull Context context, @NonNull String type, @NonNull MapObject place)
  {
    String name = place.getTitle();
    if (TextUtils.isEmpty(name))
      name = place.getAddress();
    if (TextUtils.isEmpty(name))
      name = place.getSubtitle();
    prefs(context)
        .edit()
        .putBoolean(type + "_set", true)
        .putLong(type + "_lat", Double.doubleToRawLongBits(place.getLat()))
        .putLong(type + "_lon", Double.doubleToRawLongBits(place.getLon()))
        .putString(type + "_name", name == null ? "" : name)
        .apply();
  }

  public static boolean isSet(@NonNull Context context, @NonNull String type)
  {
    return prefs(context).getBoolean(type + "_set", false);
  }

  /** @return the saved place as a route point titled "Home"/"Work", or null if not set. */
  @Nullable
  public static MapObject get(@NonNull Context context, @NonNull String type)
  {
    final SharedPreferences p = prefs(context);
    if (!p.getBoolean(type + "_set", false))
      return null;
    final double lat = Double.longBitsToDouble(p.getLong(type + "_lat", 0));
    final double lon = Double.longBitsToDouble(p.getLong(type + "_lon", 0));
    final String name = p.getString(type + "_name", "");
    return MapObject.createMapObject(FeatureId.EMPTY, MapObject.API_POINT, context.getString(labelRes(type)),
                                     name == null ? "" : name, lat, lon);
  }
}
