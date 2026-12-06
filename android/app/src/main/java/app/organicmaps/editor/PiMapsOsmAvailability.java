package app.organicmaps.editor;

import android.content.Context;
import android.widget.Toast;
import androidx.annotation.NonNull;
import app.organicmaps.R;
import app.organicmaps.sdk.editor.OsmOAuth;

/**
 * PiMaps: OSM login and map editing need the PiMaps OpenStreetMap client id in the build. Without it the editor
 * buttons are hidden and the remaining entry points (profile, add place) only say why.
 */
public final class PiMapsOsmAvailability
{
  private PiMapsOsmAvailability() {}

  /** True when editing is available; otherwise shows "Map editing is not available in this version". */
  public static boolean check(@NonNull Context context)
  {
    if (OsmOAuth.isAvailable())
      return true;
    Toast.makeText(context, R.string.pimaps_osm_editing_unavailable, Toast.LENGTH_LONG).show();
    return false;
  }
}
