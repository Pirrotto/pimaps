package app.organicmaps.settings;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.TwoStatePreference;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.maplayer.traffic.TrafficManager;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.routing.RoutingOptions;
import app.organicmaps.sdk.settings.UnitLocale;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.util.Utils;

@Keep
public class NavigationSettingsFragment extends BaseXmlSettingsFragment
{
  @Override
  protected int getXmlResources()
  {
    return R.xml.prefs_navigation;
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);

    initMeasureUnitsPrefsCallbacks();
    initPerspectivePrefsCallbacks();
    initAutoZoomPrefsCallbacks();
    initAndroidAutoSupportPrefsCallback();
    initAutoRerouteCallback();
    initTrafficApiKeyPref();
    initShareLogsPref();
  }

  // PiMaps: TomTom key for real-time traffic. Kept only on the device (core settings), never in the APK.
  private void initTrafficApiKeyPref()
  {
    final Preference pref = getPreference(getString(R.string.pref_tomtom_api_key));
    updateTrafficApiKeySummary(pref);
    // Guided screen: steps without a key, paste, test request and today's request count.
    pref.setOnPreferenceClickListener(p -> {
      PiMapsTomTomKeyDialog.show(requireContext(), () -> {
        updateTrafficApiKeySummary(pref);
        updateTrafficStatus();
      });
      return true;
    });

    final Preference status = getPreference(getString(R.string.pref_traffic_status));
    status.setOnPreferenceClickListener(p -> {
      updateTrafficStatus();
      return true;
    });
    updateTrafficStatus();

    // PiMaps: traffic only while navigating (kept by the core, not in SharedPreferences).
    final androidx.preference.TwoStatePreference onlyNav = getPreference(getString(R.string.pref_pimaps_traffic_only_nav));
    onlyNav.setChecked(TrafficManager.INSTANCE.isOnlyInNavigation());
    onlyNav.setOnPreferenceChangeListener((p, value) -> {
      TrafficManager.INSTANCE.setOnlyInNavigation((Boolean) value);
      updateTrafficStatus();
      return true;
    });
    // PiMaps: Google traffic needs explicit consent each time it is turned on; off stops everything at once.
    final androidx.preference.TwoStatePreference google =
        getPreference(getString(R.string.pref_pimaps_google_traffic));
    google.setOnPreferenceChangeListener((p, value) -> {
      if (!(Boolean) value)
      {
        requireView().post(() -> app.organicmaps.routing.PiMapsGoogleTraffic.get().revoke());
        return true;
      }
      new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
          .setTitle(R.string.pimaps_google_consent_title)
          .setMessage(R.string.pimaps_google_consent_message)
          .setPositiveButton(R.string.pimaps_google_consent_accept, (d, w) -> {
            // A new consent also lifts a suspension after repeated errors.
            app.organicmaps.routing.PiMapsGoogleTraffic.resetSuspension(requireContext());
            google.setChecked(true);
          })
          .setNegativeButton(R.string.pimaps_google_consent_cancel, null)
          .show();
      // Stays off until "Accept".
      return false;
    });
    initChimePrefs();
    initCarSpeedPref();
    final Preference alternatives = getPreference(getString(R.string.pref_pimaps_route_alternatives));
    alternatives.setOnPreferenceChangeListener((p, value) -> {
      app.organicmaps.routing.PiMapsRouteOptions.get().onSettingChanged((Boolean) value);
      return true;
    });
    final Preference enforcement = getPreference(getString(R.string.pref_pimaps_enforcement_alerts));
    enforcement.setOnPreferenceChangeListener((p, value) -> {
      // Redraw the pins once the new value is stored.
      requireView().post(() -> app.organicmaps.routing.PiMapsIncidents.get().refreshMarks());
      return true;
    });
  }

  // PiMaps (tunnels): whether the car's wheel speed may be read through Android Auto. A tap asks right here on
  // the phone (the permission is a normal runtime permission); Android Auto also asks at its next connection.
  private final androidx.activity.result.ActivityResultLauncher<String[]> mCarSpeedLauncher = registerForActivityResult(
      new androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
      this::onCarSpeedResult);

  // PiMaps: "Listen" plays the route-change sound once; the switch itself is a plain stored preference.
  private void initChimePrefs()
  {
    final Preference listen = getPreference(getString(R.string.pref_pimaps_route_chime_listen));
    listen.setOnPreferenceClickListener(p -> {
      app.organicmaps.routing.PiMapsChime.get().preview(requireContext());
      return true;
    });
  }

  private void initCarSpeedPref()
  {
    final Preference pref = getPreference(getString(R.string.pref_pimaps_car_speed));
    final boolean granted = app.organicmaps.car.util.PiMapsCarSpeed.isGranted(requireContext());
    pref.setSummary(granted ? R.string.pimaps_car_speed_granted : R.string.pimaps_car_speed_denied);
    pref.setOnPreferenceClickListener(p -> {
      if (app.organicmaps.car.util.PiMapsCarSpeed.isGranted(requireContext()))
      {
        p.setSummary(R.string.pimaps_car_speed_granted);
        return true;
      }
      app.organicmaps.car.util.PiMapsCarSpeed.askAgain(requireContext());
      p.setSummary(R.string.pimaps_car_speed_pending);
      mCarSpeedLauncher.launch(new String[] {app.organicmaps.car.util.PiMapsCarSpeed.PERMISSION_SPEED,
                                             app.organicmaps.car.util.PiMapsCarSpeed.PERMISSION_MILEAGE});
      return true;
    });
  }

  private void onCarSpeedResult(@NonNull java.util.Map<String, Boolean> result)
  {
    if (!isAdded())
      return;
    final Preference pref = getPreference(getString(R.string.pref_pimaps_car_speed));
    if (app.organicmaps.car.util.PiMapsCarSpeed.isGranted(requireContext()))
    {
      app.organicmaps.sdk.util.log.Logger.i("PiMapsCarSpeed", "Car speed: permission granted on the phone");
      pref.setSummary(R.string.pimaps_car_speed_granted);
      return;
    }
    // No dialog any more (refused before, or "don't ask again"): the app's permission page, where it can be allowed.
    if (!shouldShowRequestPermissionRationale(app.organicmaps.car.util.PiMapsCarSpeed.PERMISSION_SPEED))
    {
      app.organicmaps.sdk.util.log.Logger.i("PiMapsCarSpeed",
                                            "Car speed: no dialog on the phone, opening app settings");
      try
      {
        startActivity(new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                 android.net.Uri.fromParts("package", requireContext().getPackageName(),
                                                                           null)));
      }
      catch (android.content.ActivityNotFoundException e)
      {
        app.organicmaps.sdk.util.log.Logger.w("PiMapsCarSpeed", "Car speed: app settings not available");
      }
    }
    pref.setSummary(R.string.pimaps_car_speed_pending);
  }

  // Back from the app's permission page: show the current state.
  private void updateCarSpeedSummary()
  {
    final Preference pref = findPreference(getString(R.string.pref_pimaps_car_speed));
    if (pref != null && app.organicmaps.car.util.PiMapsCarSpeed.isGranted(requireContext()))
      pref.setSummary(R.string.pimaps_car_speed_granted);
  }

  // PiMaps: one entry to turn logging on and, later, share the zipped log.
  private final androidx.activity.result.ActivityResultLauncher<app.organicmaps.util.SharingUtils.SharingIntent>
      mShareLogsLauncher = app.organicmaps.util.SharingUtils.RegisterLauncher(this);

  private void initShareLogsPref()
  {
    final Preference pref = getPreference(getString(R.string.pref_pimaps_share_logs));
    updateShareLogsSummary(pref);
    pref.setOnPreferenceClickListener(p -> {
      final app.organicmaps.sdk.util.log.LogsManager logs = app.organicmaps.sdk.util.log.LogsManager.INSTANCE;
      if (!logs.isFileLoggingEnabled())
      {
        if (logs.setFileLoggingEnabled(true))
        {
          androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext())
              .edit()
              .putBoolean(getString(R.string.pref_enable_logging), true)
              .apply();
          android.widget.Toast
              .makeText(requireContext(), R.string.pimaps_logging_enabled, android.widget.Toast.LENGTH_LONG)
              .show();
        }
        updateShareLogsSummary(pref);
        return true;
      }
      app.organicmaps.util.Utils.sharePiMapsLogs(mShareLogsLauncher, requireActivity());
      return true;
    });
  }

  private void updateShareLogsSummary(@NonNull Preference pref)
  {
    pref.setSummary(app.organicmaps.sdk.util.log.LogsManager.INSTANCE.isFileLoggingEnabled()
                        ? R.string.pimaps_share_logs_on
                        : R.string.pimaps_share_logs_off);
  }

  /** PiMaps: one localized line per source, so it reads the same whatever the core reports. */
  private void updateTrafficStatus()
  {
    final Preference status = getPreference(getString(R.string.pref_traffic_status));
    String tomtom = TrafficManager.INSTANCE.getDiagnostics();
    if ("Traffic layer off".equals(tomtom))
      tomtom = getString(R.string.pimaps_status_layer_off);
    else if ("Waiting for the first update".equals(tomtom))
      tomtom = getString(R.string.pimaps_status_waiting);
    final StringBuilder sb = new StringBuilder(getString(R.string.pimaps_status_tomtom, tomtom));
    sb.append('\n').append(getString(R.string.pimaps_status_incidents,
                                      app.organicmaps.routing.PiMapsIncidents.get().getRequestsToday()));
    final String google = app.organicmaps.routing.PiMapsGoogleTraffic.get().getStatus(requireContext());
    if (!google.isEmpty())
      sb.append('\n').append(google);
    status.setSummary(sb.toString());
  }

  private void updateTrafficApiKeySummary(@NonNull Preference pref)
  {
    if (!TrafficManager.INSTANCE.hasApiKey())
    {
      pref.setSummary(R.string.pimaps_traffic_key_missing);
      return;
    }
    pref.setSummary(getString(R.string.pimaps_traffic_key_set) + "\n"
                    + getString(R.string.pimaps_key_requests_today, TrafficManager.INSTANCE.getRequestsToday()));
  }

  @Override
  public void onResume()
  {
    super.onResume();
    updateVoiceInstructionsPrefsSummary();
    updateRoutingSettingsPrefsSummary();
    updateTrafficStatus();
    updateCarSpeedSummary();
  }

  @Override
  public boolean onPreferenceTreeClick(Preference preference)
  {
    final String key = preference.getKey();
    if (key == null)
      return super.onPreferenceTreeClick(preference);

    if (key.equals(getString(R.string.pref_tts_screen)))
    {
      getSettingsActivity().stackFragment(VoiceInstructionsSettingsFragment.class,
                                          getString(R.string.pref_tts_enable_title), null);
    }
    else if (key.equals(getString(R.string.pref_android_auto_support)))
    {
      // PiMaps: no CoMaps support page; the summary already says what to do.
      if (!Utils.isAndroidAutoSupported(requireContext()))
        android.widget.Toast.makeText(requireContext(), R.string.pimaps_aa_summary_no, android.widget.Toast.LENGTH_LONG)
            .show();
    }
    return super.onPreferenceTreeClick(preference);
  }

  private void updateVoiceInstructionsPrefsSummary()
  {
    final Preference pref = getPreference(getString(R.string.pref_tts_screen));
    pref.setSummary(Config.TTS.isEnabled() ? R.string.on : R.string.off);
  }

  private void initAutoRerouteCallback()
  {
    TwoStatePreference autoReroutePref =
        getPreference(getString(app.organicmaps.sdk.R.string.pref_enable_auto_reroute));
    Framework.nativeSetAutoReroute(autoReroutePref.isChecked());

    autoReroutePref.setOnPreferenceChangeListener((preference, value) -> {
      Framework.nativeSetAutoReroute((boolean) value);
      return true;
    });
  }

  private void updateRoutingSettingsPrefsSummary()
  {
    final Preference pref = getPreference(getString(R.string.prefs_routing));
    pref.setSummary(RoutingOptions.hasAnyOptions(RoutingController.get().getLastRouterType()) ? R.string.on
                                                                                              : R.string.off);
  }

  private void initMeasureUnitsPrefsCallbacks()
  {
    final Preference pref = getPreference(getString(R.string.pref_munits));
    ((ListPreference) pref).setValue(String.valueOf(UnitLocale.getUnits()));
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      UnitLocale.setUnits(Integer.parseInt((String) newValue));
      return true;
    });
  }

  private void initPerspectivePrefsCallbacks()
  {
    final TwoStatePreference pref = getPreference(getString(R.string.pref_3d));
    final Framework.Params3dMode _3d = new Framework.Params3dMode();
    Framework.nativeGet3dMode(_3d);
    pref.setChecked(_3d.enabled);
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      Framework.Params3dMode current = new Framework.Params3dMode();
      Framework.nativeGet3dMode(current);
      Framework.nativeSet3dMode((Boolean) newValue, current.buildings);
      return true;
    });
  }

  private void initAutoZoomPrefsCallbacks()
  {
    final TwoStatePreference pref = getPreference(getString(R.string.pref_auto_zoom));
    boolean autozoomEnabled = Framework.nativeGetAutoZoomEnabled();
    pref.setChecked(autozoomEnabled);
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      Framework.nativeSetAutoZoomEnabled((boolean) newValue);
      return true;
    });
  }

  private void initAndroidAutoSupportPrefsCallback()
  {
    Preference aASupportPref = getPreference(getString(R.string.pref_android_auto_support));
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
    {
      boolean androidAutoState = Utils.isAndroidAutoSupported(requireContext());
      aASupportPref.setSummary(androidAutoState ? R.string.pimaps_aa_summary_yes : R.string.pimaps_aa_summary_no);
    }
    else
    {
      aASupportPref.setVisible(false);
    }
  }
}
