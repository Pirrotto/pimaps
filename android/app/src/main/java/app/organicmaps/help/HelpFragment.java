package app.organicmaps.help;

import android.os.Bundle;
import android.text.util.Linkify;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.IdRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import app.organicmaps.BuildConfig;
import app.organicmaps.R;
import app.organicmaps.base.BaseMwmFragment;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.util.Constants;
import app.organicmaps.sdk.util.DateUtils;
import app.organicmaps.util.Graphics;
import app.organicmaps.util.Utils;
import app.organicmaps.util.WindowInsetUtils.ScrollableContentInsetsListener;
import com.google.android.material.textview.MaterialTextView;

/**
 * PiMaps: About screen. What PiMaps is, version and commit, GitHub, issue reports, FAQ, credits and privacy, and a
 * clear line that PiMaps is not CoMaps. No donations for PiMaps.
 */
public class HelpFragment extends BaseMwmFragment implements View.OnClickListener
{
  private void setupItem(@IdRes int id, @NonNull View frame)
  {
    final TextView view = frame.findViewById(id);
    view.setOnClickListener(this);
    Graphics.tint(view);
  }

  @Override
  public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState)
  {
    View root = inflater.inflate(R.layout.about, container, false);

    String version = BuildConfig.VERSION_NAME;
    if (!BuildConfig.GIT_HASH.isEmpty())
      version += " " + BuildConfig.GIT_HASH;
    ((MaterialTextView) root.findViewById(R.id.version)).setText(version);

    final String dataVersion = DateUtils.getShortDateFormatter().format(Framework.getDataVersion());
    final MaterialTextView osmPresentationView = root.findViewById(R.id.osm_presentation);
    osmPresentationView.setText(getString(R.string.osm_presentation, dataVersion));
    Linkify.addLinks(osmPresentationView, Linkify.WEB_URLS);
    Linkify.addLinks((TextView) root.findViewById(R.id.pimaps_independent), Linkify.WEB_URLS);

    setupItem(R.id.code_repo, root);
    setupItem(R.id.report, root);
    setupItem(R.id.faq, root);
    setupItem(R.id.copyright, root);
    setupItem(R.id.privacy_policy, root);

    ViewCompat.setOnApplyWindowInsetsListener(root, new ScrollableContentInsetsListener(root));

    return root;
  }

  @Override
  public void onClick(View v)
  {
    final int id = v.getId();
    if (id == R.id.code_repo)
      Utils.openUrl(requireActivity(), Constants.Url.PIMAPS_GITHUB);
    else if (id == R.id.report)
      Utils.openUrl(requireActivity(), Constants.Url.PIMAPS_ISSUES);
    else if (id == R.id.faq)
      ((HelpActivity) requireActivity()).stackFragment(FaqFragment.class, getString(R.string.faq), null);
    else if (id == R.id.copyright)
      ((HelpActivity) requireActivity()).stackFragment(CopyrightFragment.class, getString(R.string.copyright), null);
    else if (id == R.id.privacy_policy)
      ((HelpActivity) requireActivity()).stackFragment(PiMapsPrivacyFragment.class, getString(R.string.privacy_policy),
                                                       null);
  }
}
