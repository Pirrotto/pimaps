package app.organicmaps.sdk;

import android.content.Context;
import android.graphics.Bitmap;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.Size;
import app.organicmaps.sdk.api.ParsedRoutingData;
import app.organicmaps.sdk.api.ParsedSearchRequest;
import app.organicmaps.sdk.api.RequestType;
import app.organicmaps.sdk.bookmarks.data.ChargeSocketDescriptor;
import app.organicmaps.sdk.bookmarks.data.DistanceAndAzimut;
import app.organicmaps.sdk.bookmarks.data.FeatureId;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.routing.JunctionInfo;
import app.organicmaps.sdk.routing.RouteMarkData;
import app.organicmaps.sdk.routing.RouteMarkType;
import app.organicmaps.sdk.routing.RoutePlan;
import app.organicmaps.sdk.routing.RoutingInfo;
import app.organicmaps.sdk.routing.RoutingListener;
import app.organicmaps.sdk.routing.RoutingLoadPointsListener;
import app.organicmaps.sdk.routing.RoutingProgressListener;
import app.organicmaps.sdk.routing.RoutingRecommendationListener;
import app.organicmaps.sdk.routing.TransitRouteInfo;
import app.organicmaps.sdk.settings.SpeedCameraMode;
import app.organicmaps.sdk.util.Constants;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * This class wraps android::Framework.cpp class
 * via static methods
 */
public class Framework
{
  // Used by JNI.
  @Keep
  @SuppressWarnings("unused")
  public static class Params3dMode
  {
    public boolean enabled;
    public boolean buildings;
  }

  // Used by JNI.
  @Keep
  @SuppressWarnings("unused")
  public static class RouteAltitudeLimits
  {
    public int totalAscent;
    public int totalDescent;
    public String totalAscentString;
    public String totalDescentString;
    public boolean isMetricUnits;
  }

  // Used by JNI.
  @Keep
  public static class AccessibilityNodeContext
  {
    // Rect
    public double top;
    public double left;
    public double bottom;
    public double right;

    // AccessibilityNodeInfo
    public String accessibilityLabel;
    public int explorationType;
  }

  // this class is just bridge between Java and C++ worlds, we must not create it
  private Framework() {}

  public static String getHttpGe0Url(double lat, double lon, double zoomLevel, String name)
  {
    return nativeGetGe0Url(lat, lon, zoomLevel, name)
        .replaceFirst(Constants.Url.SHORT_SHARE_PREFIX, Constants.Url.HTTP_SHARE_PREFIX)
        .replaceFirst(Constants.Url.SHORT_SHARE_PREFIX_OLD, Constants.Url.HTTP_SHARE_PREFIX);
  }

  /**
   * Generates Bitmap with route altitude image chart taking into account current map style.
   * @param width is width of the image.
   * @param height is height of the image.
   * @return Bitmap if there's pedestrian or bicycle route and null otherwise.
   */
  @Nullable
  public static Bitmap generateRouteAltitudeChart(int width, int height, @NonNull RouteAltitudeLimits limits)
  {
    if (width <= 0 || height <= 0)
      return null;

    final int[] altitudeChartBits = Framework.nativeGenerateRouteAltitudeChartBits(width, height, limits);
    if (altitudeChartBits == null)
      return null;

    return Bitmap.createBitmap(altitudeChartBits, width, height, Bitmap.Config.ARGB_8888);
  }

  public static void setSpeedCamerasMode(@NonNull SpeedCameraMode mode)
  {
    nativeSetSpeedCamManagerMode(mode.ordinal());
  }

  public static native void nativeRestoreDownloadQueue();

  public static native void nativeShowTrackRect(long track);

  public static native int nativeGetDrawScale();

  public static native void nativePokeSearchInViewport();

  @Size(2)
  public static native double[] nativeGetScreenRectCenter();

  public static native DistanceAndAzimut nativeGetDistanceAndAzimuth(double dstMerX, double dstMerY, double srcLat,
                                                                     double srcLon, double north);

  public static native DistanceAndAzimut nativeGetDistanceAndAzimuthFromLatLon(double dstLat, double dstLon,
                                                                               double srcLat, double srcLon,
                                                                               double north);

  public static native String nativeFormatLatLon(double lat, double lon, int coordFormat);

  public static native String nativeFormatAltitude(double alt);

  public static native String nativeFormatSpeed(double speed);

  public static native String nativeGetGe0Url(double lat, double lon, double zoomLevel, String name);
  public static native String nativeGetGeoUri(double lat, double lon, double zoomLevel, String name);

  public static native String nativeGetAddress(double lat, double lon);

  public static native void nativePlacePageActivationListener(@NonNull PlacePageActivationListener listener);

  public static native void nativeRemovePlacePageActivationListener(@NonNull PlacePageActivationListener listener);

  //  @UiThread
  //  public static native String nativeGetOutdatedCountriesString();
  //
  //  @UiThread
  //  @NonNull
  //  public static native String[] nativeGetOutdatedCountries();
  //
  //  @UiThread
  //  @DoAfterUpdate
  //  public static native int nativeToDoAfterUpdate();
  //
  //  public static native boolean nativeIsDataVersionChanged();
  //
  //  public static native void nativeUpdateSavedDataVersion();

  private static native long nativeGetDataVersion();

  public static Date getDataVersion()
  {
    long dataVersion = nativeGetDataVersion();
    final SimpleDateFormat format = new SimpleDateFormat("yyMMdd", Locale.ENGLISH);
    try
    {
      return format.parse(String.valueOf(dataVersion));
    }
    catch (ParseException e)
    {
      throw new AssertionError("Invalid data version code: " + dataVersion);
    }
  }

  public static native void nativeClearApiPoints();

  @NonNull
  public static native @RequestType int nativeParseAndSetApiUrl(String url);
  public static native ParsedRoutingData nativeGetParsedRoutingData();
  public static native ParsedSearchRequest nativeGetParsedSearchRequest();
  public static native @Nullable String nativeGetParsedAppName();
  public static native @Nullable String nativeGetParsedOAuth2Code();
  @Nullable
  @Size(2)
  public static native double[] nativeGetParsedCenterLatLon();
  public static native @Nullable String nativeGetParsedBackUrl();

  public static native void nativeDeactivatePopup();
  public static native void nativeDeactivateMapSelectionCircle(boolean restoreViewport);

  public static native String nativeGetDataFileExt();

  public static native String[] nativeGetMovableFilesExts();

  public static native String[] nativeGetBookmarksFilesExts();

  public static native String nativeGetBookmarkDir();

  public static native String nativeGetSettingsDir();

  public static native String nativeGetWritableDir();

  public static native void nativeChangeWritableDir(String newPath);

  // Routing.
  public static native boolean nativeIsRoutingActive();

  public static native boolean nativeIsRouteBuilt();

  public static native boolean nativeIsRouteBuilding();

  public static native void nativeCloseRouting();

  public static native void nativeBuildRoute();

  public static native void nativeRemoveRoute();

  public static native void nativeFollowRoute();

  public static native void nativeDisableFollowing();

  @Nullable
  public static native RoutingInfo nativeGetRouteFollowingInfo();

  public static native double nativeGetRoadSpeedLimit(double lat, double lon, double bearingDeg);
  public static native void nativeResetRoadSpeedLimit();

  @Nullable
  /// @param[in] maxDistM Max distance between points in meters.
  public static native JunctionInfo[] nativeGetRouteJunctionPoints(double maxDistM);

  @Nullable
  public static native final int[] nativeGenerateRouteAltitudeChartBits(int width, int height,
                                                                        RouteAltitudeLimits routeAltitudeLimits);

  // When an end user is going to a turn he gets sound turn instructions.
  // If C++ part wants the client to pronounce an instruction nativeGenerateTurnNotifications returns
  // an array of one of more strings. C++ part assumes that all these strings shall be pronounced by the client's TTS.
  // For example if C++ part wants the client to pronounce "Make a right turn." this method returns
  // an array with one string "Make a right turn.". The next call of the method returns nothing.
  // nativeGenerateTurnNotifications shall be called by the client when a new position is available.
  @Nullable
  public static native String[] nativeGenerateNotifications(boolean announceStreets);

  private static native void nativeSetSpeedCamManagerMode(int mode);

  public static native void nativeSetRoutingListener(@NonNull RoutingListener listener);

  public static native void nativeSetRouteProgressListener(@NonNull RoutingProgressListener listener);

  public static native void nativeSetRoutingRecommendationListener(@NonNull RoutingRecommendationListener listener);

  public static native void nativeSetRoutingLoadPointsListener(@NonNull RoutingLoadPointsListener listener);

  public static native void nativeShowCountry(String countryId, boolean zoomToDownloadButton);

  public static void addRoutePoint(RouteMarkData point)
  {
    addRoutePoint(point, true);
  }

  public static void addRoutePoint(RouteMarkData point, boolean reorderIntermediatePoints)
  {
    Framework.nativeAddRoutePoint(point.mTitle, point.mSubtitle, point.mPointType, point.mIntermediateIndex,
                                  point.mIsMyPosition, point.mLat, point.mLon, reorderIntermediatePoints);
  }

  public static native void nativeAddRoutePoint(String title, String subtitle, @NonNull RouteMarkType markType,
                                                int intermediateIndex, boolean isMyPosition, double lat, double lon,
                                                boolean reorderIntermediatePoints);

  public static native void nativeRemoveRoutePoints();

  /**
   * PiMaps (Android Auto): a stop added while navigating; the route is re-planned through it and navigation goes on.
   * The listener gets the result on the UI thread. False when not navigating (nothing done).
   */
  public static native boolean nativeAddStopWhileNavigating(String title, String subtitle, double lat, double lon,
                                                            @NonNull StopRouteListener listener);

  /** PiMaps (Android Auto): result of nativeAddStopWhileNavigating. */
  @Keep
  public interface StopRouteListener
  {
    // Called from native code.
    @Keep
    @SuppressWarnings("unused")
    void onStopRoute(boolean ok);
  }

  public static native void nativeRemoveRoutePoint(@NonNull RouteMarkType markType, int intermediateIndex);

  public static native void nativeRemoveIntermediateRoutePoints();

  public static native boolean nativeCouldAddIntermediatePoint();
  @NonNull
  public static native RouteMarkData[] nativeGetRoutePoints();

  public static native double[] nativeGetIntermediateStopsProgress();

  public static native void nativeMoveRoutePoint(int currentIndex, int targetIndex);

  @Nullable
  public static native RoutePlan nativeGetRoutePlan(String language);

  public static native void nativePreviewTurn(int segmentIndex);

  public static native void nativeClearPreviewedTurn();

  public static native boolean nativeIsPreviewingTurn();

  @NonNull
  public static native TransitRouteInfo nativeGetTransitRouteInfo();
  /**
   * Registers all maps(.mwms). Adds them to the models, generates indexes and does all necessary stuff.
   */
  public static native void nativeReloadWorldMaps();

  /**
   * Determines if currently is day or night at the given location. Used to switch day/night styles.
   * @param utcTimeSeconds Unix time in seconds.
   * @param lat latitude of the current location.
   * @param lon longitude of the current location.
   * @return {@code true} if it is day now or {@code false} otherwise.
   */
  public static native boolean nativeIsDayTime(long utcTimeSeconds, double lat, double lon);

  public static native void nativeGet3dMode(Params3dMode result);

  public static native void nativeSet3dMode(boolean allow3d, boolean allow3dBuildings);

  public static native void nativeSetCarScreenMode(boolean enabled);

  public static native boolean nativeGetAutoZoomEnabled();

  public static native void nativeSetAutoZoomEnabled(boolean enabled);

  public static native void nativeSetTransitSchemeEnabled(boolean enabled);

  public static native void nativeSaveSettingSchemeEnabled(boolean enabled);

  public static native boolean nativeIsTransitSchemeEnabled();

  public static native void nativeSetIsolinesLayerEnabled(boolean enabled);

  public static native boolean nativeIsIsolinesLayerEnabled();

  public static native void nativeSetOutdoorsLayerEnabled(boolean enabled);

  public static native boolean nativeIsOutdoorsLayerEnabled();

  public static native void nativeSwitchToUsingVehicleStyle(boolean enabled);

  public static native boolean nativeIsUsingVehicleStyle();

  @NonNull
  public static native MapObject nativeDeleteBookmarkFromMapObject();

  @NonNull
  public static native String nativeGetPoiContactUrl(int metadataType);

  public static native void nativeZoomToPoint(double lat, double lon, int zoom, boolean animate);

  public static native boolean nativeIsDownloadedMapAtScreenCenter();

  public static native String nativeGetActiveObjectFormattedCuisine();

  public static native ChargeSocketDescriptor[] nativeGetActiveObjectChargeSockets();

  public static native void nativeSetVisibleRect(int left, int top, int right, int bottom);

  // Navigation.
  public static native boolean nativeIsRouteFinished();

  /** PiMaps: {distanceM, delaySec, startFromBeginM} of the next traffic jam on the route, or null. */
  @Nullable
  public static native double[] nativeGetNextTrafficJam(double maxAheadM);
  /** PiMaps: {segment the car is on, then key and length in cm of each slow segment} of the next jam, or null. */
  @Nullable
  public static native long[] nativeGetNextTrafficJamSegments(double maxAheadM);
  /**
   * PiMaps: congested stretches from Google directions. latLons: lat,lon pairs of all spans in order; counts: points
   * per span; groups: traffic SpeedGroup value per span (0 = G0 worst .. 5 = G5, 6 = closed). Empty arrays clear.
   * primary: the spans replace the map (TomTom) traffic where they cover the route; TomTom stays elsewhere.
   */
  public static native void nativeSetExternalTraffic(double[] latLons, int[] counts, int[] groups, boolean primary);

  // PiMaps (alternative routes): see RouteOptions, which reads these.
  public static native void nativeSetAlternativesEnabled(boolean enabled);
  @NonNull
  public static native double[] nativeGetRouteOptions();
  public static native int nativeGetSelectedRouteOption();
  public static native boolean nativeSelectRouteOption(int index);
  /** PiMaps: true while the user drags the route cards; the automatic choice of the fastest waits. */
  public static native void nativeSetRouteOptionsHeld(boolean held);
  @NonNull
  public static native double[] nativeGetRouteOptionPoints(int index);
  public static native void nativeSetRouteOptionTraffic(int index, double[] latLons, int[] counts, int[] groups);
  public static native void nativeSetRouteOptionsListener(@Nullable Runnable listener);
  /** PiMaps: while driving, traffic never changes the route by itself; call this when the driver says yes. */
  public static native void nativeRebuildRouteForTraffic();
  /** PiMaps (A4): looks once for a faster route from here; nothing changes until the driver answers. */
  public static native void nativeCheckFasterRoute();
  /** PiMaps (A4): {id, gain s, queue avoided m} of the pending faster-route question, or null. */
  @Nullable
  public static native double[] nativeGetFasterRouteOffer();
  /** PiMaps (A4): road of the queue the faster route avoids, "" when unknown. */
  @NonNull
  public static native String nativeGetFasterRouteRoad();
  /** PiMaps (A4): yes re-plans for traffic; no (or no answer) is remembered for 10 min. */
  public static native void nativeAnswerFasterRoute(boolean accept);
  /** PiMaps (closures): the driver chose to avoid an uncertain closure; re-plan now (not throttled). */
  public static native void nativeRebuildRouteAvoidingClosure();

  /**
   * PiMaps: incident marks on the map; kinds use pimaps::IncidentKind values; magnitudes are TomTom's
   * magnitudeOfDelay (-1 unknown), for the queues next to serious roadworks.
   */
  public static native void nativeSetIncidents(double[] lats, double[] lons, int[] kinds, int[] magnitudes);

  /** PiMaps: police / speed-camera warnings are forbidden at this position (Switzerland, Germany, ...). */
  public static native boolean nativeIsEnforcementAlertProhibited(double lat, double lon);

  /** PiMaps: metres along the active route to the point, or -1 when it is not within maxOffsetM of the road ahead. */
  public static native double nativeGetDistanceAheadOnRoute(double lat, double lon, double headingDeg,
                                                            double maxOffsetM, double maxAheadM);

  /**
   * PiMaps: an incident line on the road ahead? points: lat, lon, heading (-1 unknown), metres from the start, for
   * each point. Returns {metres along the route to its start or -1, points found on the route}.
   */
  @NonNull
  public static native double[] nativeGetIncidentLineAheadOnRoute(@NonNull double[] points, double maxAheadM);

  /** PiMaps (tunnels): expected speed ahead from traffic in m/s, or -1 when unknown. */
  public static native double nativeGetExpectedSpeedAhead();

  /** PiMaps (tunnels): first real fix after an estimate; keeps it on the route if it is behind the estimate. */
  /**
   * PiMaps (tunnels): first real fix after an estimate of |estimatedM| metres. Returns the metres the position was
   * moved back onto the route, or -1 when the fix is not on it behind the estimate.
   */
  /** PiMaps (tunnels): speed limit of the route at or within maxAheadM of the position, m/s; -1 when unknown. */
  public static native double nativeGetSpeedLimitAhead(double maxAheadM);
  public static native double nativeOnTunnelExit(double lat, double lon, float accuracy, float speed, float bearing,
                                                 double estimatedM);

  /** PiMaps: seconds lost to traffic on the rest of the active route. */
  public static native int nativeGetTrafficDelaySeconds();
  /** PiMaps: metres left along the active route to the destination, -1 without a route. */
  public static native double nativeGetRemainingRouteMeters();
  /**
   * PiMaps (tunnels): {startM, endM, currentM} of the next tunnel on the route within maxAheadM, or of the one the
   * position is in, all from the start of the route; null when there is none.
   */
  @Nullable
  public static native double[] nativeGetTunnelAhead(double maxAheadM);
  /**
   * PiMaps (closures): {distanceM, id} of the next stretch within maxAheadM that TomTom marks closed while Google
   * sees traffic flowing (0 m when already on it); the id stays the same across rebuilds. Null when there is none.
   */
  @Nullable
  public static native long[] nativeGetUncertainClosureAhead(double maxAheadM);
  /**
   * PiMaps (closures): the driver keeps the route through the uncertain closure {@code id} (from
   * {@link #nativeGetUncertainClosureAhead}); it counts as open for the rest of the trip, also when re-planning.
   */
  public static native boolean nativeKeepUncertainClosure(long id);
  /**
   * PiMaps (closures): {distanceM, id} of the next kept closure that now looks real (TomTom closed, Google stopped)
   * and was not asked about again on this trip; null when there is none.
   */
  @Nullable
  public static native long[] nativeGetConfirmedKeptClosureAhead(double maxAheadM);
  /**
   * PiMaps (closures): answer to "the closure seems confirmed". {@code avoid}: closed again (re-plan afterwards);
   * either way never asked again on this trip.
   */
  public static native void nativeAnswerConfirmedKeptClosure(long id, boolean avoid);
  /**
   * PiMaps (closures): true from the first estimated (tunnel) position until the next real fix; closures passed
   * meanwhile are not counted as driven through.
   */
  public static native void nativeSetEstimatedPosition(boolean estimated);
  /** PiMaps: traffic delay up to the next intermediate stop, or to the destination when there is none. */
  public static native int nativeGetTrafficDelaySecondsToNextStop();
  /**
   * PiMaps: the next turns of the active route, nearest first, each as
   * "distanceMetres|carDirectionOrdinal|exitNumber|street" (street may be empty).
   */
  public static native String[] nativeGetUpcomingTurns(int maxCount);

  /**
   * PiMaps (tunnels): {lat, lon, bearing, metres from the route start to the point, to the fix it counts from}
   * |distance| metres ahead of the last location fix on the followed route, or null.
   */
  @Nullable
  public static native double[] nativePredictPositionOnRoute(double distance);

  /** PiMaps (tunnels): metres from the route start to the current position on it, -1 without a route. */
  public static native double nativeGetRoutePositionM();

  public static native void nativeRunFirstLaunchAnimation();

  public static native int nativeOpenRoutePointsTransaction();
  public static native void nativeApplyRoutePointsTransaction(int transactionId);
  public static native void nativeCancelRoutePointsTransaction(int transactionId);
  public static native int nativeInvalidRoutePointsTransactionId();

  public static native boolean nativeHasSavedRoutePoints();
  public static native void nativeLoadRoutePoints();
  public static native void nativeSaveRoutePoints();
  public static native void nativeDeleteSavedRoutePoints();

  public static native void nativeShowFeature(@NonNull FeatureId featureId);

  public static native void nativeMakeCrash();

  public static native void nativeSetPowerManagerFacility(int facilityType, boolean state);
  public static native int nativeGetPowerManagerScheme();
  public static native void nativeSetPowerManagerScheme(int schemeType);

  public static native boolean nativeGetShowBookmarkLabels();
  public static native void nativeSetShowBookmarkLabels(boolean show);

  public static native void nativeSetViewportCenter(double lat, double lon, int zoom);
  public static native void nativeStopLocationFollow();

  public static native void nativeSetSearchViewport(double lat, double lon, int zoom);

  /**
   * In case of the app was dumped by system to the hard drive, Java map object can be
   * restored from parcelable, but c++ framework is created from scratch and internal
   * place page object is not initialized. So, do not restore place page in this case.
   *
   * @return true if c++ framework has initialized internal place page object, otherwise - false.
   */
  public static native boolean nativeHasPlacePageInfo();

  public static native void nativeMemoryWarning();
  public static native void nativeSaveRoute();

  public static native void nativeSetAutoReroute(boolean autoReroute);
  public static native boolean nativeAutoReroute();

  public static native void nativeSetCustomMapDownloadUrl(String url);

  public static void applyCustomMapDownloadUrl(@NonNull Context context, @Nullable String url)
  {
    nativeSetCustomMapDownloadUrl(normalizeServerUrl(url));
    // Reset the legacy downloader too (world/coasts).
    app.organicmaps.sdk.DownloadResourcesLegacyActivity.nativeResetMetaConfig();
  }

  public static String normalizeServerUrl(@Nullable String url)
  {
    String out = url != null ? url.trim() : "";
    if (!out.isEmpty() && !out.endsWith("/"))
      out = out + "/";
    return out;
  }
}
