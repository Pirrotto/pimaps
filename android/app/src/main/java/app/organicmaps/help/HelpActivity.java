package app.organicmaps.help;

import androidx.fragment.app.Fragment;
import app.organicmaps.R;
import app.organicmaps.base.BaseToolbarActivity;

public class HelpActivity extends BaseToolbarActivity
{
  @Override
  protected int getToolbarTitle()
  {
    return R.string.about_menu_title;
  }

  /** PiMaps: open straight on the credits page (from the attribution on the map). */
  public static final String EXTRA_OPEN_CREDITS = "pimaps_open_credits";

  @Override
  protected Class<? extends Fragment> getFragmentClass()
  {
    if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_OPEN_CREDITS, false))
      return CopyrightFragment.class;
    return HelpFragment.class;
  }
}
