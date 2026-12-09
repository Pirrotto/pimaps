package app.organicmaps.settings;

import android.content.Context;
import android.os.Bundle;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.XmlRes;
import androidx.core.view.ViewCompat;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.recyclerview.widget.RecyclerView;
import app.organicmaps.util.Utils;
import app.organicmaps.util.WindowInsetUtils.ScrollableContentInsetsListener;

abstract class BaseXmlSettingsFragment extends PreferenceFragmentCompat
{
  protected abstract @XmlRes int getXmlResources();

  @NonNull
  public <T extends Preference> T getPreference(@NonNull CharSequence key)
  {
    final T pref = findPreference(key);
    if (pref == null)
      throw new RuntimeException("Can't get preference by key: " + key);
    return pref;
  }
  @Override
  public void onCreatePreferences(Bundle bundle, String root)
  {
    setPreferencesFromResource(getXmlResources(), root);
  }

  @Override
  public void onAttach(@NonNull Context context)
  {
    super.onAttach(context);
    Utils.detachFragmentIfCoreNotInitialized(context, this);
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);
    RecyclerView recyclerView = getListView();
    ViewCompat.setOnApplyWindowInsetsListener(recyclerView, new ScrollableContentInsetsListener(recyclerView));
    // PiMaps: rounded cards per group instead of flat rows with dividers.
    setDivider(null);
    recyclerView.addItemDecoration(new PiMapsPreferenceCards(requireContext()));
    if (getPreferenceScreen() != null)
    {
      decorateIcons(getPreferenceScreen());
      clearViewIds(getPreferenceScreen());
    }
  }

  /**
   * PiMaps: androidx Preference gives every row the view id 0 (its default viewId). Android's content
   * capture then looks up resource 0 for each visible row and logs "Invalid resource ID 0x00000000".
   * View.NO_ID keeps the rows without an id, as they were meant to be.
   */
  private static void clearViewIds(@NonNull androidx.preference.PreferenceGroup group)
  {
    for (int i = 0; i < group.getPreferenceCount(); i++)
    {
      final androidx.preference.Preference p = group.getPreference(i);
      p.setViewId(View.NO_ID);
      if (p instanceof androidx.preference.PreferenceGroup)
        clearViewIds((androidx.preference.PreferenceGroup) p);
    }
  }

  /** PiMaps: every preference icon sits in a tonal circle. */
  private void decorateIcons(@NonNull androidx.preference.PreferenceGroup group)
  {
    final android.content.Context ctx = requireContext();
    final float d = ctx.getResources().getDisplayMetrics().density;
    // Same tonal circle as the menus (pimaps_menu_icon_bg).
    final int bg = androidx.core.content.ContextCompat.getColor(ctx, app.organicmaps.R.color.pimaps_icon_circle);
    final int fg = androidx.core.content.ContextCompat.getColor(ctx, app.organicmaps.R.color.pimaps_icon_on);
    for (int i = 0; i < group.getPreferenceCount(); i++)
    {
      final androidx.preference.Preference p = group.getPreference(i);
      if (p instanceof androidx.preference.PreferenceGroup)
        decorateIcons((androidx.preference.PreferenceGroup) p);
      final android.graphics.drawable.Drawable icon = p.getIcon();
      if (icon == null || icon instanceof android.graphics.drawable.LayerDrawable)
        continue;
      final android.graphics.drawable.GradientDrawable circle = new android.graphics.drawable.GradientDrawable();
      circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
      circle.setColor(bg);
      circle.setSize((int) (40 * d), (int) (40 * d));
      final android.graphics.drawable.Drawable glyph = androidx.core.graphics.drawable.DrawableCompat.wrap(icon.mutate());
      androidx.core.graphics.drawable.DrawableCompat.setTint(glyph, fg);
      final android.graphics.drawable.LayerDrawable layer =
          new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[] {circle, glyph});
      final int inset = (int) (9 * d);
      layer.setLayerInset(1, inset, inset, inset, inset);
      p.setIcon(layer);
    }
  }

  protected SettingsActivity getSettingsActivity()
  {
    return (SettingsActivity) requireActivity();
  }
}
