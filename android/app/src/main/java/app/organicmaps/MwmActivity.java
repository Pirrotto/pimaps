package app.organicmaps;

import static android.Manifest.permission.ACCESS_COARSE_LOCATION;
import static android.Manifest.permission.ACCESS_FINE_LOCATION;
import static android.Manifest.permission.POST_NOTIFICATIONS;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static app.organicmaps.leftbutton.LeftButtonsHolder.BUTTON_ADD_PLACE_CODE;
import static app.organicmaps.leftbutton.LeftButtonsHolder.BUTTON_HELP_CODE;
import static app.organicmaps.leftbutton.LeftButtonsHolder.BUTTON_RECORD_TRACK_CODE;
import static app.organicmaps.leftbutton.LeftButtonsHolder.BUTTON_SETTINGS_CODE;
import static app.organicmaps.sdk.location.LocationState.FOLLOW;
import static app.organicmaps.sdk.location.LocationState.FOLLOW_AND_ROTATE;
import static app.organicmaps.sdk.location.LocationState.LOCATION_TAG;
import static app.organicmaps.sdk.util.PowerManagment.POWER_MANAGEMENT_TAG;
import static app.organicmaps.sdk.util.Utils.dimen;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.location.Location;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Toast;
import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.IntentSenderRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.CallSuper;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
import androidx.lifecycle.ViewModelProvider;
import androidx.preference.PreferenceManager;
import app.organicmaps.api.Const;
import app.organicmaps.backup.PeriodicBackupRunner;
import app.organicmaps.base.BaseMwmFragmentActivity;
import app.organicmaps.base.OnBackPressListener;
import app.organicmaps.bookmarks.BookmarkCategoriesActivity;
import app.organicmaps.downloader.DownloaderActivity;
import app.organicmaps.downloader.DownloaderFragment;
import app.organicmaps.downloader.OnmapDownloader;
import app.organicmaps.editor.EditorActivity;
import app.organicmaps.editor.EditorHostFragment;
import app.organicmaps.editor.FeatureCategoryActivity;
import app.organicmaps.help.HelpActivity;
import app.organicmaps.intent.Factory;
import app.organicmaps.intent.IntentProcessor;
import app.organicmaps.leftbutton.LeftButton;
import app.organicmaps.leftbutton.LeftButtonsHolder;
import app.organicmaps.leftbutton.LeftToggleButton;
import app.organicmaps.location.TrackRecordingService;
import app.organicmaps.maplayer.MapButtonsController;
import app.organicmaps.maplayer.MapButtonsViewModel;
import app.organicmaps.maplayer.ToggleMapLayerFragment;
import app.organicmaps.routing.DirectionsPreviewBottomSheet;
import app.organicmaps.routing.ManageRouteBottomSheet;
import app.organicmaps.routing.NavigationController;
import app.organicmaps.routing.NavigationService;
import app.organicmaps.routing.RoutePreviewController;
import app.organicmaps.routing.RoutePreviewPanelController;
import app.organicmaps.routing.RoutingBottomMenuListener;
import app.organicmaps.routing.RoutingErrorDialogFragment;
import app.organicmaps.routing.RoutingPlanFragment;
import app.organicmaps.routing.RoutingPlanInplaceController;
import app.organicmaps.sdk.ChoosePositionMode;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.MapController;
import app.organicmaps.sdk.MapRenderingListener;
import app.organicmaps.sdk.PlacePageActivationListener;
import app.organicmaps.sdk.Router;
import app.organicmaps.sdk.bookmarks.data.BookmarkManager;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.display.DisplayChangedListener;
import app.organicmaps.sdk.display.DisplayManager;
import app.organicmaps.sdk.display.DisplayType;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.downloader.UpdateInfo;
import app.organicmaps.sdk.editor.Editor;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.LocationListener;
import app.organicmaps.sdk.location.LocationState;
import app.organicmaps.sdk.location.SensorListener;
import app.organicmaps.sdk.location.TrackRecorder;
import app.organicmaps.sdk.maplayer.isolines.IsolinesState;
import app.organicmaps.sdk.routing.RouteMarkType;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.routing.RoutingInfo;
import app.organicmaps.sdk.routing.RoutingOptions;
import app.organicmaps.sdk.search.SearchEngine;
import app.organicmaps.sdk.settings.RoadType;
import app.organicmaps.sdk.settings.UnitLocale;
import app.organicmaps.sdk.sound.TtsPlayer;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.sdk.util.LocationUtils;
import app.organicmaps.sdk.util.PowerManagment;
import app.organicmaps.sdk.util.log.Logger;
import app.organicmaps.sdk.widget.placepage.PlacePageData;
import app.organicmaps.search.FloatingSearchToolbarController;
import app.organicmaps.search.SearchActivity;
import app.organicmaps.search.SearchFragment;
import app.organicmaps.settings.RoutingOptionsActivity;
import app.organicmaps.settings.SettingsActivity;
import app.organicmaps.util.SharingUtils;
import app.organicmaps.util.ThemeSwitcher;
import app.organicmaps.util.ThemeUtils;
import app.organicmaps.util.UiUtils;
import app.organicmaps.util.Utils;
import app.organicmaps.util.bottomsheet.MenuBottomSheetFragment;
import app.organicmaps.util.bottomsheet.MenuBottomSheetItem;
import app.organicmaps.widget.StackedButtonsDialog;
import app.organicmaps.widget.menu.MainMenu;
import app.organicmaps.widget.placepage.PlacePageController;
import app.organicmaps.widget.placepage.PlacePageViewModel;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import java.util.ArrayList;
import java.util.Objects;

public class MwmActivity extends BaseMwmFragmentActivity
    implements PlacePageActivationListener, MapRenderingListener, RoutingController.Container, LocationListener,
               SensorListener, LocationState.ModeChangeListener, RoutingPlanInplaceController.RoutingPlanListener,
               RoutingBottomMenuListener, BookmarkManager.BookmarksLoadingListener,
               FloatingSearchToolbarController.SearchToolbarListener,
               MenuBottomSheetFragment.MenuBottomSheetInterfaceWithHeader,
               PlacePageController.PlacePageRouteSettingsListener, MapButtonsController.MapButtonClickListener,
               DisplayChangedListener
{
  private static final String TAG = MwmActivity.class.getSimpleName();

  public static final String EXTRA_COUNTRY_ID = "country_id";
  public static final String EXTRA_CATEGORY_ID = "category_id";
  public static final String EXTRA_BOOKMARK_ID = "bookmark_id";
  public static final String EXTRA_TRACK_ID = "track_id";
  public static final String EXTRA_UPDATE_THEME = "update_theme";
  // PiMaps: "home" or "work" to start a route there from the current position.
  public static final String EXTRA_PIMAPS_ROUTE_TO = "pimaps_route_to";
  private static final String EXTRA_CONSUMED = "mwm.extra.intent.processed";
  private boolean mPreciseLocationDialogShown = false;

  private static final String[] DOCKED_FRAGMENTS = {SearchFragment.class.getName(), DownloaderFragment.class.getName(),
                                                    RoutingPlanFragment.class.getName(), EditorHostFragment.class.getName()};

  public final ActivityResultLauncher<Intent> startRoutingOptionsForResult =
      registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), activityResult -> {
        if (activityResult.getResultCode() == Activity.RESULT_OK)
          rebuildLastRoute();
      });

  private static final String MAIN_MENU_ID = "MAIN_MENU_BOTTOM_SHEET";
  // PiMaps: profile sheet opened from the avatar (separate from the "More" menu).
  private static final String PROFILE_MENU_ID = "PIMAPS_PROFILE_BOTTOM_SHEET";
  private static final String LAYERS_MENU_ID = "LAYERS_MENU_BOTTOM_SHEET";

  private static final String POWER_SAVE_DISCLAIMER_SHOWN = "POWER_SAVE_DISCLAIMER_SHOWN";

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private MapController mMapController;

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private RoutePreviewController mRoutePreviewController;

  private View mPointChooser;
  private MaterialToolbar mPointChooserToolbar;

  private RoutingPlanInplaceController mRoutingPlanInplaceController;
  @Nullable
  private RoutePreviewPanelController mRoutePreviewPanelController;

  private NavigationController mNavigationController;

  private MainMenu mMainMenu;

  private PanelAnimator mPanelAnimator;
  @Nullable
  private OnmapDownloader mOnmapDownloader;
  private boolean mIsTabletLayout;
  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private FloatingSearchToolbarController mSearchController;

  private boolean mRestoreRoutingPlanFragmentNeeded;
  @Nullable
  private Bundle mSavedForTabletState;
  private String mDonatesUrl;

  private int mNavBarHeight;

  private LeftButtonsHolder buttonsHolder;

  private PlacePageViewModel mPlacePageViewModel;
  private MapButtonsViewModel mMapButtonsViewModel;
  private MapButtonsController.LayoutMode mPreviousMapLayoutMode;

  @Nullable
  private WindowInsetsCompat mCurrentWindowInsets;

  @Nullable
  private Dialog mLocationErrorDialog;

  @Nullable
  private Dialog mAlertDialog;

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private ActivityResultLauncher<String[]> mLocationPermissionRequest;
  private boolean mLocationPermissionRequestedForRecording = false;

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private ActivityResultLauncher<String> mPostNotificationPermissionRequest;

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private ActivityResultLauncher<IntentSenderRequest> mLocationResolutionRequest;
  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private ActivityResultLauncher<SharingUtils.SharingIntent> mShareLauncher;
  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private ActivityResultLauncher<Intent> mPowerSaveSettings;
  @NonNull
  private ActivityResultLauncher<Intent> mSettingsLauncher;
  @NonNull
  private boolean mPowerSaveDisclaimerShown = false;

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private DisplayManager mDisplayManager;

  private PeriodicBackupRunner backupRunner;

  private ManageRouteBottomSheet mManageRouteBottomSheet;

  private DirectionsPreviewBottomSheet mDirectionsPreviewBottomSheet;

  private static int mLastUiMode = Configuration.UI_MODE_TYPE_UNDEFINED;

  public interface LeftAnimationTrackListener
  {
    void onTrackStarted(boolean collapsed);

    void onTrackFinished(boolean collapsed);

    void onTrackLeftAnimation(float offset);
  }

  public static Intent createShowMapIntent(@NonNull Context context, @Nullable String countryId)
  {
    return new Intent(context, DownloadResourcesLegacyActivity.class).putExtra(EXTRA_COUNTRY_ID, countryId);
  }

  @Override
  public void onRenderingCreated()
  {
    checkMeasurementSystem();
  }

  @Override
  @Keep
  public void onRenderingInitializationFinished()
  {
    ThemeSwitcher.INSTANCE.restart(true);

    Framework.nativeRestoreDownloadQueue();

    if (RoutingController.get().isPlanning())
      onPlanningStarted();
    else if (RoutingController.get().isNavigating())
      onNavigationStarted();
    else if (RoutingController.get().hasSavedRoute())
      RoutingController.get().restoreRoute();

    if (TrackRecorder.nativeIsTrackRecordingEnabled() && !startTrackRecording())
    {
      // The user has revoked location permissions in the system settings, causing the app to
      // restart while recording was active. Save the recorded data and stop the recording.
      saveAndStopTrackRecording();
    }

    processIntent();
  }

  /**
   * Process intents AFTER rendering is initialized.
   */
  private void processIntent()
  {
    if (!Map.isEngineCreated())
      throw new AssertionError("Must be called with initialized Drape");

    final Intent intent = getIntent();
    if (intent == null || intent.getBooleanExtra(EXTRA_CONSUMED, false))
      return;
    intent.putExtra(EXTRA_CONSUMED, true);

    final String routeTo = intent.getStringExtra(EXTRA_PIMAPS_ROUTE_TO);
    if (routeTo != null)
    {
      final MapObject place = app.organicmaps.util.HomeWork.get(this, routeTo);
      if (place != null)
        startLocationToPoint(place);
      return;
    }

    final long categoryId = intent.getLongExtra(EXTRA_CATEGORY_ID, -1);
    final long bookmarkId = intent.getLongExtra(EXTRA_BOOKMARK_ID, -1);
    final long trackId = intent.getLongExtra(EXTRA_TRACK_ID, -1);
    if (bookmarkId != -1)
    {
      Objects.requireNonNull(BookmarkManager.INSTANCE.getBookmarkInfo(bookmarkId));
      BookmarkManager.INSTANCE.showBookmarkOnMap(bookmarkId);
      return;
    }
    else if (trackId != -1)
    {
      Objects.requireNonNull(BookmarkManager.INSTANCE.getTrack(trackId));
      Framework.nativeShowTrackRect(trackId);
      return;
    }
    else if (categoryId != -1)
    {
      BookmarkManager.INSTANCE.showBookmarkCategoryOnMap(categoryId);
      return;
    }

    final String countryId = intent.getStringExtra(EXTRA_COUNTRY_ID);
    if (countryId != null)
    {
      Framework.nativeShowCountry(countryId, false);
      return;
    }

    final IntentProcessor[] mIntentProcessors = {
        new Factory.UrlProcessor(),
        new Factory.KmzKmlProcessor(),
    };
    for (IntentProcessor ip : mIntentProcessors)
    {
      if (ip.process(intent, this))
        break;
    }
  }

  private static void checkMeasurementSystem()
  {
    UnitLocale.initializeCurrentUnits();
  }

  @Override
  protected int getFragmentContentResId()
  {
    return (mIsTabletLayout ? R.id.fragment_container : super.getFragmentContentResId());
  }

  @Nullable
  Fragment getFragment(Class<? extends Fragment> clazz)
  {
    if (!mIsTabletLayout)
      throw new IllegalStateException("Must be called for tablets only!");

    return getSupportFragmentManager().findFragmentByTag(clazz.getName());
  }

  void replaceFragmentInternal(Class<? extends Fragment> fragmentClass, Bundle args)
  {
    super.replaceFragment(fragmentClass, args, null);
  }

  @Override
  public void replaceFragment(@NonNull Class<? extends Fragment> fragmentClass, @Nullable Bundle args,
                              @Nullable Runnable completionListener)
  {
    if (mPanelAnimator.isVisible() && getFragment(fragmentClass) != null)
    {
      if (completionListener != null)
        completionListener.run();
      return;
    }

    mPanelAnimator.show(fragmentClass, args, completionListener);
  }

  private void showBookmarks()
  {
    BookmarkCategoriesActivity.start(this);
  }

  private void onAddPlace()
  {
    showPositionChooserForEditor(false, false);
  }

  private void showHelp()
  {
    Intent intent = new Intent(this, HelpActivity.class);
    startActivity(intent);
  }

  // PiMaps: entry points for the top search bar, quick chips and "Go" button.
  public void pimapsShowSearch(@NonNull String query)
  {
    showSearch(query);
  }

  public void pimapsRouteTo(@NonNull String homeWorkType)
  {
    final MapObject place = app.organicmaps.util.HomeWork.get(this, homeWorkType);
    if (place == null)
    {
      android.widget.Toast
          .makeText(this,
                    app.organicmaps.util.HomeWork.HOME.equals(homeWorkType) ? R.string.pimaps_home_not_set
                                                                            : R.string.pimaps_work_not_set,
                    android.widget.Toast.LENGTH_LONG)
          .show();
      return;
    }
    startLocationToPoint(place);
  }

  public void pimapsOpenRoutePlanner()
  {
    startLocationToPoint(null);
  }

  // ---------------------------------------------------------------- PiMaps voice search

  private final androidx.activity.result.ActivityResultLauncher<android.content.Intent> mPimapsVoiceLauncher =
      registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
                                result -> {
                                  if (result.getResultCode() != RESULT_OK || result.getData() == null)
                                    return;
                                  final String text =
                                      app.organicmaps.util.InputUtils.getBestRecognitionResult(result.getData());
                                  if (!TextUtils.isEmpty(text))
                                    showSearch(text);
                                });

  /** Microphone in the search bar: dictate the destination, then show the search results. */
  public void pimapsVoiceSearch()
  {
    if (!app.organicmaps.util.InputUtils.isVoiceInputSupported(this))
    {
      showSearch("");
      return;
    }
    try
    {
      mPimapsVoiceLauncher.launch(
          app.organicmaps.util.InputUtils.createIntentForVoiceRecognition(getString(R.string.pimaps_dictate)));
    }
    catch (android.content.ActivityNotFoundException e)
    {
      showSearch("");
    }
  }

  // ---------------------------------------------------------------- PiMaps incidents and reports

  @Nullable
  private View mPimapsIncidentCard;
  // PiMaps: attribution pill bottom-left on the map (state in PiMapsAttribution).
  @Nullable
  private app.organicmaps.widget.PiMapsAttributionPill mPimapsAttribution;
  private final app.organicmaps.util.PiMapsAttribution.Listener mPimapsAttributionListener =
      text -> pimapsShowAttribution();
  // PiMaps: closes the visible card without running its actions; id of the closure question it shows, else -1.
  @Nullable
  private Runnable mPimapsCardDismiss;
  private long mPimapsClosureCardId = -1;

  private final app.organicmaps.routing.PiMapsIncidents.Listener mPimapsIncidentListener =
      this::pimapsShowIncidentCard;

  /** "!" button during navigation: one tap on a kind saves a report at the current position. */
  public void pimapsShowReportDialog()
  {
    final int[] kinds = app.organicmaps.routing.PiMapsIncidents.get().reportableKinds(this);
    final CharSequence[] titles = new CharSequence[kinds.length];
    for (int i = 0; i < kinds.length; i++)
      titles[i] = getString(app.organicmaps.routing.PiMapsIncidents.titleRes(kinds[i]));
    new MaterialAlertDialogBuilder(this)
        .setTitle(R.string.pimaps_report_title)
        .setItems(titles, (dialog, which) -> {
          final boolean ok = app.organicmaps.routing.PiMapsIncidents.get().report(
              this, kinds[which], MwmApplication.from(this).getLocationHelper().getSavedLocation());
          android.widget.Toast
              .makeText(this, ok ? getString(R.string.pimaps_report_saved, titles[which])
                                 : getString(R.string.pimaps_report_no_location),
                        android.widget.Toast.LENGTH_SHORT)
              .show();
        })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private void pimapsShowIncidentCard(@NonNull app.organicmaps.routing.PiMapsIncidents.Incident incident,
                                      int meters)
  {
    String subtitle = getString(R.string.pimaps_incident_distance, meters);
    if (incident.mine)
      subtitle += " · " + getString(R.string.pimaps_report_mine);
    else if (!incident.description.isEmpty())
      subtitle += " · " + incident.description;
    if (incident.mine)
    {
      pimapsShowCard(app.organicmaps.routing.PiMapsIncidents.iconRes(incident.kind),
                     getString(app.organicmaps.routing.PiMapsIncidents.titleRes(incident.kind)), subtitle,
                     getString(R.string.pimaps_report_gone),
                     () -> app.organicmaps.routing.PiMapsIncidents.get().removeReport(this, incident.id),
                     getString(R.string.pimaps_report_still_there), null, 10_000, null);
    }
    else
    {
      pimapsShowCard(app.organicmaps.routing.PiMapsIncidents.iconRes(incident.kind),
                     getString(app.organicmaps.routing.PiMapsIncidents.titleRes(incident.kind)), subtitle, null, null,
                     null, null, 10_000, null);
    }
  }

  private final app.organicmaps.routing.PiMapsReroutePrompt.Listener mPimapsRerouteListener =
      new app.organicmaps.routing.PiMapsReroutePrompt.Listener() {
        @Override
        public void onRerouteSuggested(int delaySec)
        {
          pimapsShowRerouteCard(delaySec);
        }

        @Override
        public void onClosureSuggested(int distanceM, long id)
        {
          pimapsShowClosureCard(distanceM, id, false);
        }

        @Override
        public void onConfirmedClosureSuggested(int distanceM, long id)
        {
          pimapsShowClosureCard(distanceM, id, true);
        }

        @Override
        public void onClosureAnswered(long id)
        {
          pimapsDismissClosureCard(id);
        }
      };

  // PiMaps: "Have you arrived?" near the destination; a timeout counts as Continue.
  private final app.organicmaps.routing.PiMapsArrivalWatch.Listener mPimapsArrivalListener =
      () -> pimapsShowCard(R.drawable.ic_pimaps_home, getString(R.string.pimaps_arrived_question),
                           getString(R.string.pimaps_arrived_question_why), getString(R.string.pimaps_arrived_continue),
                           app.organicmaps.routing.PiMapsArrivalWatch::continueTrip,
                           getString(R.string.pimaps_arrived_end),
                           () -> app.organicmaps.routing.PiMapsArrivalWatch.endTrip(this), 20_000,
                           app.organicmaps.routing.PiMapsArrivalWatch::continueTrip);

  /** Traffic on the route: ask before re-planning, with the reason. A timeout counts as no. */
  private void pimapsShowRerouteCard(int delaySec)
  {
    final int minutes = Math.max(1, Math.round(delaySec / 60f));
    final app.organicmaps.routing.PiMapsReroutePrompt prompt = app.organicmaps.routing.PiMapsReroutePrompt.get();
    pimapsShowCard(app.organicmaps.routing.PiMapsIncidents.iconRes(app.organicmaps.routing.PiMapsIncidents.KIND_JAM),
                   getString(R.string.pimaps_reroute_title, minutes), getString(R.string.pimaps_reroute_why),
                   getString(R.string.pimaps_reroute_no), prompt::decline, getString(R.string.pimaps_reroute_yes),
                   prompt::accept, 15_000, prompt::decline);
  }

  /** PiMaps: creates the attribution pill (PiMapsAttribution follows the traffic layer switch). */
  private void pimapsInitAttribution()
  {
    final android.widget.RelativeLayout container = findViewById(R.id.map_container);
    if (container == null)
      return;
    final boolean night = (getResources().getConfiguration().uiMode
                           & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                          == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    mPimapsAttribution = new app.organicmaps.widget.PiMapsAttributionPill(this, night);
    mPimapsAttribution.setContentDescription(getString(R.string.pimaps_attribution_description));
    mPimapsAttribution.setOnClickListener(v -> startActivity(
        new Intent(this, app.organicmaps.help.HelpActivity.class)
            .putExtra(app.organicmaps.help.HelpActivity.EXTRA_OPEN_CREDITS, true)));
    final android.widget.RelativeLayout.LayoutParams lp = new android.widget.RelativeLayout.LayoutParams(
        android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.addRule(android.widget.RelativeLayout.ALIGN_PARENT_BOTTOM);
    lp.addRule(android.widget.RelativeLayout.ALIGN_PARENT_START);
    container.addView(mPimapsAttribution, lp);
  }

  /** PiMaps: shows the attribution above whatever panel is at the bottom; it fades by itself. */
  private void pimapsShowAttribution()
  {
    if (mPimapsAttribution == null)
      return;
    final View container = findViewById(R.id.map_container);
    final float density = getResources().getDisplayMetrics().density;
    int bottom = 0;
    for (int id : new int[] {R.id.menu_frame, R.id.nav_bottom_sheet})
    {
      final View panel = findViewById(id);
      if (panel != null && panel.isShown() && panel.getHeight() > 0 && container != null)
      {
        final int[] p = new int[2];
        final int[] c = new int[2];
        panel.getLocationInWindow(p);
        container.getLocationInWindow(c);
        bottom = Math.max(bottom, container.getHeight() - (p[1] - c[1]));
      }
    }
    final android.widget.RelativeLayout.LayoutParams lp =
        (android.widget.RelativeLayout.LayoutParams) mPimapsAttribution.getLayoutParams();
    final int margin = Math.round(8 * density);
    lp.setMarginStart(margin);
    lp.bottomMargin = bottom + margin;
    mPimapsAttribution.setLayoutParams(lp);
    mPimapsAttribution.show(app.organicmaps.util.PiMapsAttribution.get().text(this));
  }

  /** PiMaps: the first touch on the map (anywhere but the pill itself) fades the attribution. */
  @Override
  public boolean dispatchTouchEvent(android.view.MotionEvent ev)
  {
    if (mPimapsAttribution != null && ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN
        && mPimapsAttribution.isVisibleNow())
    {
      final android.graphics.Rect r = new android.graphics.Rect();
      mPimapsAttribution.getGlobalVisibleRect(r);
      if (!r.contains(Math.round(ev.getRawX()), Math.round(ev.getRawY())))
        mPimapsAttribution.fade();
    }
    return super.dispatchTouchEvent(ev);
  }

  /**
   * PiMaps: closure reported by TomTom where Google sees traffic moving; avoid it only on a yes. {@code confirmed}:
   * the second question, on a kept closure that now looks real ("The closure seems confirmed").
   */
  private void pimapsShowClosureCard(int distanceM, long id, boolean confirmed)
  {
    final app.organicmaps.routing.PiMapsReroutePrompt prompt = app.organicmaps.routing.PiMapsReroutePrompt.get();
    final String title = getString(confirmed ? R.string.pimaps_closure_confirmed : R.string.pimaps_closure_uncertain);
    final Runnable keep = confirmed ? () -> prompt.keepConfirmedClosure(id) : () -> prompt.keepClosure(id);
    final Runnable avoid = confirmed ? () -> prompt.acceptConfirmedClosure(id) : () -> prompt.acceptClosure(id);
    pimapsShowCard(
        app.organicmaps.routing.PiMapsIncidents.iconRes(app.organicmaps.routing.PiMapsIncidents.KIND_CLOSED), title,
        getString(confirmed ? R.string.pimaps_closure_confirmed_why : R.string.pimaps_closure_uncertain_why,
                  app.organicmaps.routing.PiMapsReroutePrompt.formatDistance(distanceM)),
        getString(R.string.pimaps_closure_keep), keep, getString(R.string.pimaps_closure_avoid), avoid, 15_000, keep);
    mPimapsClosureCardId = id;
  }

  /** PiMaps: the closure question {@code id} was answered elsewhere (car screen) or expired: close it silently. */
  private void pimapsDismissClosureCard(long id)
  {
    if (mPimapsClosureCardId != id || mPimapsCardDismiss == null)
      return;
    final Runnable dismiss = mPimapsCardDismiss;
    mPimapsCardDismiss = null;
    mPimapsClosureCardId = -1;
    dismiss.run();
  }

  /**
   * One popup card below the turn panel (glass surface). Buttons are optional; a tap on the card or the timeout
   * closes it and runs {@code onTimeout} (if any) only for the timeout or the tap.
   */
  private void pimapsShowCard(int iconRes, @NonNull CharSequence title, @NonNull CharSequence subtitle,
                              @Nullable CharSequence secondaryText, @Nullable Runnable onSecondary,
                              @Nullable CharSequence primaryText, @Nullable Runnable onPrimary, long timeoutMs,
                              @Nullable Runnable onTimeout)
  {
    final android.view.ViewGroup root = findViewById(android.R.id.content);
    if (root == null || isFinishing())
      return;
    if (mPimapsIncidentCard != null)
      root.removeView(mPimapsIncidentCard);
    final View card = getLayoutInflater().inflate(R.layout.pimaps_incident_card, root, false);
    // Eco mode: opaque surface instead of glass.
    if (app.organicmaps.util.PiMapsMotion.isEco(this) && card instanceof com.google.android.material.card.MaterialCardView)
      ((com.google.android.material.card.MaterialCardView) card)
          .setCardBackgroundColor(com.google.android.material.color.MaterialColors.getColor(
              card, com.google.android.material.R.attr.colorSurface));
    ((android.widget.ImageView) card.findViewById(R.id.pimaps_incident_icon)).setImageResource(iconRes);
    ((android.widget.TextView) card.findViewById(R.id.pimaps_incident_title)).setText(title);
    ((android.widget.TextView) card.findViewById(R.id.pimaps_incident_subtitle)).setText(subtitle);
    final boolean[] closed = {false};
    final Runnable remove = () -> {
      if (closed[0])
        return;
      closed[0] = true;
      app.organicmaps.util.PiMapsMotion.springOut(card, () -> {
        root.removeView(card);
        if (mPimapsIncidentCard == card)
          mPimapsIncidentCard = null;
      });
      if (mPimapsIncidentCard == card)
      {
        mPimapsCardDismiss = null;
        mPimapsClosureCardId = -1;
      }
    };
    final Runnable expire = () -> {
      if (!closed[0] && onTimeout != null)
        onTimeout.run();
      remove.run();
    };
    if (secondaryText != null || primaryText != null)
    {
      card.findViewById(R.id.pimaps_incident_actions).setVisibility(View.VISIBLE);
      final android.widget.Button secondary = card.findViewById(R.id.pimaps_incident_gone);
      final android.widget.Button primary = card.findViewById(R.id.pimaps_incident_keep);
      secondary.setVisibility(secondaryText != null ? View.VISIBLE : View.GONE);
      primary.setVisibility(primaryText != null ? View.VISIBLE : View.GONE);
      if (secondaryText != null)
      {
        secondary.setText(secondaryText);
        secondary.setOnClickListener(v -> {
          if (onSecondary != null && !closed[0])
            onSecondary.run();
          remove.run();
        });
      }
      if (primaryText != null)
      {
        primary.setText(primaryText);
        primary.setOnClickListener(v -> {
          if (onPrimary != null && !closed[0])
            onPrimary.run();
          remove.run();
        });
      }
    }
    card.setOnClickListener(v -> expire.run());
    // Just below the turn panel when navigating, otherwise below the status bar.
    final android.widget.FrameLayout.LayoutParams lp = (android.widget.FrameLayout.LayoutParams) card.getLayoutParams();
    final float density = getResources().getDisplayMetrics().density;
    int top = (int) (96 * density);
    final View turnPanel = findViewById(R.id.nav_top_frame);
    if (turnPanel != null && turnPanel.isShown() && turnPanel.getHeight() > 0)
    {
      final int[] loc = new int[2];
      turnPanel.getLocationInWindow(loc);
      final int[] rootLoc = new int[2];
      root.getLocationInWindow(rootLoc);
      top = loc[1] - rootLoc[1] + turnPanel.getHeight() + (int) (8 * density);
    }
    lp.topMargin = top;
    card.setLayoutParams(lp);
    root.addView(card);
    mPimapsIncidentCard = card;
    mPimapsCardDismiss = remove;
    mPimapsClosureCardId = -1;
    app.organicmaps.util.PiMapsMotion.springIn(card);
    card.postDelayed(expire, timeoutMs);
  }

  private void showSearch(String query)
  {
    closeSearchToolbar(false, true);
    if (mIsTabletLayout)
    {
      final Bundle args = new Bundle();
      args.putString(SearchActivity.EXTRA_QUERY, query);
      replaceFragment(SearchFragment.class, args, null);
    }
    else
    {
      SearchActivity.start(this, query);
    }
  }

  public void showEditor()
  {
    // TODO(yunikkk) think about refactoring. It probably should be called in editor.
    Editor.nativeStartEdit();
    if (mIsTabletLayout)
      replaceFragment(EditorHostFragment.class, null, null);
    else
      EditorActivity.start(this);
  }

  private void shareMyLocation()
  {
    final Location loc = MwmApplication.from(this).getLocationHelper().getSavedLocation();
    if (loc != null)
    {
      SharingUtils.shareLocation(this, loc);
      return;
    }

    dismissLocationErrorDialog();
    mLocationErrorDialog = new MaterialAlertDialogBuilder(MwmActivity.this)
                               .setMessage(R.string.unknown_current_position)
                               .setCancelable(true)
                               .setPositiveButton(R.string.ok, null)
                               .setOnDismissListener(dialog -> mLocationErrorDialog = null)
                               .show();
  }

  private void showDownloader(boolean openDownloaded)
  {
    final Bundle args = new Bundle();
    args.putBoolean(DownloaderActivity.EXTRA_OPEN_DOWNLOADED, openDownloaded);
    if (mIsTabletLayout)
    {
      closeSearchToolbar(false, true);
      replaceFragment(DownloaderFragment.class, args, null);
    }
    else
    {
      startActivity(new Intent(this, DownloaderActivity.class).putExtras(args));
    }
  }

  @Override
  public void onDisplayChangedToCar(@NonNull Runnable onTaskFinishedCallback)
  {
    startActivity(new Intent(this, MapPlaceholderActivity.class));
    mMapController.setOnDestroyListener(onTaskFinishedCallback);
    finish();
  }

  @Override
  public void onConfigurationChanged(@NonNull Configuration newConfig)
  {
    super.onConfigurationChanged(newConfig);

    final int newType = newConfig.uiMode & Configuration.UI_MODE_TYPE_MASK;
    final int oldType = mLastUiMode & Configuration.UI_MODE_TYPE_MASK;

    mLastUiMode = newConfig.uiMode;

    final boolean carModeChanged =
        newType != oldType && (newType == Configuration.UI_MODE_TYPE_CAR || oldType == Configuration.UI_MODE_TYPE_CAR);

    if (carModeChanged)
      return;

    makeNavigationBarTransparentInLightMode();
    recreate();
  }

  @SuppressLint("InlinedApi")
  @CallSuper
  @Override
  protected void onSafeCreate(@Nullable Bundle savedInstanceState)
  {
    super.onSafeCreate(savedInstanceState);

    mIsTabletLayout = getResources().getBoolean(R.bool.tabletLayout);

    if (!mIsTabletLayout)
      getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);

    setContentView(R.layout.activity_map);
    makeNavigationBarTransparentInLightMode();
    pimapsInitAttribution();

    mPlacePageViewModel = new ViewModelProvider(this).get(PlacePageViewModel.class);
    mMapButtonsViewModel = new ViewModelProvider(this).get(MapButtonsViewModel.class);
    mRoutePreviewController = new RoutePreviewController(this, mMapButtonsViewModel);
    // We don't need to manually handle removing the observers it follows the activity lifecycle
    mMapButtonsViewModel.getBottomButtonsHeight().observe(this, this::onMapBottomButtonsHeightChange);
    mMapButtonsViewModel.getLayoutMode().observe(this, this::initNavigationButtons);

    mSearchController = new FloatingSearchToolbarController(this, this);
    mSearchController.getToolbar().setBackground(ContextCompat.getDrawable(this, R.drawable.bg_search_radius));
    mSearchController.getToolbar().getViewTreeObserver();

    // Note: You must call registerForActivityResult() before the fragment or activity is created.
    mLocationPermissionRequest = registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(),
                                                           this::onLocationPermissionsResult);
    mLocationResolutionRequest = registerForActivityResult(new ActivityResultContracts.StartIntentSenderForResult(),
                                                           this::onLocationResolutionResult);
    mPostNotificationPermissionRequest = registerForActivityResult(new ActivityResultContracts.RequestPermission(),
                                                                   this::onPostNotificationPermissionResult);
    mPowerSaveSettings =
        registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), this::onPowerSaveResult);

    mSettingsLauncher =
        registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), this::onSettingsResult);

    mShareLauncher = SharingUtils.RegisterLauncher(this);

    mDisplayManager = MwmApplication.from(this).getDisplayManager();
    if (mDisplayManager.isCarDisplayUsed())
    {
      startActivity(new Intent(this, MapPlaceholderActivity.class));
      finish();
      return;
    }
    mDisplayManager.addListener(DisplayType.Device, this);

    final Intent intent = getIntent();
    final boolean isLaunchByDeepLink = intent != null && !intent.hasCategory(Intent.CATEGORY_LAUNCHER);
    initViews(isLaunchByDeepLink);
    updateViewsInsets();

    if (getIntent().getBooleanExtra(EXTRA_UPDATE_THEME, false))
      ThemeSwitcher.INSTANCE.restart(mMapController.isRenderingActive());

    /*
     * onRenderingInitializationFinished() hook is not called when MwmActivity is recreated with the already
     * initialized Drape engine. This can happen when the activity is swiped away from the most recent app lists
     * during navigation and then restarted from the launcher. Call this hook explicitly here to run operations
     * that require initialized Drape, such as restoring navigation and processing incoming intents.
     * https://github.com/organicmaps/organicmaps/issues/6712
     */
    if (Map.isEngineCreated())
      onRenderingInitializationFinished();

    backupRunner = new PeriodicBackupRunner(this);
  }

  private void onSettingsResult(ActivityResult activityResult)
  {
    if (activityResult.getResultCode() == Activity.RESULT_OK)
    {
      Intent data = activityResult.getData();
      if (data != null && data.hasExtra(MwmActivity.this.getString(R.string.pref_left_button)))
      {
        MapButtonsController mMapButtonsController =
            (MapButtonsController) getSupportFragmentManager().findFragmentById(R.id.map_buttons);
        if (mMapButtonsController != null)
        {
          mMapButtonsController.reloadLeftButton(buttonsHolder.getActiveButton());
        }
      }
    }
  }

  private void refreshLightStatusBar()
  {
    // PiMaps: the route planner is white now, so it keeps dark status bar icons by day.
    UiUtils.setLightStatusBar(this, !(ThemeUtils.isNightTheme()
                                      || ChoosePositionMode.get() != ChoosePositionMode.None));
  }

  private void updateViewsInsets()
  {
    ViewCompat.setOnApplyWindowInsetsListener(mPointChooser, (view, windowInsets) -> {
      UiUtils.setViewInsetsPaddingBottom(mPointChooser, windowInsets);
      UiUtils.setViewInsetsPaddingNoBottom(mPointChooserToolbar, windowInsets);
      final int trackRecorderOffset =
          TrackRecorder.nativeIsTrackRecordingEnabled() ? dimen(this, R.dimen.map_button_size) : 0;
      mNavBarHeight = isFullscreen() ? 0 : windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom;
      // For the first loading, set compass top margin to status bar size
      // The top inset will be then be updated by the routing controller
      if (mCurrentWindowInsets == null)
      {
        updateCompassOffset(trackRecorderOffset + windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top,
                            windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).right);
      }
      refreshLightStatusBar();
      updateBottomWidgetsOffset(windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).left);
      mCurrentWindowInsets = windowInsets;
      return windowInsets;
    });
  }

  private int getDownloadMapsCounter()
  {
    UpdateInfo info = MapManager.nativeGetUpdateInfo(null);
    return info == null ? 0 : info.filesCount;
  }

  private void initViews(boolean isLaunchByDeeplink)
  {
    mMapController = new MapController(findViewById(R.id.map), MwmApplication.from(this).getLocationHelper(), this,
                                       this::reportUnsupported, isLaunchByDeeplink);
    getLifecycle().addObserver(mMapController);

    initNavigationButtons();

    if (!mIsTabletLayout)
    {
      mRoutingPlanInplaceController = new RoutingPlanInplaceController(this, startRoutingOptionsForResult, this, this);
      mRoutePreviewPanelController =
          new RoutePreviewPanelController(findViewById(R.id.map_container), mRoutePreviewController::exitPreview);
      removeCurrentFragment(false);
    }

    mNavigationController =
        new NavigationController(this, v -> onSettingsOptionSelected(), v -> onTrackRecordingOptionSelected(),
                this::updateBottomWidgetsOffset);
    // TrafficManager.INSTANCE.attach(mNavigationController);

    initMainMenu();
    initOnmapDownloader();
    initPositionChooser();
  }

  @Nullable
  public String getPreviewedTurnInstruction()
  {
    return mRoutePreviewController.getPreviewedTurnInstruction();
  }

  public void exitRoutePreview()
  {
    mRoutePreviewController.exitPreview();
  }

  private void initPositionChooser()
  {
    mPointChooser = findViewById(R.id.position_chooser);
    if (mPointChooser == null)
      return;

    mPointChooserToolbar = mPointChooser.findViewById(R.id.toolbar_point_chooser);
    UiUtils.showHomeUpButton(mPointChooserToolbar);
    mPointChooserToolbar.setNavigationOnClickListener(v -> closePositionChooser());
    mPointChooser.findViewById(R.id.done).setOnClickListener(v -> {
      switch (ChoosePositionMode.get())
      {
      case Api:
        final Intent apiResult = new Intent();
        final double[] center = Framework.nativeGetScreenRectCenter();
        apiResult.putExtra(Const.EXTRA_POINT_LAT, center[0]);
        apiResult.putExtra(Const.EXTRA_POINT_LON, center[1]);
        apiResult.putExtra(Const.EXTRA_ZOOM_LEVEL, Framework.nativeGetDrawScale());
        setResult(Activity.RESULT_OK, apiResult);
        finish();
        break;
      case Editor:
        if (Framework.nativeIsDownloadedMapAtScreenCenter())
          startActivity(new Intent(MwmActivity.this, FeatureCategoryActivity.class));
        else
        {
          dismissAlertDialog();
          mAlertDialog = new MaterialAlertDialogBuilder(this)
                             .setTitle(R.string.message_invalid_feature_position)
                             .setPositiveButton(R.string.ok, null)
                             .setOnDismissListener(dialog -> mAlertDialog = null)
                             .show();
        }
        break;
      case None: throw new IllegalStateException("Unexpected Framework.nativeGetChoosePositionMode()");
      }
      closePositionChooser();
    });
    UiUtils.hide(mPointChooser);
  }

  private void refreshSearchToolbar()
  {
    mSearchController.showProgress(false);
    final CharSequence query = SearchEngine.INSTANCE.getQuery();
    if (!TextUtils.isEmpty(query))
    {
      mSearchController.setQuery(query);
      // Close all panels and tool bars (including search) but do not stop search backend
      closeFloatingToolbars(false, false);
      // Do not show the search tool bar if we are planning or navigating
      if (!RoutingController.get().isNavigating() && !RoutingController.get().isPlanning())
      {
        showSearchToolbar();
      }
    }
    else
    {
      closeSearchToolbar(true, true);
    }
  }

  /**
   *Hides/shows UI while keeping state
   * @param isUiHidden True to hide the UI
   **/
  public void hideOrShowUIWithoutClosingPlacePage(boolean isUiHidden)
  {
    // Used instead of closeBottomSheet to preserve state and hide instantly
    UiUtils.showIf(!isUiHidden, findViewById(R.id.place_page_container_fragment));
    mMapButtonsViewModel.setButtonsHidden(isUiHidden);
  }

  private void showSearchToolbar()
  {
    mSearchController.show();
  }

  public void showPositionChooserForAPI(@Nullable String appName)
  {
    showPositionChooser(ChoosePositionMode.Api, false, false);
    if (!TextUtils.isEmpty(appName))
    {
      setTitle(appName);
    }
  }

  public void showPositionChooserForEditor(boolean isBusiness, boolean applyPosition)
  {
    if (!app.organicmaps.editor.PiMapsOsmAvailability.check(this))
      return;
    showPositionChooser(ChoosePositionMode.Editor, isBusiness, applyPosition);
  }

  private void showPositionChooser(ChoosePositionMode mode, boolean isBusiness, boolean applyPosition)
  {
    closeFloatingToolbarsAndPanels(false);

    UiUtils.show(mPointChooser);
    mMapButtonsViewModel.setButtonsHidden(true);
    ChoosePositionMode.set(mode, isBusiness, applyPosition);
    refreshLightStatusBar();
  }

  private void hidePositionChooser()
  {
    UiUtils.hide(mPointChooser);
    ChoosePositionMode mode = ChoosePositionMode.get();
    ChoosePositionMode.set(ChoosePositionMode.None, false, false);
    mMapButtonsViewModel.setButtonsHidden(false);
    Framework.nativeDeactivatePopup();
    refreshLightStatusBar();
    if (mode == ChoosePositionMode.Api)
      finish();
  }

  private void initNavigationButtons()
  {
    prepareNavigationButtons();
    initNavigationButtons(mMapButtonsViewModel.getLayoutMode().getValue());
  }

  private void prepareNavigationButtons()
  {
    buttonsHolder = LeftButtonsHolder.getInstance(this);
    buttonsHolder.registerButton(new LeftButton() {
      @Override
      public String getCode()
      {
        return BUTTON_HELP_CODE;
      }

      @Override
      public String getPrefsName()
      {
        return getString(R.string.about_help);
      }

      @Override
      public void drawIcon(FloatingActionButton imageView)
      {
        imageView.setImageResource(R.drawable.ic_logo_monochrome);
      }

      @Override
      public void onClick(FloatingActionButton left)
      {
        Intent intent = new Intent(MwmActivity.this, HelpActivity.class);
        MwmActivity.this.startActivity(intent);
      }
    });
    buttonsHolder.registerButton(new LeftButton() {
      @Override
      public String getCode()
      {
        return BUTTON_ADD_PLACE_CODE;
      }

      @Override
      public String getPrefsName()
      {
        return getString(R.string.placepage_add_place_button);
      }

      @Override
      public void drawIcon(FloatingActionButton imageView)
      {
        imageView.setImageResource(R.drawable.ic_plus);
      }

      @Override
      public void onClick(FloatingActionButton left)
      {
        onAddPlace();
      }
    });
    buttonsHolder.registerButton(new LeftButton() {
      @Override
      public String getCode()
      {
        return BUTTON_SETTINGS_CODE;
      }

      @Override
      public String getPrefsName()
      {
        return getString(R.string.settings);
      }

      @Override
      public void drawIcon(FloatingActionButton imageView)
      {
        imageView.setImageResource(R.drawable.ic_settings);
      }

      @Override
      public void onClick(FloatingActionButton left)
      {
        onOpenSettings();
      }
    });

    buttonsHolder.registerButton(new LeftToggleButton() {
      private boolean isRecording = TrackRecorder.nativeIsTrackRecordingEnabled();

      @Override
      public void setChecked(boolean checked)
      {
        isRecording = checked;
      }

      @Override
      public String getCode()
      {
        return BUTTON_RECORD_TRACK_CODE;
      }

      @Override
      public String getPrefsName()
      {
        return getString(R.string.start_track_recording);
      }

      @Override
      public void drawIcon(FloatingActionButton imageView)
      {
        imageView.setImageResource(R.drawable.ic_track_recording_off);

        int color = isRecording ? ContextCompat.getColor(MwmActivity.this, R.color.active_track_recording)
                                : ThemeUtils.getColor(MwmActivity.this, R.attr.iconTint);

        ColorStateList colorStateList = ColorStateList.valueOf(color);
        imageView.setImageTintList(colorStateList);
      }

      @Override
      public void onClick(FloatingActionButton left)
      {
        onTrackRecordingOptionSelected();
        drawIcon(left);
      }
    });
  }

  private void initNavigationButtons(MapButtonsController.LayoutMode layoutMode)
  {
    // Recreate the navigation buttons with the correct layout when it changes
    if (mPreviousMapLayoutMode != layoutMode)
    {
      MapButtonsController mapButtonsController = new MapButtonsController();
      mapButtonsController.setLeftButton(buttonsHolder.getActiveButton());

      FragmentTransaction transaction =
          getSupportFragmentManager().beginTransaction().replace(R.id.map_buttons, mapButtonsController);
      transaction.commit();
      mPreviousMapLayoutMode = layoutMode;
    }
  }

  @Override
  public void onSearchCanceled()
  {
    closeSearchToolbar(true, true);
  }

  @Override
  public void onMapButtonClick(MapButtonsController.MapButtons button)
  {
    switch (button)
    {
    case zoomIn -> Map.zoomIn();
    case zoomOut -> Map.zoomOut();
    case routePreviewPrevious -> mRoutePreviewController.previewPreviousTurn();
    case routePreviewNext -> mRoutePreviewController.previewNextTurn();
    case routePreviewCancel -> mRoutePreviewController.exitPreview();
    case myPosition ->
    {
      Logger.i(LOCATION_TAG, "The location button pressed");
      // Calls onMyPositionModeChanged(mode + 1).
      LocationState.nativeSwitchToNextMode();
    }
    case toggleMapLayer -> toggleMapLayerBottomSheet();
    case bookmarks -> showBookmarks();
    case search -> showSearch("");
    case menu ->
    {
      closeFloatingPanels();
      showBottomSheet(MAIN_MENU_ID);
    }
    case help -> showHelp();
    case trackRecordingStatus -> showTrackSaveDialog();
    }
  }

  private boolean closeBottomSheet(String id)
  {
    MenuBottomSheetFragment bottomSheet = (MenuBottomSheetFragment) getSupportFragmentManager().findFragmentByTag(id);
    if (bottomSheet == null || !bottomSheet.isAdded())
      return false;
    bottomSheet.dismiss();
    return true;
  }

  private void showBottomSheet(String id)
  {
    MenuBottomSheetFragment.newInstance(id).show(getSupportFragmentManager(), id);
  }

  private void toggleMapLayerBottomSheet()
  {
    if (!closeBottomSheet(LAYERS_MENU_ID))
      showBottomSheet(LAYERS_MENU_ID);
  }

  /**
   * @return False if the place page was already closed, true otherwise
   */
  public boolean closePlacePage()
  {
    if (mPlacePageViewModel.getMapObject().getValue() == null)
      return false;

    mPlacePageViewModel.setMapObject(null);
    return true;
  }

  /**
   * @return False if the navigation menu was already collapsed or hidden, true otherwise
   */
  public boolean collapseNavMenu()
  {
    if (mNavigationController.isNavMenuCollapsed() || mNavigationController.isNavMenuHidden())
      return false;
    mNavigationController.collapseNavMenu();
    return true;
  }

  /**
   * @return False if the side panel was already closed, true otherwise
   */
  public boolean closeSidePanel()
  {
    if (interceptBackPress())
      return true;

    return removeCurrentFragment(true);
  }

  private void closeAllFloatingPanelsTablet()
  {
    if (!mIsTabletLayout)
      return;

    closePlacePage();
    removeCurrentFragment(true);
  }

  /**
   * @return False if the position chooser was already closed, true otherwise
   */
  private boolean closePositionChooser()
  {
    if (UiUtils.isVisible(mPointChooser))
    {
      hidePositionChooser();
      return true;
    }
    return false;
  }

  /**
   * @param clearText True to clear the search query
   * @param stopSearch True to stop the search engine
   * @return False if the search toolbar was already closed and the search query was empty, true otherwise
   */
  private boolean closeSearchToolbar(boolean clearText, boolean stopSearch)
  {
    if (UiUtils.isVisible(mSearchController.getToolbar()) || !TextUtils.isEmpty(SearchEngine.INSTANCE.getQuery()))
    {
      if (stopSearch)
      {
        mSearchController.cancelSearchApiAndHide(clearText);
        mMapButtonsViewModel.setSearchOption(null);
      }
      else
      {
        mSearchController.hide();
        if (clearText)
        {
          mSearchController.clear();
        }
      }
      return true;
    }
    return false;
  }

  private void closeFloatingToolbarsAndPanels(boolean clearSearchText)
  {
    closeFloatingPanels();
    closeFloatingToolbars(clearSearchText, true);
  }

  public void closeFloatingPanels()
  {
    closeBottomSheet(LAYERS_MENU_ID);
    closeBottomSheet(MAIN_MENU_ID);
    closePlacePage();
  }

  private void closeFloatingToolbars(boolean clearSearchText, boolean stopSearch)
  {
    closePositionChooser();
    closeSearchToolbar(clearSearchText, stopSearch);
  }

  public void startLocationToPoint(final @Nullable MapObject endPoint)
  {
    closeFloatingPanels();
    if (isFullscreen())
      setFullscreen(false);

    // Calls onMyPositionModeChanged(PENDING_POSITION).
    LocationState.nativeStartPendingPositionMode();

    MapObject startPoint = MwmApplication.from(this).getLocationHelper().getMyPosition();
    RoutingController.get().prepare(startPoint, endPoint);

    // TODO: check for tablet.
    closePlacePage();
  }

  private void initMainMenu()
  {
    final View menuFrame = findViewById(R.id.menu_frame);
    mMainMenu = new MainMenu(menuFrame, (visible) -> {
      this.updateBottomWidgetsOffset();
      if (visible)
        mPlacePageViewModel.setPlacePageDistanceToTop(menuFrame.getTop());
    });

    if (mIsTabletLayout)
    {
      mPanelAnimator = new PanelAnimator(this);
    }
  }

  private void initOnmapDownloader()
  {
    mOnmapDownloader = new OnmapDownloader(this);
    if (mIsTabletLayout)
      mPanelAnimator.registerListener(mOnmapDownloader);
  }

  @Override
  protected void onSaveInstanceState(@NonNull Bundle outState)
  {
    if (!mIsTabletLayout && RoutingController.get().isPlanning())
      mRoutingPlanInplaceController.onSaveState(outState);

    if (mIsTabletLayout)
    {
      RoutingPlanFragment fragment = (RoutingPlanFragment) getFragment(RoutingPlanFragment.class);
      if (fragment != null)
        fragment.saveRoutingPanelState(outState);
    }

    RoutingController.get().onSaveState();

    if (!isChangingConfigurations())
      RoutingController.get().saveRoute();
    else
      // We no longer need in a saved route if it's a configuration changing: theme switching,
      // orientation changing, etc. Otherwise, the saved route might be restored at undesirable moment.
      RoutingController.get().deleteSavedRoute();

    outState.putBoolean(POWER_SAVE_DISCLAIMER_SHOWN, mPowerSaveDisclaimerShown);
    super.onSaveInstanceState(outState);
  }

  @Override
  protected void onRestoreInstanceState(@NonNull Bundle savedInstanceState)
  {
    super.onRestoreInstanceState(savedInstanceState);
    if (mIsTabletLayout)
    {
      RoutingPlanFragment fragment = (RoutingPlanFragment) getFragment(RoutingPlanFragment.class);
      if (fragment != null)
      {
        fragment.restoreRoutingPanelState(savedInstanceState);
      }
      else if (RoutingController.get().isPlanning())
      {
        mRestoreRoutingPlanFragmentNeeded = true;
        mSavedForTabletState = savedInstanceState;
      }
    }

    if (!mIsTabletLayout && RoutingController.get().isPlanning())
      mRoutingPlanInplaceController.restoreState(savedInstanceState);

    mPowerSaveDisclaimerShown = savedInstanceState.getBoolean(POWER_SAVE_DISCLAIMER_SHOWN, false);
  }

  private void rebuildLastRoute()
  {
    RoutingController.get().attach(this);
    rebuildLastRouteInternal();
  }

  private void rebuildLastRouteInternal()
  {
    if (mRoutingPlanInplaceController == null)
      return;

    mRoutingPlanInplaceController.hideRoutingOptionsView();
    RoutingController.get().rebuildLastRoute();
  }

  private void onIsolinesStateChanged(@NonNull IsolinesState type)
  {
    if (type == IsolinesState.NODATA)
    {
      Toast.makeText(this, R.string.isolines_location_error_dialog, Toast.LENGTH_SHORT).show();
    }

    if (type == IsolinesState.EXPIREDDATA)
    {
      mAlertDialog = new MaterialAlertDialogBuilder(this)
                         .setTitle(R.string.downloader_update_maps)
                         .setMessage(R.string.isolines_activation_error_dialog)
                         .setPositiveButton(
                             R.string.ok, (dialog, which) -> startActivity(new Intent(this, DownloaderActivity.class)))
                         .setNegativeButton(R.string.cancel, null)
                         .setOnDismissListener(dialog -> mAlertDialog = null)
                         .show();
    }
  }

  @Override
  protected void onNewIntent(Intent intent)
  {
    setIntent(intent);
    super.onNewIntent(intent);
    if (mMapController.isRenderingActive())
      processIntent();
    if (intent.getAction() != null && intent.getAction().equals(TrackRecordingService.STOP_TRACK_RECORDING))
    {
      // closes the bottom sheet in case it is opened to deal with updation of track recording status in bottom sheet.
      closeBottomSheet(MAIN_MENU_ID);
      showTrackSaveDialog();
    }
  }

  @CallSuper
  @Override
  protected void onResume()
  {
    super.onResume();
    ThemeSwitcher.INSTANCE.restart(mMapController.isRenderingActive());
    refreshSearchToolbar();
    setFullscreen(isFullscreen());
    makeNavigationBarTransparentInLightMode();
    if (ChoosePositionMode.get() != ChoosePositionMode.None)
    {
      UiUtils.show(mPointChooser);
      mMapButtonsViewModel.setButtonsHidden(true);
    }
    if (mOnmapDownloader != null)
      mOnmapDownloader.onResume();

    mNavigationController.refresh(getApplicationContext());
    refreshLightStatusBar();

    MwmApplication.from(this).getSensorHelper().addListener(this);
    // PiMaps: map attribution, shown again on every return to the map.
    app.organicmaps.util.PiMapsAttribution.get().addListener(mPimapsAttributionListener);
    app.organicmaps.util.PiMapsAttribution.get().refresh(this);
    pimapsShowAttribution();
    // PiMaps: load incidents around us when the map opens.
    app.organicmaps.routing.PiMapsIncidents.get().onLocation(
        this, MwmApplication.from(this).getLocationHelper().getSavedLocation());
  }

  @Override
  protected void onResumeFragments()
  {
    super.onResumeFragments();
    RoutingController.get().restore();
  }

  @Override
  protected void onPause()
  {
    app.organicmaps.util.PiMapsAttribution.get().removeListener(mPimapsAttributionListener);
    if (mOnmapDownloader != null)
      mOnmapDownloader.onPause();
    MwmApplication.from(this).getSensorHelper().removeListener(this);
    dismissLocationErrorDialog();
    dismissAlertDialog();
    super.onPause();
  }

  @Override
  protected void onStart()
  {
    super.onStart();
    Framework.nativePlacePageActivationListener(this);
    BookmarkManager.INSTANCE.addLoadingListener(this);
    RoutingController.get().attach(this);
    MwmApplication.from(getApplicationContext()).getIsolinesManager().attach(this::onIsolinesStateChanged);
    LocationState.nativeSetListener(this);
    MwmApplication.from(this).getLocationHelper().addListener(this);
    mSearchController.attach(this);
    Utils.keepScreenOn(Config.isKeepScreenOnEnabled() || RoutingController.get().isNavigating(), getWindow());
    app.organicmaps.routing.PiMapsIncidents.get().addListener(mPimapsIncidentListener);
    app.organicmaps.routing.PiMapsReroutePrompt.get().addListener(mPimapsRerouteListener);
    app.organicmaps.routing.PiMapsArrivalWatch.addListener(mPimapsArrivalListener);
  }

  @Override
  protected void onStop()
  {
    super.onStop();
    app.organicmaps.routing.PiMapsIncidents.get().removeListener(mPimapsIncidentListener);
    app.organicmaps.routing.PiMapsReroutePrompt.get().removeListener(mPimapsRerouteListener);
    app.organicmaps.routing.PiMapsArrivalWatch.removeListener(mPimapsArrivalListener);
    Framework.nativeRemovePlacePageActivationListener(this);
    BookmarkManager.INSTANCE.removeLoadingListener(this);
    MwmApplication.from(this).getLocationHelper().removeListener(this);
    if (mDisplayManager.isDeviceDisplayUsed() && !RoutingController.get().isNavigating())
    {
      LocationState.nativeRemoveListener();
      RoutingController.get().detach();
    }
    MwmApplication.from(getApplicationContext()).getIsolinesManager().detach();
    mSearchController.detach();
    Utils.keepScreenOn(false, getWindow());

    final String backUrl = Framework.nativeGetParsedBackUrl();
    if (!TextUtils.isEmpty(backUrl))
      Utils.openUri(this, Uri.parse(backUrl), null);

    if (backupRunner != null && !backupRunner.isAlreadyChecked() && backupRunner.isTimeToBackup())
    {
      backupRunner.doBackup();
    }
  }

  @CallSuper
  @Override
  protected void onSafeDestroy()
  {
    super.onSafeDestroy();
    mLocationPermissionRequest.unregister();
    mLocationPermissionRequest = null;
    mLocationResolutionRequest.unregister();
    mLocationResolutionRequest = null;
    mPostNotificationPermissionRequest.unregister();
    mPostNotificationPermissionRequest = null;
    mPowerSaveSettings.unregister();
    mPowerSaveSettings = null;
    if (!isChangingConfigurations())
      mDisplayManager.removeListener(DisplayType.Device, this);
  }

  @Override
  public void onBackPressed()
  {
    final RoutingController routingController = RoutingController.get();
    if (!closeBottomSheet(MAIN_MENU_ID) && !closeBottomSheet(PROFILE_MENU_ID) && !closeBottomSheet(LAYERS_MENU_ID) && !collapseNavMenu() && !closePlacePage()
        && !closeSearchToolbar(true, true) && !closeSidePanel() && !closePositionChooser()
        && !exitRoutePreviewIfPreviewing()
        && !routingController.resetToPlanningStateIfNavigating() && !routingController.cancel())
    {
      try
      {
        super.onBackPressed();
      }
      catch (IllegalStateException e)
      {
        // Sometimes this can be called after onSaveState() for unknown reason.
      }
    }
  }

  private boolean exitRoutePreviewIfPreviewing()
  {
    if (!RoutingController.get().isPreviewingTurn())
      return false;

    exitRoutePreview();
    return true;
  }

  private boolean interceptBackPress()
  {
    final FragmentManager manager = getSupportFragmentManager();
    for (String tag : DOCKED_FRAGMENTS)
    {
      final Fragment fragment = manager.findFragmentByTag(tag);
      if (fragment != null && fragment.isResumed() && fragment instanceof OnBackPressListener)
        return ((OnBackPressListener) fragment).onBackPressed();
    }

    return false;
  }

  private void removeFragmentImmediate(Fragment fragment)
  {
    FragmentManager fm = getSupportFragmentManager();
    if (fm.isDestroyed())
      return;

    fm.beginTransaction().remove(fragment).commitAllowingStateLoss();
    fm.executePendingTransactions();
  }

  private boolean removeCurrentFragment(boolean animate)
  {
    for (String tag : DOCKED_FRAGMENTS)
      if (removeFragment(tag, animate))
        return true;

    return false;
  }

  private boolean removeFragment(String className, boolean animate)
  {
    if (animate && mPanelAnimator == null)
      animate = false;

    final Fragment fragment = getSupportFragmentManager().findFragmentByTag(className);
    if (fragment == null)
      return false;

    if (animate)
      mPanelAnimator.hide(() -> removeFragmentImmediate(fragment));
    else
      removeFragmentImmediate(fragment);

    return true;
  }

  @Override
  public void onPlacePageActivated(@NonNull PlacePageData data)
  {
    // This will open the place page
    mPlacePageViewModel.setMapObject((MapObject) data);
  }

  @Override
  public void onPlacePageDeactivated()
  {
    closePlacePage();
  }

  @Override
  public void onSwitchFullScreenMode()
  {
    if ((mPanelAnimator != null && mPanelAnimator.isVisible()) || UiUtils.isVisible(mSearchController.getToolbar()))
      return;

    if (isFullscreen())
    {
      // Always allow exiting fullscreen.
      setFullscreen(false);
    }
    else
    {
      // Only enter fullscreen if the setting is enabled.
      if (!PreferenceManager.getDefaultSharedPreferences(this).getBoolean(getString(R.string.pref_long_tap_fullscreen), false))
      {
        Toast.makeText(this, R.string.long_tap_disabled_toast, Toast.LENGTH_LONG).show();
        return;
      }
      setFullscreen(true);
      closePlacePage();
    }
  }

  private void setFullscreen(boolean isFullscreen)
  {
    if (RoutingController.get().isNavigating() || RoutingController.get().isBuilding()
        || RoutingController.get().isPlanning())
      return;

    mMapButtonsViewModel.setButtonsHidden(isFullscreen);
    UiUtils.setFullscreen(this, isFullscreen);
  }

  private boolean isFullscreen()
  {
    // Buttons are hidden in position chooser mode but we are not in fullscreen
    return Boolean.TRUE.equals(mMapButtonsViewModel.getButtonsHidden().getValue())
 && ChoosePositionMode.get() == ChoosePositionMode.None;
  }

  @Override
  public boolean dispatchGenericMotionEvent(MotionEvent event)
  {
    if (mDisplayManager.isDeviceDisplayUsed())
      mMapController.getView().dispatchWindowMotionEvent(event);

    if (event.getActionMasked() == MotionEvent.ACTION_SCROLL)
    {
      int exponent = event.getAxisValue(MotionEvent.AXIS_VSCROLL) < 0 ? -1 : 1;
      Map.onScale(Math.pow(1.7f, exponent), event.getX(), event.getY(), true);
      return true;
    }
    return super.dispatchGenericMotionEvent(event);
  }

  public void customOnNavigateUp()
  {
    if (removeCurrentFragment(true))
    {
      refreshSearchToolbar();
    }
  }

  void updateCompassOffset(int offsetY)
  {
    updateCompassOffset(offsetY, -1);
  }

  void updateCompassOffset(int offsetY, int offsetX)
  {
    mMapController.updateCompassOffset(offsetX, offsetY);

    final double north = MwmApplication.from(this).getSensorHelper().getSavedNorth();
    if (!Double.isNaN(north))
      Map.onCompassUpdated(north, true);
  }

  public void onMapBottomButtonsHeightChange(float height)
  {
    updateBottomWidgetsOffset();
  }

  public void updateBottomWidgetsOffset()
  {
    updateBottomWidgetsOffset(-1);
  }

  public void updateBottomWidgetsOffset(int offsetX)
  {
    int offsetY = mNavBarHeight;
    final Float bottomButtonHeight = mMapButtonsViewModel.getBottomButtonsHeight().getValue();
    if (bottomButtonHeight != null)
      offsetY = Math.max(offsetY, bottomButtonHeight.intValue() + mNavBarHeight);
    if (mMainMenu != null)
      offsetY = Math.max(offsetY, mMainMenu.getMenuHeight());

    final View navBottomSheetLineFrame = findViewById(R.id.line_frame);
    final View navBottomSheetNavBar = findViewById(R.id.nav_bottom_sheet_nav_bar);
    if (navBottomSheetLineFrame != null)
      offsetY = Math.max(offsetY, navBottomSheetLineFrame.getHeight() + navBottomSheetNavBar.getHeight());

    // PiMaps: keep the navigation map buttons just above the (taller) navigation panel.
    if (navBottomSheetLineFrame != null && navBottomSheetLineFrame.getHeight() > 0
        && findViewById(R.id.pimaps_report) != null)
    {
      final int margin = navBottomSheetLineFrame.getHeight() + (int) (8 * getResources().getDisplayMetrics().density);
      for (int id : new int[] {R.id.map_buttons_inner_left, R.id.map_buttons_inner_right})
      {
        final View v = findViewById(id);
        if (v != null && v.getLayoutParams() instanceof android.view.ViewGroup.MarginLayoutParams)
        {
          final android.view.ViewGroup.MarginLayoutParams lp = (android.view.ViewGroup.MarginLayoutParams) v.getLayoutParams();
          if (lp.bottomMargin != margin)
          {
            lp.bottomMargin = margin;
            v.setLayoutParams(lp);
          }
        }
      }
    }

    if (mDisplayManager.isDeviceDisplayUsed())
    {
      mMapController.updateBottomWidgetsOffset(offsetX, offsetY);
      mMapController.updateMyPositionRoutingOffset(offsetY);
    }
  }

  @Override
  public void updateMenu()
  {
    final RoutingController controller = RoutingController.get();

    if (controller.isNavigating())
    {
      mNavigationController.show(true);
      closeSearchToolbar(false, false);
      mMainMenu.setState(MainMenu.State.NAVIGATION, isFullscreen());
      return;
    }

    if (controller.isBuilt())
    {
      showMainMenu(true);
      return;
    }

    if (controller.isPlanning() || controller.isBuilding() || controller.isErrorEncountered())
    {
      if (showAddStartOrFinishFrame(controller, true))
        return;

      if (controller.isPlanning())
      {
        mMainMenu.setState(MainMenu.State.ROUTE_PREPARE, isFullscreen());
        return;
      }
    }

    mMainMenu.setState(MainMenu.State.MENU, isFullscreen());
  }

  private boolean showAddStartOrFinishFrame(@NonNull RoutingController controller, boolean showFrame)
  {
    // S - start, F - finish, L - my position
    // -S-F-L -> Start
    // -S-F+L -> Finish
    // -S+F-L -> Start
    // -S+F+L -> Start + Use
    // +S-F-L -> Finish
    // +S-F+L -> Finish
    // +S+F-L -> Hide
    // +S+F+L -> Hide

    MapObject myPosition = MwmApplication.from(this).getLocationHelper().getMyPosition();

    if (myPosition != null && controller.getEndPoint() == null)
    {
      showAddFinishFrame();
      if (showFrame)
        showMainMenu(true);
      return true;
    }
    if (controller.getStartPoint() == null)
    {
      showAddStartFrame();
      if (showFrame)
        showMainMenu(true);
      return true;
    }
    if (controller.getEndPoint() == null)
    {
      showAddFinishFrame();
      if (showFrame)
        showMainMenu(true);
      return true;
    }

    return false;
  }

  private void showAddStartFrame()
  {
    if (!mIsTabletLayout)
    {
      mRoutingPlanInplaceController.showAddStartFrame();
      return;
    }

    RoutingPlanFragment fragment = (RoutingPlanFragment) getFragment(RoutingPlanFragment.class);
    if (fragment != null)
      fragment.showAddStartFrame();
  }

  private void showAddFinishFrame()
  {
    if (!mIsTabletLayout)
    {
      mRoutingPlanInplaceController.showAddFinishFrame();
      return;
    }

    RoutingPlanFragment fragment = (RoutingPlanFragment) getFragment(RoutingPlanFragment.class);
    if (fragment != null)
      fragment.showAddFinishFrame();
  }

  private void showMainMenu(boolean show)
  {
    mMainMenu.show(show);
  }

  @Override
  public void onRoutingPlanStartAnimate(boolean show)
  {
    // TODO This code section may be called when insets are not yet initialized
    // This is only a workaround to prevent crashes but a proper fix should be implemented
    if (mCurrentWindowInsets == null)
    {
      return;
    }
    int offsetY = mCurrentWindowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top;
    int offsetX = mCurrentWindowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).right;
    if (show && mRoutingPlanInplaceController != null)
    {
      final int height = mRoutingPlanInplaceController.calcHeight();
      if (height != 0)
        offsetY = height;
    }
    final int orientation = getResources().getConfiguration().orientation;
    final boolean isTrackRecordingEnabled = TrackRecorder.nativeIsTrackRecordingEnabled();
    if (isTrackRecordingEnabled && (orientation != Configuration.ORIENTATION_LANDSCAPE))
      offsetY += dimen(this, R.dimen.map_button_size);
    if (orientation == Configuration.ORIENTATION_LANDSCAPE)
    {
      if (show)
      {
        final boolean isSmallScreen = UiUtils.getDisplayTotalHeight(this) < dimen(this, R.dimen.dp_400);
        if (!isSmallScreen || TrackRecorder.nativeIsTrackRecordingEnabled())
          offsetX += dimen(this, R.dimen.map_button_size);
      }
      else if (isTrackRecordingEnabled)
        offsetY += dimen(this, R.dimen.map_button_size);
    }
    updateCompassOffset(offsetY, offsetX);
  }

  @Override
  public void showRoutePlan(boolean show, @Nullable Runnable completionListener)
  {
    if (show)
    {
      if (mIsTabletLayout)
      {
        replaceFragment(RoutingPlanFragment.class, null, completionListener);
        if (mRestoreRoutingPlanFragmentNeeded && mSavedForTabletState != null)
        {
          RoutingPlanFragment fragment = (RoutingPlanFragment) getFragment(RoutingPlanFragment.class);
          if (fragment != null)
            fragment.restoreRoutingPanelState(mSavedForTabletState);
        }
        showAddStartOrFinishFrame(RoutingController.get(), false);
      }
      else
      {
        mRoutingPlanInplaceController.show(true);
        if (completionListener != null)
          completionListener.run();
      }
    }
    else
    {
      if (mIsTabletLayout && mCurrentWindowInsets != null)
        updateCompassOffset(mCurrentWindowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top);
      else if (!mIsTabletLayout)
        mRoutingPlanInplaceController.show(false);

      closeAllFloatingPanelsTablet();

      if (completionListener != null)
        completionListener.run();
    }
  }

  @Override
  public void showNavigation(boolean show)
  {
    // TODO:
    // mPlacePage.refreshViews();
    mNavigationController.show(show);
    if (mOnmapDownloader != null)
      mOnmapDownloader.updateState(false);
  }

  @Override
  public void updateBuildProgress(int progress, Router router)
  {
    if (mIsTabletLayout)
    {
      RoutingPlanFragment fragment = (RoutingPlanFragment) getFragment(RoutingPlanFragment.class);
      if (fragment != null)
        fragment.updateBuildProgress(progress, router);
    }
    else
    {
      mRoutingPlanInplaceController.updateBuildProgress(progress, router);
    }
  }

  @Override
  public void onTurnPreviewChanged(boolean isPreviewing, int segmentIndex)
  {
    mRoutePreviewController.onTurnPreviewChanged(isPreviewing, segmentIndex);

    if (mIsTabletLayout)
    {
      RoutingPlanFragment fragment = (RoutingPlanFragment) getFragment(RoutingPlanFragment.class);
      if (fragment != null)
        fragment.onTurnPreviewChanged(isPreviewing, getPreviewedTurnInstruction());
    }
    else if (mRoutingPlanInplaceController != null)
    {
      mRoutingPlanInplaceController.onTurnPreviewChanged(isPreviewing);
      if (mRoutePreviewPanelController != null)
        mRoutePreviewPanelController.onTurnPreviewChanged(isPreviewing, getPreviewedTurnInstruction());
    }
  }

  @Override
  public void refreshNavigationController()
  {
    if (mNavigationController != null)
      mNavigationController.refresh(getApplicationContext());
  }

  @Override
  public void onStartRouteBuilding()
  {
    if (mRoutingPlanInplaceController == null)
      return;

    mRoutingPlanInplaceController.hideRoutingOptionsView();
  }

  @Override
  public void onNavigationCancelled()
  {
    closeFloatingToolbarsAndPanels(true);
    ThemeSwitcher.INSTANCE.restart(mMapController.isRenderingActive());
    if (mRoutingPlanInplaceController == null)
      return;

    mRoutingPlanInplaceController.hideRoutingOptionsView();
    NavigationService.stopService(this);
    mMapButtonsViewModel.setSearchOption(null);
    mMapButtonsViewModel.setLayoutMode(MapButtonsController.LayoutMode.regular);
    refreshLightStatusBar();
    Utils.keepScreenOn(Config.isKeepScreenOnEnabled(), getWindow());
  }

  @Override
  public void onNavigationStarted()
  {
    closeFloatingToolbarsAndPanels(true);
    ThemeSwitcher.INSTANCE.restart(mMapController.isRenderingActive());
    mMapButtonsViewModel.setLayoutMode(MapButtonsController.LayoutMode.navigation);
    refreshLightStatusBar();

    // Don't start the background navigation service without fine location.
    if (!LocationUtils.checkFineLocationPermission(this))
    {
      Logger.w(LOCATION_TAG, "Permission ACCESS_FINE_LOCATION is not granted, skipping NavigationService");
      return;
    }

    requestPostNotificationsPermission();
    NavigationService.startForegroundService(this);
    Utils.keepScreenOn(true, getWindow());
  }

  @Override
  public void onPlanningCancelled()
  {
    closeFloatingToolbarsAndPanels(true);
    mMapButtonsViewModel.setLayoutMode(MapButtonsController.LayoutMode.regular);
    refreshLightStatusBar();
  }

  @Override
  public void onPlanningStarted()
  {
    closeFloatingToolbarsAndPanels(true);
    mMapButtonsViewModel.setLayoutMode(MapButtonsController.LayoutMode.planning);
    refreshLightStatusBar();
  }

  @Override
  public void onResetToPlanningState()
  {
    closeFloatingToolbarsAndPanels(true);
    ThemeSwitcher.INSTANCE.restart(mMapController.isRenderingActive());
    NavigationService.stopService(this);
    mMapButtonsViewModel.setSearchOption(null);
    mMapButtonsViewModel.setLayoutMode(MapButtonsController.LayoutMode.planning);
    refreshLightStatusBar();
  }

  @Override
  public void onAddedStop()
  {
    closePlacePage();
  }

  @Override
  public void onRemovedStop()
  {
    closePlacePage();
  }

  @Override
  public void onBuiltRoute()
  {
    if (!RoutingController.get().isPlanning())
      return;

    closeSearchToolbar(true, true);
  }

  @Override
  public void onDrivingOptionsWarning()
  {
    if (mRoutingPlanInplaceController == null)
      return;

    mRoutingPlanInplaceController.showRoutingOptionsView();
  }

  @Override
  public void onCommonBuildError(int lastResultCode, @NonNull String[] lastMissingMaps)
  {
    RoutingErrorDialogFragment fragment = RoutingErrorDialogFragment.create(
        getSupportFragmentManager().getFragmentFactory(), getApplicationContext(), lastResultCode, lastMissingMaps);
    fragment.show(getSupportFragmentManager(), RoutingErrorDialogFragment.class.getSimpleName());
  }

  @Override
  public void onDrivingOptionsBuildError()
  {
    dismissAlertDialog();
    mAlertDialog =
        new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.unable_to_calc_alert_title)
            .setMessage(R.string.unable_to_calc_alert_subtitle)
            .setPositiveButton(R.string.settings,
                               (dialog, which) -> RoutingOptionsActivity.start(this, startRoutingOptionsForResult))
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener(dialog -> mAlertDialog = null)
            .show();
  }

  private boolean showRoutingDisclaimer()
  {
    if (Config.isRoutingDisclaimerAccepted())
      return true;

    final StringBuilder builder = new StringBuilder();
    for (int resId :
         new int[] {R.string.dialog_routing_disclaimer_priority, R.string.dialog_routing_disclaimer_precision,
                    R.string.dialog_routing_disclaimer_recommendations, R.string.dialog_routing_disclaimer_borders,
                    R.string.dialog_routing_disclaimer_beware})
      builder.append(getString(resId)).append("\n\n");

    dismissAlertDialog();
    mAlertDialog = new MaterialAlertDialogBuilder(this)
                       .setTitle(R.string.dialog_routing_disclaimer_title)
                       .setMessage(builder.toString())
                       .setCancelable(false)
                       .setNegativeButton(R.string.decline, null)
                       .setPositiveButton(R.string.accept,
                                          (dlg, which) -> {
                                            Config.acceptRoutingDisclaimer();
                                            onRoutingStart();
                                          })
                       .setOnDismissListener(dialog -> mAlertDialog = null)
                       .show();

    return false;
  }

  private void deliverTtsMessage()
  {
    if (Config.isTtsMessageDelivered())
      return;

    String languageDisplayName = TtsPlayer.INSTANCE.getLanguageDisplayName();

    if (languageDisplayName != null)
    {
      String navigationStartMessage = getResources().getString(R.string.navigation_start_tts_message);
      navigationStartMessage += languageDisplayName;
      Toast.makeText(this, navigationStartMessage, Toast.LENGTH_LONG).show();
    }
    else
      Toast.makeText(this, getResources().getString(R.string.navigation_start_tts_disabled_message), Toast.LENGTH_LONG)
          .show();

    Config.setTtsMessageDelivered();
  }

  private boolean showStartPointNotice()
  {
    final RoutingController controller = RoutingController.get();

    if (showAddStartOrFinishFrame(controller, true))
      return false;

    // Starting and ending points must be non-null, see {@link #showAddStartOrFinishFrame() }.
    final MapObject startPoint = Objects.requireNonNull(controller.getStartPoint());
    if (startPoint.isMyPosition())
      return true;

    final MapObject endPoint = Objects.requireNonNull(controller.getEndPoint());
    final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
        .setTitle(R.string.p2p_only_from_current)
        .setMessage(R.string.p2p_reroute_from_current)
        .setCancelable(false)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(R.string.ok, endPoint.isMyPosition() ?
            (dialog, which) -> controller.swapPoints() :
            (dialog, which) -> {
              // The current location may change while this dialog is still shown on the screen.
              final MapObject myPosition = MwmApplication.from(this).getLocationHelper().getMyPosition();
              controller.setStartPoint(myPosition);
            }
        )
        .setOnDismissListener(dialog -> mAlertDialog = null);
    dismissAlertDialog();
    mAlertDialog = builder.show();
    return false;
  }

  @Override
  public void onMyPositionModeChanged(int newMode)
  {
    Logger.d(LOCATION_TAG, "newMode = " + LocationState.nameOf(newMode));
    mMapButtonsViewModel.setMyPositionMode(newMode);
    RoutingController controller = RoutingController.get();
    if (controller.isPlanning() || controller.isBuilding() || controller.isErrorEncountered())
      showAddStartOrFinishFrame(controller, true);

    final LocationHelper locationHelper = MwmApplication.from(this).getLocationHelper();

    // Check if location was disabled by the user.
    if (LocationState.getMode() == LocationState.NOT_FOLLOW_NO_POSITION)
    {
      Logger.i(LOCATION_TAG, "Location updates are stopped by the user manually.");
      if (locationHelper.isActive())
        locationHelper.stop();
      return;
    }

    // Check for any location permissions.
    if (!LocationUtils.checkLocationPermission(this))
    {
      Logger.w(LOCATION_TAG, "Permissions ACCESS_COARSE_LOCATION and ACCESS_FINE_LOCATION are not granted");
      // Calls onMyPositionModeChanged(NOT_FOLLOW_NO_POSITION).
      LocationState.nativeOnLocationError(LocationState.ERROR_DENIED);

      Logger.i(LOCATION_TAG, "Requesting ACCESS_FINE_LOCATION + ACCESS_FINE_LOCATION permissions");
      dismissLocationErrorDialog();
      mLocationPermissionRequest.launch(new String[] {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION});
      return;
    }

    locationHelper.restartWithNewMode();

    if ((newMode == FOLLOW || newMode == FOLLOW_AND_ROTATE) && !LocationUtils.checkFineLocationPermission(this))
    {
      // Try to optimistically request FINE permission for FOLLOW and FOLLOW_AND_ROTATE modes.
      Logger.i(LOCATION_TAG, "Requesting ACCESS_FINE_LOCATION permission for " + LocationState.nameOf(newMode));
      dismissLocationErrorDialog();
      mLocationPermissionRequest.launch(new String[] {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION});
    }
  }

  /**
   * Dismiss the active modal dialog from the screen, if any.
   */
  private void dismissAlertDialog()
  {
    if (mAlertDialog != null && mAlertDialog.isShowing())
      mAlertDialog.dismiss();
    mAlertDialog = null;
  }

  /**
   * Dismiss location error dialog from the screen, if any.
   */
  private void dismissLocationErrorDialog()
  {
    if (mLocationErrorDialog != null && mLocationErrorDialog.isShowing())
      mLocationErrorDialog.dismiss();
    mLocationErrorDialog = null;
  }

  /**
   * Called when location is updated.
   * @param location new location
   */
  @Override
  @UiThread
  public void onLocationUpdated(@NonNull Location location)
  {
    dismissLocationErrorDialog();

    final RoutingController routing = RoutingController.get();
    if (!routing.isNavigating())
      return;

    RoutingInfo info = Framework.nativeGetRouteFollowingInfo();
    routing.updateCachedRoutingInfo(info);
    mNavigationController.update(info);
  }

  @Override
  @UiThread
  public void onLocationUpdateTimeout()
  {
    requestBatterySaverPermission();
  }

  /**
   * Called when compass data is updated.
   * @param north offset from the north
   */
  @Override
  @UiThread
  public void onCompassUpdated(double north)
  {
    Map.onCompassUpdated(north, false);
    mNavigationController.updateNorth();
  }

  @Override
  @UiThread
  public void onCompassCalibrationRecommended()
  {
    Toast.makeText(this, getString(R.string.compass_calibration_recommended), Toast.LENGTH_LONG).show();
  }

  @Override
  @UiThread
  public void onCompassCalibrationRequired()
  {
    Toast.makeText(this, getString(R.string.compass_calibration_required), Toast.LENGTH_LONG).show();
  }

  /**
   * Request POST_NOTIFICATIONS permission.
   */
  public void requestPostNotificationsPermission()
  {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        || ActivityCompat.checkSelfPermission(this, POST_NOTIFICATIONS) == PERMISSION_GRANTED)
    {
      Logger.i(TAG, "Permissions POST_NOTIFICATIONS is granted");
      return;
    }

    Logger.i(TAG, "Requesting POST_NOTIFICATIONS permission");
    mPostNotificationPermissionRequest.launch(POST_NOTIFICATIONS);
  }

  /**
   * Called on the result of the system location dialog.
   * @param permissions permissions granted or refused.
   */
  @UiThread
  private void onLocationPermissionsResult(java.util.Map<String, Boolean> permissions)
  {
    // Print permissions that have been granted or refused.
    for (java.util.Map.Entry<String, Boolean> entry : permissions.entrySet())
    {
      final String permission = entry.getKey().substring(entry.getKey().lastIndexOf('.') + 1);
      if (entry.getValue())
        Logger.i(LOCATION_TAG, "Permission " + permission + " has been granted");
      else
        Logger.w(LOCATION_TAG, "Permission " + permission + " has been refused");
    }

    boolean requestedForRecording = mLocationPermissionRequestedForRecording;
    mLocationPermissionRequestedForRecording = false;
    if (LocationUtils.checkLocationPermission(this))
    {
      final boolean hasFineLocationPermission = LocationUtils.checkFineLocationPermission(this);

      LocationState.nativeStartPendingPositionMode();

      if (requestedForRecording && hasFineLocationPermission)
        startTrackRecording();

      if (hasFineLocationPermission)
      {
        Logger.i(LOCATION_TAG, "ACCESS_FINE_LOCATION permission granted");
      }
      else
      {
        Logger.w(LOCATION_TAG, "Only ACCESS_COARSE_LOCATION permission granted");
        if (mLocationErrorDialog != null && mLocationErrorDialog.isShowing())
        {
          Logger.w(LOCATION_TAG, "Don't show 'Precise Location denied' dialog because another dialog is in progress");
          return;
        }
        if (!mPreciseLocationDialogShown)
        {
          mPreciseLocationDialogShown = true;
          final MaterialAlertDialogBuilder builder =
              new MaterialAlertDialogBuilder(this)
                  .setTitle("⚠ " + getString(R.string.limited_accuracy))
                  .setMessage(R.string.precise_location_is_disabled_long_text)
                  .setNegativeButton(R.string.close, (dialog, which) -> dialog.dismiss())
                  .setCancelable(true)
                  .setOnDismissListener(dialog -> mLocationErrorDialog = null);
          final Intent intent = Utils.makeSystemLocationSettingIntent(this);
          if (intent != null)
          {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY);
            intent.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            builder.setPositiveButton(R.string.location_settings, (dialog, which) -> startActivity(intent));
          }
          mLocationErrorDialog = builder.show();
        }
        else
        {
          Toast.makeText(this, R.string.precise_location_is_disabled_long_text, Toast.LENGTH_LONG).show();
        }
      }
      return;
    }

    Logger.w(LOCATION_TAG, "Permissions ACCESS_COARSE_LOCATION and ACCESS_FINE_LOCATION have been refused");
    // Calls onMyPositionModeChanged(NOT_FOLLOW_NO_POSITION).
    LocationState.nativeOnLocationError(LocationState.ERROR_DENIED);

    if (mLocationErrorDialog != null && mLocationErrorDialog.isShowing())
    {
      Logger.w(LOCATION_TAG, "Don't show 'location denied' error dialog because another dialog is in progress");
      return;
    }

    mLocationErrorDialog = new MaterialAlertDialogBuilder(this)
                               .setTitle(R.string.enable_location_services)
                               .setMessage(R.string.location_is_disabled_long_text)
                               .setOnDismissListener(dialog -> mLocationErrorDialog = null)
                               .setNegativeButton(R.string.close, null)
                               .show();
  }

  /**
   * Called on the result of the POST_NOTIFICATIONS request.
   * @param granted true if permission has been granted.
   */
  @UiThread
  private void onPostNotificationPermissionResult(boolean granted)
  {
    if (granted)
      Logger.i(TAG, "Permission POST_NOTIFICATIONS has been granted");
    else
      Logger.w(TAG, "Permission POST_NOTIFICATIONS has been refused");
  }

  @UiThread
  private void onPowerSaveResult(@NonNull ActivityResult result)
  {
    if (!PowerManagment.isSystemPowerSaveMode(this))
      Logger.i(POWER_MANAGEMENT_TAG, "Power Save mode has been disabled on the device");
    else
      Logger.w(POWER_MANAGEMENT_TAG, "Power Save mode wasn't disabled on the device");
  }

  /**
   * Called by GoogleFusedLocationProvider to request to GPS and/or Wi-Fi.
   * @param pendingIntent an intent to launch.
   */
  @Override
  @UiThread
  public void onLocationResolutionRequired(@NonNull PendingIntent pendingIntent)
  {
    Logger.d(LOCATION_TAG);

    // Cancel our dialog in favor of system dialog.
    dismissLocationErrorDialog();

    // Launch system permission resolution dialog.
    Logger.i(LOCATION_TAG, "Starting location resolution dialog");
    IntentSenderRequest intentSenderRequest = new IntentSenderRequest.Builder(pendingIntent.getIntentSender()).build();
    mLocationResolutionRequest.launch(intentSenderRequest);
  }

  /**
   * Triggered by onLocationResolutionRequired().
   * @param result invocation result.
   */
  @UiThread
  private void onLocationResolutionResult(@NonNull ActivityResult result)
  {
    final int resultCode = result.getResultCode();
    Logger.d(LOCATION_TAG, "resultCode = " + resultCode);

    if (resultCode != Activity.RESULT_OK)
    {
      Logger.w(LOCATION_TAG, "Location resolution has been refused");
      // Calls onMyPositionModeChanged(NOT_FOLLOW_NO_POSITION).
      LocationState.nativeOnLocationError(LocationState.ERROR_GPS_OFF);
      return;
    }

    Logger.i(LOCATION_TAG, "Location resolution has been granted, restarting location");

    // Calls onMyPositionModeChanged(PENDING_POSITION).
    LocationState.nativeStartPendingPositionMode();
  }

  /**
   * Called by AndroidNativeLocationProvider when no suitable location methods are available.
   */
  @Override
  @UiThread
  public void onLocationDisabled()
  {
    Logger.d(LOCATION_TAG, "settings = " + LocationUtils.areLocationServicesTurnedOn(this));

    // Calls onMyPositionModeChanged(NOT_FOLLOW_NO_POSITION).
    LocationState.nativeOnLocationError(LocationState.ERROR_GPS_OFF);

    if (mLocationErrorDialog != null && mLocationErrorDialog.isShowing())
    {
      Logger.d(LOCATION_TAG, "Don't show 'location disabled' error dialog because another dialog is in progress");
      return;
    }

    final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                                                   .setTitle(R.string.enable_location_services)
                                                   .setMessage(R.string.location_is_disabled_long_text)
                                                   .setOnDismissListener(dialog -> mLocationErrorDialog = null)
                                                   .setNegativeButton(R.string.close, null);
    final Intent intent = Utils.makeSystemLocationSettingIntent(this);
    if (intent != null)
    {
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      intent.addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY);
      intent.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
      builder.setPositiveButton(R.string.location_settings, (dialog, which) -> startActivity(intent));
    }
    mLocationErrorDialog = builder.show();
  }

  @Override
  public void onUseMyPositionAsStart()
  {
    RoutingController.get().setStartPoint(MwmApplication.from(this).getLocationHelper().getMyPosition());
  }

  @Override
  public void onSearchRoutePoint(@NonNull RouteMarkType pointType)
  {
    RoutingController.get().waitForPoiPick(pointType);
    closeSearchToolbar(true, true);
    showSearch("");
  }

  @Override
  public void onRoutingStart()
  {
    if (!showStartPointNotice())
    {
      UiUtils.setFullscreen(this, false);
      return;
    }

    if (!showRoutingDisclaimer())
      return;

    deliverTtsMessage();

    closeFloatingPanels();
    setFullscreen(false);

    RoutingController.get().start();
  }

  @Override
  public void onManageRouteOpen()
  {
    // Create and show 'Manage Route' Bottom Sheet panel.
    mManageRouteBottomSheet = new ManageRouteBottomSheet();
    mManageRouteBottomSheet.show(getSupportFragmentManager(), "ManageRouteBottomSheet");
  }

  @Override
  public void onDirectionsPreviewOpen() {
    mDirectionsPreviewBottomSheet = new DirectionsPreviewBottomSheet();
    mDirectionsPreviewBottomSheet.show(getSupportFragmentManager(), "DirectionsPreviewBottomSheet");
  }

  private boolean requestBatterySaverPermission()
  {
    if (!PowerManagment.isSystemPowerSaveMode(this))
    {
      Logger.i(POWER_MANAGEMENT_TAG, "Power Save mode is disabled on the device");
      return true;
    }
    Logger.w(POWER_MANAGEMENT_TAG, "Power Save mode is enabled on the device");

    if (mPowerSaveDisclaimerShown)
    {
      Logger.i(POWER_MANAGEMENT_TAG, "The Power Save disclaimer has been already shown in this session");
      return true;
    }

    // TODO (rtsisyk): re-enable this new dialog for all cases after testing on the track recorder.
    if (!TrackRecorder.nativeIsTrackRecordingEnabled())
      return true;

    final Intent intent = PowerManagment.makeSystemPowerSaveSettingIntent(this);
    if (intent == null)
    {
      Logger.w(POWER_MANAGEMENT_TAG, "No known way to launch the system Power Save settings");
      return true;
    }

    dismissAlertDialog();
    final MaterialAlertDialogBuilder builder =
        new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.current_location_unknown_error_title)
            .setCancelable(true)
            .setMessage(R.string.power_save_dialog_summary)
            .setNegativeButton(R.string.not_now,
                               (dialog, which) -> {
                                 Logger.d(POWER_MANAGEMENT_TAG, "The Power Save disclaimer was ignored");
                                 mPowerSaveDisclaimerShown = true;
                               })
            .setOnDismissListener(dialog -> mAlertDialog = null)
            .setPositiveButton(R.string.settings, (dlg, which) -> {
              Logger.d(POWER_MANAGEMENT_TAG, "Launching the system Power Save settings");
              mPowerSaveDisclaimerShown = true;
              mPowerSaveSettings.launch(intent);
            });
    Logger.d(POWER_MANAGEMENT_TAG, "Displaying the Power Save disclaimer");
    mAlertDialog = builder.show();
    return false;
  }

  @Override
  public void onBookmarksFileUnsupported(@NonNull Uri uri)
  {
    dismissAlertDialog();
    mAlertDialog =
        new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.load_kmz_title)
            .setMessage(getString(R.string.unknown_file_type, uri))
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.report_a_bug,
                               (dialog, which)
                                   -> Utils.sendBugReport(mShareLauncher, this, getString(R.string.load_kmz_title),
                                                          getString(R.string.unknown_file_type, uri)))
            .setOnDismissListener(dialog -> mAlertDialog = null)
            .show();
  }

  @Override
  public void onBookmarksFileDownloadFailed(@NonNull Uri uri, @NonNull String error)
  {
    dismissAlertDialog();
    mAlertDialog =
        new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.load_kmz_title)
            .setMessage(getString(R.string.failed_to_open_file, uri, error))
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.report_a_bug,
                               (dialog, which)
                                   -> Utils.sendBugReport(mShareLauncher, this, getString(R.string.load_kmz_title),
                                                          getString(R.string.failed_to_open_file, uri, error)))
            .setOnDismissListener(dialog -> mAlertDialog = null)
            .show();
  }

  @Override
  public void onBookmarksFileImportSuccessful()
  {
    Utils.showSnackbar(this, findViewById(R.id.coordinator), R.string.load_kmz_successful);
  }

  @Override
  public void onBookmarksFileImportFailed()
  {
    dismissAlertDialog();
    mAlertDialog = new MaterialAlertDialogBuilder(this)
                       .setTitle(R.string.load_kmz_title)
                       .setMessage(R.string.load_kmz_failed)
                       .setPositiveButton(R.string.ok, null)
                       .setOnDismissListener(dialog -> mAlertDialog = null)
                       .show();
  }

  @Override
  public void onSearchClearClick()
  {
    closeSearchToolbar(true, true);
  }

  @Override
  public void onSearchUpClick(@Nullable String query)
  {
    closeFloatingToolbarsAndPanels(true);
    showSearch(query);
  }

  @Override
  public void onSearchQueryClick(@Nullable String query)
  {
    closeFloatingToolbarsAndPanels(true);
    showSearch(query);
  }

  @Override
  public boolean onKeyUp(int keyCode, KeyEvent event)
  {
    switch (keyCode)
    {
    case KeyEvent.KEYCODE_DPAD_DOWN: Map.zoomOut(); return true;
    case KeyEvent.KEYCODE_DPAD_UP: Map.zoomIn(); return true;
    case KeyEvent.KEYCODE_ESCAPE:
      final Intent currIntent = getIntent();
      final String backUrl = Framework.nativeGetParsedBackUrl();
      if (TextUtils.isEmpty(backUrl) || (currIntent != null && Factory.isStartedForApiResult(currIntent)))
      {
        finish();
        return true;
      }
      return super.onKeyUp(keyCode, event);
    default: return super.onKeyUp(keyCode, event);
    }
  }

  public void onAddPlaceOptionSelected()
  {
    closeFloatingPanels();
    onAddPlace();
  }

  public void onDownloadMapsOptionSelected()
  {
    RoutingController.get().cancel();
    closeFloatingPanels();
    showDownloader(false);
  }

  public void onDonateOptionSelected()
  {
    Utils.openUrl(this, mDonatesUrl);
  }

  public void onSettingsOptionSelected()
  {
    closeFloatingPanels();
    onOpenSettings();
  }

  private void onOpenSettings()
  {
    Intent intent = new Intent(this, SettingsActivity.class);
    mSettingsLauncher.launch(intent);
  }

  private boolean startTrackRecording()
  {
    if (!LocationUtils.checkFineLocationPermission(this))
    {
      Logger.i(TAG, "Location permission not granted");
      // This variable is a simple hack to re initiate the flow
      // according to action of user. Calling it hack because we are avoiding
      // creation of new methods by using this variable.
      mLocationPermissionRequestedForRecording = true;
      mLocationPermissionRequest.launch(new String[] {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION});
      return false;
    }

    requestPostNotificationsPermission();

    if (mCurrentWindowInsets != null)
    {
      final int offset = mCurrentWindowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top;
      updateCompassOffset(offset + dimen(this, R.dimen.map_button_size));
    }
    Toast.makeText(this, R.string.track_recording, Toast.LENGTH_SHORT).show();
    TrackRecordingService.startForegroundService(getApplicationContext());
    mMapButtonsViewModel.setTrackRecorderState(true);
    return true;
  }

  private void stopTrackRecording()
  {
    if (mCurrentWindowInsets != null)
    {
      int offsetY = mCurrentWindowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top;
      final int offsetX = mCurrentWindowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).right;
      if (RoutingController.get().isPlanning() && mRoutingPlanInplaceController != null)
      {
        final int height = mRoutingPlanInplaceController.calcHeight();
        if (height != 0)
          offsetY = height;
      }
      updateCompassOffset(offsetY, offsetX);
    }
    TrackRecordingService.stopService(getApplicationContext());
    mMapButtonsViewModel.setTrackRecorderState(false);
  }

  private void saveAndStopTrackRecording()
  {
    if (!TrackRecorder.nativeIsTrackRecordingEmpty())
      TrackRecorder.nativeSaveTrackRecordingWithName("");
    TrackRecorder.nativeStopTrackRecording();
    stopTrackRecording();
  }

  private void onTrackRecordingOptionSelected()
  {
    if (TrackRecorder.nativeIsTrackRecordingEnabled())
      showTrackSaveDialog();
    else
      startTrackRecording();
  }

  private void showTrackSaveDialog()
  {
    if (TrackRecorder.nativeIsTrackRecordingEmpty())
    {
      Toast.makeText(this, R.string.track_recording_toast_nothing_to_save, Toast.LENGTH_SHORT).show();
      stopTrackRecording();
      return;
    }

    dismissAlertDialog();
    mAlertDialog = new StackedButtonsDialog.Builder(this)
                       .setTitle(R.string.track_recording_alert_title)
                       .setCancelable(false)
                       // Negative/Positive/Neutral do not have their usual meaning here.
                       .setNegativeButton(R.string.continue_recording, (dialog, which) -> mAlertDialog = null)
                       .setNeutralButton(R.string.stop_without_saving,
                                         (dialog, which) -> {
                                           stopTrackRecording();
                                           mAlertDialog = null;
                                         })
                       .setPositiveButton(R.string.save,
                                          (dialog, which) -> {
                                            saveAndStopTrackRecording();
                                            mAlertDialog = null;
                                          })
                       .build();
    mAlertDialog.show();
  }

  public void onShareLocationOptionSelected()
  {
    closeFloatingPanels();
    shareMyLocation();
  }

  @Override
  @Nullable
  public ArrayList<MenuBottomSheetItem> getMenuBottomSheetItems(String id)
  {
    if (id.equals(MAIN_MENU_ID))
    {
      // PiMaps: the configurable left button is gone (its tab is "Report"), so every entry is listed here.
      ArrayList<MenuBottomSheetItem> items = new ArrayList<>();
      items.add(new MenuBottomSheetItem(R.string.download_maps, R.drawable.ic_download, getDownloadMapsCounter(),
                                        this::onDownloadMapsOptionSelected));
      items.add(new MenuBottomSheetItem(R.string.start_track_recording, R.drawable.ic_track_recording_off, -1,
                                        this::onTrackRecordingOptionSelected));
      items.add(new MenuBottomSheetItem(R.string.share_my_location, R.drawable.ic_share,
                                        this::onShareLocationOptionSelected));
      items.add(new MenuBottomSheetItem(R.string.placepage_add_place_button, R.drawable.ic_plus,
                                        this::onAddPlaceOptionSelected));
      mDonatesUrl = Utils.getDonateUrl(getApplicationContext());
      if (!mDonatesUrl.isEmpty())
        items.add(new MenuBottomSheetItem(R.string.donate, R.drawable.ic_donate, this::onDonateOptionSelected));
      items.add(new MenuBottomSheetItem(R.string.settings, R.drawable.ic_settings, this::onSettingsOptionSelected));
      items.add(new MenuBottomSheetItem(R.string.about_help, R.drawable.ic_logo_monochrome, this::showHelp));
      return items;
    }
    if (id.equals(PROFILE_MENU_ID))
    {
      ArrayList<MenuBottomSheetItem> items = new ArrayList<>();
      items.add(new MenuBottomSheetItem(R.string.pimaps_profile_osm, R.drawable.ic_pimaps_profile_osm, () -> {
        closeBottomSheet(PROFILE_MENU_ID);
        if (app.organicmaps.editor.PiMapsOsmAvailability.check(this))
          startActivity(new Intent(this, app.organicmaps.editor.ProfileActivity.class));
      }));
      items.add(new MenuBottomSheetItem(R.string.pimaps_profile_home, R.drawable.ic_pimaps_home, () -> {
        closeBottomSheet(PROFILE_MENU_ID);
        pimapsRouteTo(app.organicmaps.util.HomeWork.HOME);
      }));
      items.add(new MenuBottomSheetItem(R.string.pimaps_profile_work, R.drawable.ic_pimaps_work, () -> {
        closeBottomSheet(PROFILE_MENU_ID);
        pimapsRouteTo(app.organicmaps.util.HomeWork.WORK);
      }));
      items.add(new MenuBottomSheetItem(R.string.pimaps_profile_saved, R.drawable.ic_star, () -> {
        closeBottomSheet(PROFILE_MENU_ID);
        showBookmarks();
      }));
      items.add(new MenuBottomSheetItem(R.string.pimaps_profile_reports, R.drawable.ic_pimaps_report, () -> {
        closeBottomSheet(PROFILE_MENU_ID);
        pimapsShowMyReports();
      }));
      items.add(new MenuBottomSheetItem(R.string.pimaps_profile_backup, R.drawable.ic_pimaps_profile_backup, () -> {
        closeBottomSheet(PROFILE_MENU_ID);
        startActivity(new Intent(this, SettingsActivity.class).putExtra(SettingsActivity.EXTRA_PIMAPS_DATA, true));
      }));
      return items;
    }
    return null;
  }

  /** PiMaps: avatar in the search bar: the user's own things, separate from the app menu ("More"). */
  public void pimapsShowProfile()
  {
    closeFloatingPanels();
    if (!closeBottomSheet(PROFILE_MENU_ID))
      showBottomSheet(PROFILE_MENU_ID);
  }

  /** PiMaps: list of the user's active reports; a tap deletes one, or all at once. */
  private void pimapsShowMyReports()
  {
    final app.organicmaps.routing.PiMapsIncidents incidents = app.organicmaps.routing.PiMapsIncidents.get();
    final java.util.List<app.organicmaps.routing.PiMapsIncidents.Incident> mine = incidents.getMyReports(this);
    final com.google.android.material.dialog.MaterialAlertDialogBuilder builder =
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pimaps_profile_reports_title)
            .setNegativeButton(R.string.pimaps_profile_close, null);
    if (mine.isEmpty())
    {
      builder.setMessage(R.string.pimaps_profile_no_reports).show();
      return;
    }
    final long now = System.currentTimeMillis();
    final CharSequence[] rows = new CharSequence[mine.size()];
    for (int i = 0; i < mine.size(); i++)
    {
      final app.organicmaps.routing.PiMapsIncidents.Incident inc = mine.get(i);
      final int minutes = (int) Math.max(1, (inc.expiresAtMs - now) / 60_000L);
      rows[i] = getString(R.string.pimaps_profile_report_row,
                          getString(app.organicmaps.routing.PiMapsIncidents.titleRes(inc.kind)), minutes);
    }
    builder
        .setItems(rows,
                  (d, which) -> {
                    incidents.removeReport(this, mine.get(which).id);
                    Toast.makeText(this, R.string.pimaps_profile_report_removed, Toast.LENGTH_SHORT).show();
                  })
        .setPositiveButton(R.string.pimaps_profile_delete_all,
                           (d, w) -> {
                             for (app.organicmaps.routing.PiMapsIncidents.Incident inc : mine)
                               incidents.removeReport(this, inc.id);
                           })
        .show();
  }

  @Override
  @Nullable
  public Fragment getMenuBottomSheetFragment(String id)
  {
    if (id.equals(LAYERS_MENU_ID))
      return new ToggleMapLayerFragment();
    if (id.equals(MAIN_MENU_ID))
      return new app.organicmaps.widget.menu.PiMapsMenuHeaderFragment();
    if (id.equals(PROFILE_MENU_ID))
      return new app.organicmaps.widget.menu.PiMapsProfileHeaderFragment();
    return null;
  }

  @Override
  public void onPlacePageRequestToggleRouteSettings(@NonNull RoadType roadType)
  {
    closePlacePage();
    Router routerType = RoutingController.get().getLastRouterType();
    RoutingOptions.addOption(roadType, routerType);
    rebuildLastRouteInternal();
  }

  @Override
  public void onTrimMemory(int level)
  {
    super.onTrimMemory(level);
    Logger.d(TAG, "trim memory, level = " + level);

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM)
    {
      // With API Level >= 35, only TRIM_MEMORY_BACKGROUND and TRIM_MEMORY_UI_HIDDEN memory
      // levels are reported.
      if (level >= TRIM_MEMORY_BACKGROUND)
        Framework.nativeMemoryWarning();
    }
    else
    {
      // Suppress warning of deprecated TRIM_MEMORY_RUNNING_LOW trim memory level
      // with API level < 35.
      @SuppressWarnings("deprecation")
      int WARNING_LEVEL = TRIM_MEMORY_RUNNING_LOW;
      if (level >= WARNING_LEVEL)
        Framework.nativeMemoryWarning();
    }
  }

  private void makeNavigationBarTransparentInLightMode()
  {
    int nightMask = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
    if (nightMask == Configuration.UI_MODE_NIGHT_NO) // if light mode
    {
      Window window = getWindow();
      window.setNavigationBarColor(Color.TRANSPARENT);
      window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);

      int flags = window.getDecorView().getSystemUiVisibility();
      flags |= View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;

      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1)
        flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;

      window.getDecorView().setSystemUiVisibility(flags);

      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        window.setNavigationBarContrastEnforced(false);
    }
  }

  private void reportUnsupported()
  {
    new MaterialAlertDialogBuilder(this)
        .setMessage(R.string.unsupported_phone)
        .setCancelable(false)
        .setPositiveButton(R.string.close, (dlg, which) -> this.moveTaskToBack(true))
        .show();
  }
}
