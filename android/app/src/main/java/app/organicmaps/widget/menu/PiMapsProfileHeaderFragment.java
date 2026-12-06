package app.organicmaps.widget.menu;

import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import app.organicmaps.R;
import app.organicmaps.editor.ProfileActivity;
import app.organicmaps.sdk.editor.OsmOAuth;

/**
 * PiMaps: header of the profile sheet (opened from the avatar). Shows the OpenStreetMap account, the only account
 * PiMaps uses: signed in, its name and initial; otherwise an invitation to sign in. A tap opens the account screen.
 */
public class PiMapsProfileHeaderFragment extends Fragment
{
  @Nullable
  @Override
  public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                           @Nullable Bundle savedInstanceState)
  {
    return inflater.inflate(R.layout.pimaps_profile_header, container, false);
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    view.setOnClickListener(v -> {
      if (app.organicmaps.editor.PiMapsOsmAvailability.check(requireContext()))
        startActivity(new Intent(requireActivity(), ProfileActivity.class));
    });
  }

  @Override
  public void onResume()
  {
    super.onResume();
    final View view = getView();
    if (view == null)
      return;
    final TextView name = view.findViewById(R.id.pimaps_profile_name);
    final TextView state = view.findViewById(R.id.pimaps_profile_state);
    final TextView initial = view.findViewById(R.id.pimaps_profile_initial);
    final View icon = view.findViewById(R.id.pimaps_profile_icon);
    final String user = OsmOAuth.isAuthorized() ? OsmOAuth.getUsername() : null;
    if (!TextUtils.isEmpty(user))
    {
      name.setText(user);
      state.setText(R.string.pimaps_profile_signed_in);
      initial.setText(user.substring(0, 1).toUpperCase(java.util.Locale.getDefault()));
      initial.setVisibility(View.VISIBLE);
      icon.setVisibility(View.GONE);
    }
    else
    {
      name.setText(R.string.pimaps_profile_title);
      state.setText(R.string.pimaps_profile_signed_out);
      initial.setVisibility(View.GONE);
      icon.setVisibility(View.VISIBLE);
    }
  }
}
