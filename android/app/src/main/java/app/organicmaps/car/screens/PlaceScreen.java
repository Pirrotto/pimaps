package app.organicmaps.car.screens;

import static android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;
import static android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE;

import android.content.Intent;
import android.net.Uri;
import android.text.SpannableString;
import android.text.TextUtils;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.car.app.CarContext;
import androidx.car.app.CarToast;
import androidx.car.app.model.Action;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.DistanceSpan;
import androidx.car.app.model.DurationSpan;
import androidx.car.app.model.ForegroundCarColorSpan;
import androidx.car.app.model.Header;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.Pane;
import androidx.car.app.model.PaneTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.Template;
import androidx.car.app.navigation.model.MapWithContentTemplate;
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate;
import androidx.core.graphics.drawable.IconCompat;
import androidx.lifecycle.LifecycleOwner;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.car.renderer.Renderer;
import app.organicmaps.car.screens.base.BaseMapScreen;
import app.organicmaps.car.screens.download.DownloadMapsScreenBuilder;
import app.organicmaps.car.screens.settings.DrivingOptionsScreen;
import app.organicmaps.car.util.Colors;
import app.organicmaps.car.util.OnBackPressedCallback;
import app.organicmaps.car.util.RoutingHelpers;
import app.organicmaps.car.util.UiHelpers;
import app.organicmaps.routing.PiMapsAlertGate;
import app.organicmaps.routing.PiMapsRouteOptions;
import app.organicmaps.routing.PiMapsVoiceText;
import app.organicmaps.routing.ResultCodesHelper;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Router;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.bookmarks.data.Metadata;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.routing.RoutingInfo;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.sdk.util.log.Logger;
import java.util.List;
import java.util.Objects;

public class PlaceScreen extends BaseMapScreen implements OnBackPressedCallback.Callback, RoutingController.Container
{
  private static final String TAG = PlaceScreen.class.getSimpleName();

  public static final Router ROUTER = Router.Vehicle;

  @Nullable
  private MapObject mMapObject;
  private boolean mIsBuildError = false;
  // PiMaps: a place opened while navigating is offered as an extra stop (like Google Maps).
  private boolean mAddStopMode = false;

  @NonNull
  private final RoutingController mRoutingController;

  @NonNull
  private final OnBackPressedCallback mOnBackPressedCallback;
  /** PiMaps (alternative routes): redraw when the route options change (new one, selection). */
  private final PiMapsRouteOptions.Listener mRouteOptionsListener = (options, selected) -> invalidate();

  private PlaceScreen(@NonNull Builder builder)
  {
    super(builder.mCarContext, builder.mSurfaceRenderer);
    mMapObject = builder.mMapObject;
    mRoutingController = RoutingController.get();
    mOnBackPressedCallback = new OnBackPressedCallback(getCarContext(), this);
  }

  @NonNull
  @Override
  protected Template onGetTemplateImpl()
  {
    // PiMaps (alternative routes): with more than one route, the car's own route preview list.
    if (!mAddStopMode && !mIsBuildError && PiMapsRouteOptions.get().hasChoice())
      return createRouteOptionsTemplate();
    final MapWithContentTemplate.Builder builder = new MapWithContentTemplate.Builder();
    builder.setMapController(UiHelpers.createMapController(getCarContext(), getSurfaceRenderer()));
    builder.setActionStrip(UiHelpers.createSettingsActionStrip(this, getSurfaceRenderer()));
    builder.setContentTemplate(createPaneTemplate());
    return builder.build();
  }

  @Override
  public void onCreate(@NonNull LifecycleOwner owner)
  {
    super.onCreate(owner);
    mRoutingController.restore();
    if (mRoutingController.isNavigating() && mRoutingController.getLastRouterType() == ROUTER)
    {
      if (mMapObject != null)
      {
        mAddStopMode = true;
        return;
      }
      showNavigation(true);
      return;
    }

    mRoutingController.attach(this);
    if (mMapObject == null)
      mRoutingController.restoreRoute();
    else
    {
      final boolean isPlanningMode = mRoutingController.isPlanning();
      final boolean hasIncorrectEndPoint =
          isPlanningMode && (!MapObject.same(mMapObject, mRoutingController.getEndPoint()));
      final boolean hasIncorrectRouterType = mRoutingController.getLastRouterType() != ROUTER;
      if (hasIncorrectRouterType)
      {
        mRoutingController.setRouterType(ROUTER);
        if (isPlanningMode)
          mRoutingController.rebuildLastRoute();
        else
          mRoutingController.prepare(MwmApplication.from(getCarContext()).getLocationHelper().getMyPosition(),
                                     mMapObject);
      }
      else if (hasIncorrectEndPoint || !isPlanningMode)
      {
        mRoutingController.prepare(MwmApplication.from(getCarContext()).getLocationHelper().getMyPosition(),
                                   mMapObject);
      }
    }
  }

  @Override
  public void onResume(@NonNull LifecycleOwner owner)
  {
    super.onResume(owner);
    if (!mAddStopMode)
    {
      mRoutingController.attach(this);
      PiMapsRouteOptions.get().addListener(mRouteOptionsListener);
    }
  }

  @Override
  public void onPause(@NonNull LifecycleOwner owner)
  {
    super.onPause(owner);
    PiMapsRouteOptions.get().removeListener(mRouteOptionsListener);
  }

  /**
   * PiMaps (alternative routes): up to 3 routes, each row with its label, time and arrival, and length. Choosing a
   * row shows that route on the car's map; "Start" drives it. Short texts only.
   */
  @NonNull
  private Template createRouteOptionsTemplate()
  {
    final CarContext ctx = getCarContext();
    final PiMapsRouteOptions options = PiMapsRouteOptions.get();
    final List<PiMapsRouteOptions.Option> list = options.getOptions();
    final ItemList.Builder items = new ItemList.Builder();
    for (int i = 0; i < list.size() && i < 3; i++)
    {
      final PiMapsRouteOptions.Option o = list.get(i);
      final String label = PiMapsRouteOptions.label(ctx, o);
      // PiMaps: RoutePreviewNavigationTemplate refuses rows without a DurationSpan or DistanceSpan (the
      // car app crashed as soon as a second route arrived). The car draws the time and the length itself.
      final SpannableString time = new SpannableString(
          "  · " + ctx.getString(R.string.pimaps_route_arrive_at, PiMapsRouteOptions.arrival(ctx, o)));
      time.setSpan(DurationSpan.create(Math.max(0, o.timeSec)), 0, 1, SPAN_INCLUSIVE_INCLUSIVE);
      final SpannableString length = new SpannableString(" ");
      length.setSpan(DistanceSpan.create(routeLength(o.lengthM)), 0, 1, SPAN_INCLUSIVE_INCLUSIVE);
      length.setSpan(ForegroundCarColorSpan.create(Colors.DISTANCE), 0, 1, SPAN_EXCLUSIVE_EXCLUSIVE);
      items.addItem(new Row.Builder()
                        .setTitle(label.isEmpty() ? ctx.getString(R.string.pimaps_route_option_n, i + 1) : label)
                        .addText(time)
                        .addText(length)
                        .build());
    }
    items.setSelectedIndex(Math.min(options.getSelected(), Math.min(list.size(), 3) - 1));
    items.setOnSelectedListener(options::select);

    final RoutePreviewNavigationTemplate.Builder builder = new RoutePreviewNavigationTemplate.Builder();
    if (ctx.getCarAppApiLevel() >= 7)
      builder.setHeader(createHeader());
    else
    {
      getCarContext().getOnBackPressedDispatcher().addCallback(this, mOnBackPressedCallback);
      builder.setHeaderAction(Action.BACK);
      builder.setTitle(mMapObject != null ? mMapObject.getTitle() : ctx.getString(R.string.pimaps_route_options_title));
    }
    builder.setItemList(items.build());
    builder.setNavigateAction(new Action.Builder()
                                  .setTitle(ctx.getString(R.string.p2p_start))
                                  .setOnClickListener(() -> {
                                    Config.acceptRoutingDisclaimer();
                                    mRoutingController.start();
                                  })
                                  .build());
    builder.setActionStrip(UiHelpers.createSettingsActionStrip(this, getSurfaceRenderer()));
    builder.setMapActionStrip(UiHelpers.createMapActionStrip(ctx, getSurfaceRenderer()));
    return builder.build();
  }

  /** PiMaps: a route length for the car's DistanceSpan, in the same units as the phone cards. */
  @NonNull
  private static androidx.car.app.model.Distance routeLength(double meters)
  {
    if (meters < 1000)
      return androidx.car.app.model.Distance.create(Math.max(0, Math.round(meters)),
                                                    androidx.car.app.model.Distance.UNIT_METERS);
    final double km = meters / 1000.0;
    return km < 10 ? androidx.car.app.model.Distance.create(Math.round(km * 10) / 10.0,
                                                            androidx.car.app.model.Distance.UNIT_KILOMETERS_P1)
                   : androidx.car.app.model.Distance.create(Math.round(km),
                                                            androidx.car.app.model.Distance.UNIT_KILOMETERS);
  }

  @Override
  public void onDestroy(@NonNull LifecycleOwner owner)
  {
    super.onDestroy(owner);
    if (mRoutingController.isPlanning())
      mRoutingController.onSaveState();
    if (!mRoutingController.isNavigating())
      mRoutingController.detach();
  }

  @NonNull
  private Header createHeader()
  {
    final Header.Builder builder = new Header.Builder();
    builder.setStartHeaderAction(Action.BACK);
    getCarContext().getOnBackPressedDispatcher().addCallback(this, mOnBackPressedCallback);
    builder.addEndHeaderAction(createDrivingOptionsAction());
    return builder.build();
  }

  @NonNull
  private PaneTemplate createPaneTemplate()
  {
    final PaneTemplate.Builder builder = new PaneTemplate.Builder(createPane());
    builder.setHeader(createHeader());
    return builder.build();
  }

  @NonNull
  private Pane createPane()
  {
    final Pane.Builder builder = new Pane.Builder();
    if (mAddStopMode)
    {
      builder.addRow(getPlaceDescription());
      builder.addAction(new Action.Builder()
                            .setBackgroundColor(Colors.START_NAVIGATION)
                            .setFlags(Action.FLAG_DEFAULT)
                            .setTitle(getCarContext().getString(R.string.pimaps_add_stop))
                            .setOnClickListener(this::addAsStop)
                            .build());
      return builder.build();
    }
    final RoutingInfo routingInfo = Framework.nativeGetRouteFollowingInfo();

    if (routingInfo == null && !mIsBuildError)
    {
      builder.setLoading(true);
      return builder.build();
    }

    builder.addRow(getPlaceDescription());
    if (routingInfo != null)
      builder.addRow(getPlaceRouteInfo(routingInfo));

    final Row placeOpeningHours =
        UiHelpers.getPlaceOpeningHoursRow(Objects.requireNonNull(mMapObject), getCarContext());
    if (placeOpeningHours != null)
      builder.addRow(placeOpeningHours);

    createPaneActions(builder);

    return builder.build();
  }

  @NonNull
  private Row getPlaceDescription()
  {
    Objects.requireNonNull(mMapObject);

    final Row.Builder builder = new Row.Builder();
    builder.setTitle(mMapObject.getTitle());
    if (!mMapObject.getSubtitle().isEmpty())
      builder.addText(mMapObject.getSubtitle());
    String address = mMapObject.getAddress();
    if (address.isEmpty())
      address = Framework.nativeGetAddress(mMapObject.getLat(), mMapObject.getLon());
    if (!address.isEmpty())
      builder.addText(address);
    return builder.build();
  }

  @NonNull
  private Row getPlaceRouteInfo(@NonNull RoutingInfo routingInfo)
  {
    final Row.Builder builder = new Row.Builder();

    final SpannableString time = new SpannableString(" ");
    time.setSpan(DurationSpan.create(routingInfo.totalTimeInSeconds), 0, 1, SPAN_INCLUSIVE_INCLUSIVE);
    builder.setTitle(time);

    final SpannableString distance = new SpannableString(" ");
    distance.setSpan(DistanceSpan.create(RoutingHelpers.createDistance(routingInfo.distToTarget)), 0, 1,
                     SPAN_INCLUSIVE_INCLUSIVE);
    distance.setSpan(ForegroundCarColorSpan.create(Colors.DISTANCE), 0, 1, SPAN_EXCLUSIVE_EXCLUSIVE);
    builder.addText(distance);

    return builder.build();
  }

  private void createPaneActions(@NonNull Pane.Builder builder)
  {
    Objects.requireNonNull(mMapObject);

    final String phones = mMapObject.getMetadata(Metadata.MetadataType.FMD_PHONE_NUMBER);
    if (!TextUtils.isEmpty(phones))
    {
      final String phoneNumber = phones.split(";", 1)[0];
      final Action.Builder openDialBuilder = new Action.Builder();
      openDialBuilder.setIcon(
          new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), R.drawable.ic_phone)).build());
      openDialBuilder.setOnClickListener(
          () -> getCarContext().startCarApp(new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + phoneNumber))));
      builder.addAction(openDialBuilder.build());
    }

    // Don't show `Start` button when build error.
    if (mIsBuildError)
      return;

    final Action.Builder startRouteBuilder = new Action.Builder();
    startRouteBuilder.setBackgroundColor(Colors.START_NAVIGATION);
    startRouteBuilder.setFlags(Action.FLAG_DEFAULT);
    startRouteBuilder.setTitle(getCarContext().getString(R.string.p2p_start));
    startRouteBuilder.setIcon(
        new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), R.drawable.ic_follow_and_rotate)).build());
    startRouteBuilder.setOnClickListener(() -> {
      Config.acceptRoutingDisclaimer();
      mRoutingController.start();
    });

    builder.addAction(startRouteBuilder.build());
  }

  @NonNull
  private Action createDrivingOptionsAction()
  {
    return new Action.Builder()
        .setIcon(new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), R.drawable.ic_settings)).build())
        .setOnClickListener(
            ()
                -> getScreenManager().pushForResult(new DrivingOptionsScreen(getCarContext(), getSurfaceRenderer()),
                                                    this::onDrivingOptionsResult))
        .build();
  }

  private void onDrivingOptionsResult(@Nullable Object result)
  {
    if (result == null || result != DrivingOptionsScreen.DRIVING_OPTIONS_RESULT_CHANGED)
      return;

    // Driving Options changed. Let's rebuild the route
    mRoutingController.rebuildLastRoute();
  }

  private void addAsStop()
  {
    final MapObject stop = Objects.requireNonNull(mMapObject);
    if (mRoutingController.isNavigating())
    {
      // PiMaps (dev-41): while navigating, the route is re-planned through the stop and the same navigation screen
      // goes on (no planning state, no new start: the host then stopped navigation and the route was lost). The tap
      // on "Add stop" is the confirmation.
      final CarContext ctx = getCarContext();
      final boolean started = mRoutingController.addStopWhileNavigating(stop, ok -> {
        if (ok)
          PiMapsAlertGate.speak(PiMapsVoiceText.get(ctx, R.string.pimaps_stop_added), PiMapsAlertGate.PRIORITY_OTHER);
        else
          CarToast.makeText(ctx, R.string.pimaps_stop_not_added, CarToast.LENGTH_LONG).show();
      });
      if (!started)
        CarToast.makeText(ctx, R.string.pimaps_stop_not_added, CarToast.LENGTH_LONG).show();
      getScreenManager().popTo(NavigationScreen.MARKER);
      return;
    }
    // The route goes back to planning with the new stop; this screen then shows it with the Start button.
    mAddStopMode = false;
    mRoutingController.attach(this);
    mRoutingController.addStop(Objects.requireNonNull(mMapObject));
    invalidate();
  }

  @Override
  public void onBackPressed()
  {
    if (mAddStopMode)
    {
      // Keep the current navigation running.
      getScreenManager().pop();
      return;
    }
    Logger.i(TAG, "AA cancel from PlaceScreen.onBackPressed");
    mRoutingController.cancel();
  }

  @Override
  public void showRoutePlan(boolean show, @Nullable Runnable completionListener)
  {
    if (!show)
      return;

    if (completionListener != null)
      completionListener.run();
  }

  @Override
  public void showNavigation(boolean show)
  {
    if (show)
    {
      getScreenManager().popToRoot();
      getScreenManager().push(new NavigationScreen.Builder(getCarContext(), getSurfaceRenderer()).build());
    }
  }

  @Override
  public void onBuiltRoute()
  {
    Framework.nativeDeactivateMapSelectionCircle(true);
    mMapObject = mRoutingController.getEndPoint();
    invalidate();
  }

  @Override
  public void onPlanningCancelled()
  {
    Framework.nativeDeactivateMapSelectionCircle(true);
  }

  @Override
  public void onCommonBuildError(int lastResultCode, @NonNull String[] lastMissingMaps)
  {
    if (ResultCodesHelper.isDownloadable(lastResultCode, lastMissingMaps.length))
      getScreenManager().pushForResult(
          new DownloadMapsScreenBuilder(getCarContext())
              .setDownloaderType(DownloadMapsScreenBuilder.DownloaderType.BuildRoute)
              .setMissingMaps(lastMissingMaps)
              .setResultCode(lastResultCode)
              .build(),
          (result) -> {
            if (Boolean.FALSE.equals(result))
            {
              CarToast.makeText(getCarContext(), R.string.unable_to_calc_alert_title, CarToast.LENGTH_LONG).show();
              mIsBuildError = true;
            }
            else
              mRoutingController.checkAndBuildRoute();
            invalidate();
          });
    else
    {
      CarToast.makeText(getCarContext(), R.string.unable_to_calc_alert_title, CarToast.LENGTH_LONG).show();
      mIsBuildError = true;
      invalidate();
    }
  }

  @Override
  public void onDrivingOptionsBuildError()
  {
    onCommonBuildError(-1, new String[0]);
  }

  /**
   * A builder of {@link PlaceScreen}.
   */
  public static final class Builder
  {
    @NonNull
    private final CarContext mCarContext;
    @NonNull
    private final Renderer mSurfaceRenderer;
    @Nullable
    private MapObject mMapObject;

    public Builder(@NonNull final CarContext carContext, @NonNull final Renderer surfaceRenderer)
    {
      mCarContext = carContext;
      mSurfaceRenderer = surfaceRenderer;
    }

    public Builder setMapObject(@Nullable MapObject mapObject)
    {
      mMapObject = mapObject;
      return this;
    }

    @NonNull
    public PlaceScreen build()
    {
      return new PlaceScreen(this);
    }
  }
}
