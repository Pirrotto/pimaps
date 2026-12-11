package app.organicmaps.car.screens;

import android.location.Location;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.car.app.CarContext;
import androidx.car.app.CarToast;
import androidx.car.app.model.Action;
import androidx.car.app.model.ActionStrip;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.Template;
import androidx.car.app.navigation.NavigationManager;
import androidx.car.app.navigation.NavigationManagerCallback;
import androidx.car.app.navigation.model.NavigationTemplate;
import androidx.car.app.navigation.model.Step;
import androidx.car.app.navigation.model.TravelEstimate;
import androidx.car.app.navigation.model.Trip;
import androidx.core.graphics.drawable.IconCompat;
import androidx.lifecycle.LifecycleOwner;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.car.CarAppService;
import app.organicmaps.car.renderer.Renderer;
import app.organicmaps.car.screens.base.BaseMapScreen;
import app.organicmaps.car.screens.settings.DrivingOptionsScreen;
import app.organicmaps.car.util.Colors;
import app.organicmaps.car.util.RoutingUtils;
import app.organicmaps.car.util.ThemeUtils;
import app.organicmaps.car.util.UiHelpers;
import app.organicmaps.routing.NavigationService;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.LocationListener;
import app.organicmaps.sdk.routing.JunctionInfo;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.routing.RoutingInfo;
import app.organicmaps.sdk.sound.TtsPlayer;
import app.organicmaps.sdk.util.LocationUtils;
import app.organicmaps.sdk.util.StringUtils;
import app.organicmaps.sdk.util.log.Logger;
import java.util.List;
import java.util.Objects;

public class NavigationScreen extends BaseMapScreen implements RoutingController.Container, NavigationManagerCallback
{
  private static final String TAG = NavigationScreen.class.getSimpleName();

  public static final String MARKER = NavigationScreen.class.getSimpleName();

  @NonNull
  private final RoutingController mRoutingController;
  @NonNull
  private final NavigationManager mNavigationManager;
  @NonNull
  private final LocationListener mLocationListener = this::updateTrip;

  @NonNull
  private Trip mTrip = new Trip.Builder().setLoading(true).build();

  // This value is used to decide whether to display the "trip finished" toast or not
  // False: trip is finished -> show toast
  // True: navigation is cancelled by the user or host -> don't show toast
  private boolean mNavigationCancelled = false;

  private NavigationScreen(@NonNull Builder builder)
  {
    super(builder.mCarContext, builder.mSurfaceRenderer);
    mNavigationManager = builder.mCarContext.getCarService(NavigationManager.class);
    mRoutingController = RoutingController.get();
  }

  @NonNull
  @Override
  protected Template onGetTemplateImpl()
  {
    final NavigationTemplate.Builder builder = new NavigationTemplate.Builder();
    builder.setActionStrip(createActionStrip());
    builder.setMapActionStrip(UiHelpers.createMapActionStrip(getCarContext(), getSurfaceRenderer()));

    final TravelEstimate destinationTravelEstimate = getDestinationTravelEstimate();
    if (destinationTravelEstimate != null)
      builder.setDestinationTravelEstimate(destinationTravelEstimate);

    builder.setNavigationInfo(getNavigationInfo());
    return builder.build();
  }

  @Override
  public void onStopNavigation()
  {
    // PiMaps (dev-41): right after a start or a re-plan for a stop, the host's stop is a side effect of the change,
    // not the driver's: navigation goes on (and the host is told so again).
    final long now = android.os.SystemClock.elapsedRealtime();
    final long changeAt = mRoutingController.getRouteChangeAtMs();
    if (app.organicmaps.car.util.HostStopGuard.ignore(now, changeAt))
    {
      Logger.w(TAG, "AA: host stop ignored, " + (now - changeAt) + " ms after a route change");
      mNavigationManager.navigationStarted();
      return;
    }
    MwmApplication.from(getCarContext()).getLocationHelper().removeListener(mLocationListener);
    mNavigationCancelled = true;
    Logger.i(TAG, "AA cancel from NavigationScreen.onStopNavigation");
    mRoutingController.cancel();
  }

  /**
   * To verify your app's navigation functionality when you submit it to the Google Play Store, your app must implement
   * the NavigationManagerCallback.onAutoDriveEnabled callback. When this callback is called, your app must simulate
   * navigation to the chosen destination when the user begins navigation. Your app can exit this mode whenever
   * the lifecycle of the current Session reaches the Lifecycle.Event.ON_DESTROY state.
   * <a href="https://developer.android.com/training/cars/apps/navigation#simulating-navigation">More info</a>
   */
  @Override
  public void onAutoDriveEnabled()
  {
    Logger.i(TAG);

    /// @todo Pass maxDistM from RouteSimulationProvider?
    /// Result speed between points will be in range (25, 50] km/h (for 1 second update interval).
    final double kMaxDistM = 13.9; // 13.9 m/s == 50 km/h
    final JunctionInfo[] points = Framework.nativeGetRouteJunctionPoints(kMaxDistM);
    if (points == null)
    {
      Logger.e(TAG, "Navigation has not started yet");
      return;
    }

    final LocationHelper locationHelper = MwmApplication.from(getCarContext()).getLocationHelper();
    locationHelper.startNavigationSimulation(points);
  }

  @Override
  public void onNavigationCancelled()
  {
    if (!mNavigationCancelled)
      CarToast.makeText(getCarContext(), getCarContext().getString(R.string.trip_finished), CarToast.LENGTH_LONG)
          .show();
    NavigationService.stopService(getCarContext());
    ThemeUtils.update(getCarContext());
    finish();
    getScreenManager().popToRoot();
  }

  // PiMaps: popup (Android Auto alert) for an incident on the road ahead; own reports get "Gone"/"Still there".
  private final app.organicmaps.routing.PiMapsIncidents.Listener mIncidentListener = this::showIncidentAlert;

  private void showIncidentAlert(@NonNull app.organicmaps.routing.PiMapsIncidents.Incident incident, int meters)
  {
    final CarContext ctx = getCarContext();
    final String title = ctx.getString(app.organicmaps.routing.PiMapsIncidents.titleRes(incident.kind));
    String subtitle = ctx.getString(R.string.pimaps_incident_distance, meters);
    if (incident.mine)
      subtitle += " · " + ctx.getString(R.string.pimaps_report_mine);
    else if (!incident.description.isEmpty())
      subtitle += " · " + incident.description;
    try
    {
      if (ctx.getCarAppApiLevel() < androidx.car.app.versioning.CarAppApiLevels.LEVEL_5)
      {
        androidx.car.app.CarToast.makeText(ctx, title + " " + subtitle, androidx.car.app.CarToast.LENGTH_LONG).show();
        return;
      }
      final int alertId = incident.id.hashCode();
      final androidx.car.app.AppManager appManager = ctx.getCarService(androidx.car.app.AppManager.class);
      final androidx.car.app.model.Alert.Builder alert =
          new androidx.car.app.model.Alert
              .Builder(alertId, androidx.car.app.model.CarText.create(title), 10_000)
              .setSubtitle(androidx.car.app.model.CarText.create(subtitle))
              .setIcon(new CarIcon.Builder(IconCompat.createWithResource(
                                               ctx, app.organicmaps.routing.PiMapsIncidents.iconRes(incident.kind)))
                           .build());
      if (incident.mine)
      {
        alert.addAction(new Action.Builder()
                            .setTitle(ctx.getString(R.string.pimaps_report_gone))
                            .setOnClickListener(() -> {
                              app.organicmaps.routing.PiMapsIncidents.get().removeReport(ctx, incident.id);
                              appManager.dismissAlert(alertId);
                            })
                            .build());
        alert.addAction(new Action.Builder()
                            .setTitle(ctx.getString(R.string.pimaps_report_still_there))
                            .setOnClickListener(() -> appManager.dismissAlert(alertId))
                            .build());
      }
      appManager.showAlert(alert.build());
    }
    catch (Exception e)
    {
      app.organicmaps.sdk.util.log.Logger.w("NavigationScreen", "Incident alert failed: " + e);
    }
  }

  private static final int CLOSURE_ALERT_ID = 0x7069_6d63;  // "pimc"
  // PiMaps: closure question shown on the car screen (id, -1 when none) and its "answered" flag.
  private long mClosureAlertId = -1;
  @Nullable
  private boolean[] mClosureAlertAnswered;

  private final app.organicmaps.routing.PiMapsReroutePrompt.Listener mRerouteListener =
      new app.organicmaps.routing.PiMapsReroutePrompt.Listener() {
        @Override
        public void onRerouteSuggested(int gainSec, @NonNull String reason)
        {
          showRerouteAlert(gainSec, reason);
        }

        @Override
        public void onClosureSuggested(int distanceM, long id)
        {
          showClosureAlert(distanceM, id, false);
        }

        @Override
        public void onConfirmedClosureSuggested(int distanceM, long id)
        {
          showClosureAlert(distanceM, id, true);
        }

        @Override
        public void onClosureAnswered(long id)
        {
          dismissClosureAlert(id);
        }
      };

  private final app.organicmaps.routing.PiMapsArrivalWatch.Listener mArrivalListener = this::showArrivalAlert;

  /** PiMaps: "Have you arrived? End / Continue"; no answer counts as Continue. */
  private void showArrivalAlert()
  {
    final CarContext ctx = getCarContext();
    if (ctx.getCarAppApiLevel() < androidx.car.app.versioning.CarAppApiLevels.LEVEL_5)
      return;
    final int alertId = 0x7069_6d62;  // "pimb"
    try
    {
      final androidx.car.app.AppManager appManager = ctx.getCarService(androidx.car.app.AppManager.class);
      final boolean[] answered = {false};
      final androidx.car.app.model.Alert alert =
          new androidx.car.app.model.Alert
              .Builder(alertId, androidx.car.app.model.CarText.create(ctx.getString(R.string.pimaps_arrived_question)),
                       20_000)
              .setSubtitle(androidx.car.app.model.CarText.create(ctx.getString(R.string.pimaps_arrived_question_why)))
              .addAction(new Action.Builder()
                             .setTitle(ctx.getString(R.string.pimaps_arrived_end))
                             .setOnClickListener(() -> {
                               answered[0] = true;
                               appManager.dismissAlert(alertId);
                               app.organicmaps.routing.PiMapsArrivalWatch.endTrip(ctx);
                             })
                             .build())
              .addAction(new Action.Builder()
                             .setTitle(ctx.getString(R.string.pimaps_arrived_continue))
                             .setOnClickListener(() -> {
                               answered[0] = true;
                               appManager.dismissAlert(alertId);
                               app.organicmaps.routing.PiMapsArrivalWatch.continueTrip();
                             })
                             .build())
              .setCallback(new androidx.car.app.model.AlertCallback() {
                @Override
                public void onCancel(int reason)
                {
                  if (!answered[0])
                    app.organicmaps.routing.PiMapsArrivalWatch.continueTrip();
                }

                @Override
                public void onDismiss()
                {}
              })
              .build();
      appManager.showAlert(alert);
    }
    catch (Exception e)
    {
      app.organicmaps.sdk.util.log.Logger.w("NavigationScreen", "Arrival alert failed: " + e);
    }
  }

  /** PiMaps: the closure question {@code id} was answered on the phone or expired: close the alert silently. */
  private void dismissClosureAlert(long id)
  {
    if (id != mClosureAlertId || mClosureAlertAnswered == null || mClosureAlertAnswered[0])
      return;
    // Flag first, so onCancel does not answer again.
    mClosureAlertAnswered[0] = true;
    mClosureAlertId = -1;
    try
    {
      getCarContext().getCarService(androidx.car.app.AppManager.class).dismissAlert(CLOSURE_ALERT_ID);
    }
    catch (Exception e)
    {
      app.organicmaps.sdk.util.log.Logger.w("NavigationScreen", "Closure alert dismiss failed: " + e);
    }
  }

  /**
   * PiMaps: closure reported by TomTom where Google sees traffic moving; avoid it only on "Avoid". "Keep route"
   * and no answer keep it on the route for the rest of the trip. {@code confirmed}: the second question, on a kept
   * closure that now looks real ("The closure seems confirmed").
   */
  private void showClosureAlert(int distanceM, long id, boolean confirmed)
  {
    final CarContext ctx = getCarContext();
    if (ctx.getCarAppApiLevel() < androidx.car.app.versioning.CarAppApiLevels.LEVEL_5)
      return;
    final app.organicmaps.routing.PiMapsReroutePrompt prompt = app.organicmaps.routing.PiMapsReroutePrompt.get();
    final int alertId = CLOSURE_ALERT_ID;
    final boolean[] answered = {false};
    final Runnable keep = confirmed ? () -> prompt.keepConfirmedClosure(id) : () -> prompt.keepClosure(id);
    final Runnable avoid = confirmed ? () -> prompt.acceptConfirmedClosure(id) : () -> prompt.acceptClosure(id);
    try
    {
      final androidx.car.app.AppManager appManager = ctx.getCarService(androidx.car.app.AppManager.class);
      final androidx.car.app.model.Alert alert =
          new androidx.car.app.model.Alert
              .Builder(alertId,
                       androidx.car.app.model.CarText.create(ctx.getString(
                           confirmed ? R.string.pimaps_closure_confirmed : R.string.pimaps_closure_uncertain)),
                       15_000)
              .setSubtitle(androidx.car.app.model.CarText.create(ctx.getString(
                  confirmed ? R.string.pimaps_closure_confirmed_why : R.string.pimaps_closure_uncertain_why,
                  app.organicmaps.routing.PiMapsReroutePrompt.formatDistance(distanceM))))
              .setIcon(new CarIcon.Builder(IconCompat.createWithResource(
                                               ctx, app.organicmaps.routing.PiMapsIncidents.iconRes(
                                                        app.organicmaps.routing.PiMapsIncidents.KIND_CLOSED)))
                           .build())
              .addAction(new Action.Builder()
                             .setTitle(ctx.getString(R.string.pimaps_closure_avoid))
                             .setOnClickListener(() -> {
                               answered[0] = true;
                               appManager.dismissAlert(alertId);
                               avoid.run();
                             })
                             .build())
              .addAction(new Action.Builder()
                             .setTitle(ctx.getString(R.string.pimaps_closure_keep))
                             .setOnClickListener(() -> {
                               answered[0] = true;
                               appManager.dismissAlert(alertId);
                               keep.run();
                             })
                             .build())
              .setCallback(new androidx.car.app.model.AlertCallback() {
                @Override
                public void onCancel(int reason)
                {
                  if (!answered[0])
                    keep.run();
                }

                @Override
                public void onDismiss()
                {}
              })
              .build();
      appManager.showAlert(alert);
      mClosureAlertId = id;
      mClosureAlertAnswered = answered;
    }
    catch (Exception e)
    {
      app.organicmaps.sdk.util.log.Logger.w("NavigationScreen", "Closure alert failed: " + e);
    }
  }

  /** PiMaps: traffic on the route; re-plan only on "Find faster route". No answer counts as no. */
  private void showRerouteAlert(int gainSec, @NonNull String reason)
  {
    final CarContext ctx = getCarContext();
    if (ctx.getCarAppApiLevel() < androidx.car.app.versioning.CarAppApiLevels.LEVEL_5)
      return;
    final app.organicmaps.routing.PiMapsReroutePrompt prompt = app.organicmaps.routing.PiMapsReroutePrompt.get();
    final int minutes = Math.max(1, Math.round(gainSec / 60f));
    final int alertId = 0x7069_6d61;  // "pima"
    try
    {
      final androidx.car.app.AppManager appManager = ctx.getCarService(androidx.car.app.AppManager.class);
      final boolean[] answered = {false};
      final androidx.car.app.model.Alert alert =
          new androidx.car.app.model.Alert
              .Builder(alertId, androidx.car.app.model.CarText.create(ctx.getString(R.string.pimaps_faster_title, minutes)),
                       15_000)
              .setSubtitle(androidx.car.app.model.CarText.create(reason))
              .setIcon(new CarIcon.Builder(IconCompat.createWithResource(
                                               ctx, app.organicmaps.routing.PiMapsIncidents.iconRes(
                                                        app.organicmaps.routing.PiMapsIncidents.KIND_JAM)))
                           .build())
              .addAction(new Action.Builder()
                             .setTitle(ctx.getString(R.string.pimaps_faster_yes))
                             .setOnClickListener(() -> {
                               answered[0] = true;
                               prompt.accept();
                               appManager.dismissAlert(alertId);
                             })
                             .build())
              .addAction(new Action.Builder()
                             .setTitle(ctx.getString(R.string.pimaps_reroute_no))
                             .setOnClickListener(() -> {
                               answered[0] = true;
                               prompt.decline();
                               appManager.dismissAlert(alertId);
                             })
                             .build())
              .setCallback(new androidx.car.app.model.AlertCallback() {
                @Override
                public void onCancel(int reason)
                {
                  if (!answered[0])
                    prompt.decline();
                }

                @Override
                public void onDismiss()
                {}
              })
              .build();
      appManager.showAlert(alert);
    }
    catch (Exception e)
    {
      app.organicmaps.sdk.util.log.Logger.w("NavigationScreen", "Reroute alert failed: " + e);
    }
  }

  @Override
  public void onCreate(@NonNull LifecycleOwner owner)
  {
    super.onCreate(owner);
    mRoutingController.attach(this);
    ThemeUtils.update(getCarContext());
    mNavigationManager.setNavigationManagerCallback(this);
    mNavigationManager.navigationStarted();
    app.organicmaps.car.renderer.SurfaceCallbackBase.refreshNavigationLayout(); // PiMaps

    MwmApplication.from(getCarContext()).getLocationHelper().addListener(mLocationListener);
    app.organicmaps.routing.PiMapsIncidents.get().addListener(mIncidentListener);
    app.organicmaps.routing.PiMapsReroutePrompt.get().addListener(mRerouteListener);
    app.organicmaps.routing.PiMapsArrivalWatch.addListener(mArrivalListener);
    if (LocationUtils.checkFineLocationPermission(getCarContext()))
      NavigationService.startForegroundService(getCarContext(),
                                               CarAppService.getCarNotificationExtender(getCarContext()));
    updateTrip(/* location */ null);
  }

  @Override
  public void onResume(@NonNull LifecycleOwner owner)
  {
    super.onResume(owner);
    mRoutingController.attach(this);
  }

  @Override
  public void onDestroy(@NonNull LifecycleOwner owner)
  {
    super.onDestroy(owner);
    MwmApplication.from(getCarContext()).getLocationHelper().removeListener(mLocationListener);
    app.organicmaps.routing.PiMapsIncidents.get().removeListener(mIncidentListener);
    app.organicmaps.routing.PiMapsReroutePrompt.get().removeListener(mRerouteListener);
    app.organicmaps.routing.PiMapsArrivalWatch.removeListener(mArrivalListener);

    if (mRoutingController.isNavigating())
      mRoutingController.onSaveState();
    mRoutingController.detach();
    mNavigationManager.navigationEnded();
    mNavigationManager.clearNavigationManagerCallback();
    app.organicmaps.car.renderer.SurfaceCallbackBase.refreshNavigationLayout(); // PiMaps
    getSurfaceRenderer().hideSpeedLimit();
  }

  @NonNull
  private ActionStrip createActionStrip()
  {
    final Action.Builder stopActionBuilder = new Action.Builder();
    stopActionBuilder.setIcon(
        new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), R.drawable.ic_close)).build());
    stopActionBuilder.setOnClickListener(() -> {
      mNavigationCancelled = true;
      Logger.i(TAG, "AA cancel from NavigationScreen stop button");
      mRoutingController.cancel();
    });

    // PiMaps: "Route": trip summary, add a stop (search) and the next turns.
    final Action searchAction = new Action.Builder()
        .setIcon(
            new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), R.drawable.ic_list_with_icons)).build())
        .setOnClickListener(() -> getScreenManager().push(new RouteScreen(getCarContext(), getSurfaceRenderer())))
        .build();

    // PiMaps: report an incident (police, accident, ...). Replaces the settings button while navigating
    // (the strip holds four actions at most).
    final Action reportAction = new Action.Builder()
        .setIcon(new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), R.drawable.ic_pimaps_report)).build())
        .setOnClickListener(() -> getScreenManager().push(new ReportScreen(getCarContext(), getSurfaceRenderer())))
        .build();

    final ActionStrip.Builder builder = new ActionStrip.Builder();
    builder.addAction(reportAction);
    builder.addAction(searchAction);
    builder.addAction(createTtsAction());
    builder.addAction(stopActionBuilder.build());
    return builder.build();
  }

  @Nullable
  private TravelEstimate getDestinationTravelEstimate()
  {
    if (mTrip.isLoading())
      return null;

    List<TravelEstimate> travelEstimates = mTrip.getDestinationTravelEstimates();
    if (travelEstimates.size() != 1)
      throw new RuntimeException("TravelEstimates size must be 1");

    return travelEstimates.get(0);
  }

  @NonNull
  private NavigationTemplate.NavigationInfo getNavigationInfo()
  {
    final androidx.car.app.navigation.model.RoutingInfo.Builder builder =
        new androidx.car.app.navigation.model.RoutingInfo.Builder();

    if (mTrip.isLoading())
    {
      builder.setLoading(true);
      return builder.build();
    }

    final List<Step> steps = mTrip.getSteps();
    final List<TravelEstimate> stepsEstimates = mTrip.getStepTravelEstimates();
    if (steps.isEmpty())
      throw new RuntimeException("Steps size must be at least 1");

    builder.setCurrentStep(steps.get(0), Objects.requireNonNull(stepsEstimates.get(0).getRemainingDistance()));
    if (steps.size() > 1)
      builder.setNextStep(steps.get(1));

    return builder.build();
  }

  private void onSettingsResult(@Nullable Object result)
  {
    if (result == null || result != DrivingOptionsScreen.DRIVING_OPTIONS_RESULT_CHANGED)
      return;

    // TODO (AndrewShkrob): Need to rebuild the route with updated driving options
    Logger.d(TAG, "Driving options changed");
  }

  @NonNull
  private Action createTtsAction()
  {
    final Action.Builder ttsActionBuilder = new Action.Builder();
    @DrawableRes
    final int imgRes = TtsPlayer.isEnabled() ? R.drawable.ic_voice_on : R.drawable.ic_voice_off;
    ttsActionBuilder.setIcon(new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), imgRes)).build());
    ttsActionBuilder.setOnClickListener(() -> {
      TtsPlayer.setEnabled(!TtsPlayer.isEnabled());
      invalidate();
    });

    return ttsActionBuilder.build();
  }

  private void updateTrip(@Nullable Location location)
  {
    final RoutingInfo info = Framework.nativeGetRouteFollowingInfo();
    mTrip = RoutingUtils.createTrip(getCarContext(), info, RoutingController.get().getEndPoint());
    mNavigationManager.updateTrip(mTrip);
    if (info != null)
      updateSpeedLimit(info, location);
    invalidate();
  }

  private void updateSpeedLimit(@NonNull final RoutingInfo info, @Nullable Location location)
  {
    final boolean speedLimitExceeded = location != null && info.speedLimitMps < location.getSpeed();
    getSurfaceRenderer().setSpeedLimit(StringUtils.nativeFormatSpeed(info.speedLimitMps), speedLimitExceeded);
  }

  /**
   * A builder of {@link NavigationScreen}.
   */
  public static final class Builder
  {
    @NonNull
    private final CarContext mCarContext;
    @NonNull
    private final Renderer mSurfaceRenderer;

    public Builder(@NonNull final CarContext carContext, @NonNull final Renderer surfaceRenderer)
    {
      mCarContext = carContext;
      mSurfaceRenderer = surfaceRenderer;
    }

    @NonNull
    public NavigationScreen build()
    {
      final NavigationScreen navigationScreen = new NavigationScreen(this);
      navigationScreen.setMarker(MARKER);
      return navigationScreen;
    }
  }
}
