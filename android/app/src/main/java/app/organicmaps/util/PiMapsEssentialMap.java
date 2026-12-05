package app.organicmaps.util;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;
import app.organicmaps.MwmApplication;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.MapMode;
import app.organicmaps.sdk.routing.RoutingController;

/**
 * PiMaps: one decision for the map style. The calm "essential" map (the vehicle style: roads, places useful when
 * driving, no food, shops or tourism icons) is used while car-navigating, in Android Auto, and, with
 * "Essential map" on (default), when just browsing. Walking and cycling navigation always use the full map. House
 * numbers show from zoom 17. Search still finds everything: results are shown as pins.
 * A map mode or the outdoors layer chosen by the user wins over the essential map while browsing.
 */
public final class PiMapsEssentialMap
{
  public static final String PREF_ESSENTIAL = "pref_pimaps_essential_map";

  private PiMapsEssentialMap() {}

  public static boolean isEnabled(@NonNull Context ctx)
  {
    return PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(PREF_ESSENTIAL, true);
  }

  public static boolean shouldUseCalmStyle(@NonNull Context ctx)
  {
    if (RoutingController.get().isVehicleNavigation()
        || MwmApplication.from(ctx).getDisplayManager().isCarDisplayUsed())
      return true;
    // Walking and cycling navigation need the full map (paths, shops, house numbers), whatever the setting.
    if (RoutingController.get().isNavigating())
      return false;
    return isEnabled(ctx) && MapMode.get() == MapMode.Default && !Framework.nativeIsOutdoorsLayerEnabled();
  }

  /** Applies the decision now (theme change, layer change, setting change, navigation start/stop). */
  public static void apply(@NonNull Context ctx)
  {
    final boolean calm = shouldUseCalmStyle(ctx);
    final boolean wasCalm = Framework.nativeIsUsingVehicleStyle();
    Framework.nativeSwitchToUsingVehicleStyle(calm);
    // Leaving the calm style resets to the regular variant; give the outdoors layer its style back if it is on.
    if (wasCalm && !calm && Framework.nativeIsOutdoorsLayerEnabled())
    {
      Framework.nativeSetOutdoorsLayerEnabled(false);
      Framework.nativeSetOutdoorsLayerEnabled(true);
    }
  }
}
