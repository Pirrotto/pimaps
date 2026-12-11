#pragma once

#include "routing/absent_regions_finder.hpp"
#include "routing/async_router.hpp"
#include "routing/checkpoints.hpp"
#include "routing/pimaps_faster_route.hpp"
#include "routing/position_accumulator.hpp"
#include "routing/route_step.hpp"
#include "routing/router.hpp"
#include "routing/routing_callbacks.hpp"
#include "routing/routing_settings.hpp"
#include "routing/speed_camera_manager.hpp"
#include "routing/turns_notification_manager.hpp"

#include "routing_common/num_mwm_id.hpp"

#include "traffic/speed_groups.hpp"
#include "traffic/traffic_cache.hpp"
#include "traffic/traffic_info.hpp"

#include "indexer/mwm_set.hpp"

#include "geometry/point2d.hpp"
#include "geometry/point_with_altitude.hpp"

#include "base/thread_checker.hpp"

#include <cstdint>
#include <functional>
#include <limits>
#include <map>
#include <array>
#include <chrono>
#include <memory>
#include <optional>
#include <queue>
#include <set>
#include <string>
#include <unordered_map>

namespace location
{
class RouteMatchingInfo;
}

namespace routing
{
class FollowingInfo;

/**
 * @brief This class is responsible for the route built in the program.
 *
 * @note Methods of this class may only be called from the UI thread, unless the method
 * documentation states otherwise.
 */
class RoutingSession
  : public traffic::TrafficObserver
  , public traffic::TrafficCache
{
  friend struct UnitClass_AsyncGuiThreadTestWithRoutingSession_TestFollowRoutePercentTest;

public:
  RoutingSession();

  void Init(PointCheckCallback const & pointCheckCallback);

  void SetRouter(std::unique_ptr<IRouter> && router, std::unique_ptr<AbsentRegionsFinder> && finder);

  /// @param[in] checkpoints in mercator
  /// @param[in] timeoutSec timeout in seconds, if zero then there is no timeout
  void BuildRoute(Checkpoints const & checkpoints, uint32_t timeoutSec);
  void RebuildRoute(m2::PointD const & startPoint, ReadyCallback const & readyCallback,
                    NeedMoreMapsCallback const & needMoreMapsCallback, RemoveRouteCallback const & removeRouteCallback,
                    uint32_t timeoutSec, SessionState routeRebuildingState, bool adjustToPrevRoute);

  /// PiMaps (Android Auto): while following the route, re-plans from the current position through |checkpoints|
  /// (a stop added), without alternatives and forgetting the route option picked before. On failure the old
  /// checkpoints come back and the old route stays (AssignRoute keeps a valid route on errors).
  void RebuildWithCheckpoints(Checkpoints const & checkpoints, ReadyCallback const & readyCallback);

  m2::PointD GetStartPoint() const;
  m2::PointD GetEndPoint() const;

  /**
   * @brief Whether routing is currently active.
   *
   * A route is considered active if a destination has been entered and the route has ben built or
   * is currently being built or rebuilt, even if the user is not currently following it.
   *
   * @return True if active, false if not
   */
  bool IsActive() const;

  /**
   * @brief Whether the route is currently navigable.
   *
   * The route is considered navigable if it has been built and following mode is enabled, and the
   * user either has not yet started following the route, is currently following it or has reached
   * their destination but not yet closed the session. The route is no longer navigable if the user
   * leaves it.
   *
   * @return True if navigable, false if not.
   */
  bool IsNavigable() const;

  /**
   * @brief Whether a built route exists.
   *
   * A route is considered built if it is navigable (see `IsNavigable()`), but retains that state
   * even if the user leaves the route.
   *
   * @return True if built, false if not.
   */
  bool IsBuilt() const;

  /**
   * @brief Whether a route is currently being built or rebuilt.
   *
   * This is the case if a new route is in process of building, rebuilding, or if a route is being
   * rebuilt after the user has left the route.
   *
   * @return True if building or rebuilding, false otherwise.
   */
  bool IsBuilding() const;

  /**
   * @brief Whether the route is currently being built from scratch.
   *
   * This is the case if a new route is currently being built, but not if an already existing route
   * is being rebuilt.
   *
   * @return True if building, false otherwise (also if rebuilding).
   */
  bool IsBuildingOnly() const;

  /**
   * @brief Whether the route is currently being rebuilt.
   *
   * This is the case if an already existing route is being rebuilt, but not if a new route is
   * currently being built.
   *
   * @return True if rebuilding, false otherwise (also if building from scratch).
   */
  bool IsRebuildingOnly() const;

  /**
   * @brief Whether the route is finished.
   *
   * The route is considered finished if the destination point has been reached but the session has
   * not been closed.
   *
   * @return True if finished, false otherwise.
   */
  bool IsFinished() const;

  /**
   * @brief Whether a route has been built while following mode is disabled.
   *
   * @return True if a route has been built and following mode disabled, false otherwise.
   */
  bool IsNoFollowing() const;

  /**
   * @brief Whether the user is currently following a previously built route.
   *
   * This is the case if the route has been built, route following is enabled, the user has started
   * following the route and not left it.
   *
   * @return True if the user is following the route, false otherwise.
   */
  bool IsOnRoute() const;

  /**
   * PiMaps (tunnels): point |distanceM| metres ahead of where the last location fix was matched on the route (not of
   * the current position, which positions extrapolated from the fixes push further on), and the route bearing
   * there (degrees clockwise from north). Used to keep moving along the route without GPS.
   * |pointFromStartM| and |fixFromStartM|, if given, get the metres from the start of the route of the point and
   * of the fix it was counted from.
   * @return false if there is no route being followed.
   */
  bool GetPointAheadOnRoute(double distanceM, m2::PointD & point, double & bearingDeg,
                            double * pointFromStartM = nullptr, double * fixFromStartM = nullptr) const;
  /// PiMaps (tunnels): a location fix with |timestamp| comes (not one extrapolated from it): where it is matched on
  /// the route is remembered for GetPointAheadOnRoute. dev-41: counting from the current position, each tunnel
  /// step added the extrapolation of the step before and the position ran up to twice the estimate ahead.
  void SetLocationFixTimestamp(double timestamp) { m_fixTimestamp = timestamp; }
  /// PiMaps: metres from the start of the route to the current position, -1 without a route.
  double GetCurrentDistanceFromBeginMeters() const;

  /** PiMaps: seconds lost to traffic on the rest of the route (time with traffic minus free-flow time). */
  double GetRemainingTrafficDelaySec() const;
  /// PiMaps: the next turns of the route, for a list of steps (Android Auto "Route" screen).
  struct UpcomingTurn
  {
    double m_distM = 0.0;  // from the current position
    turns::CarDirection m_direction = turns::CarDirection::None;
    uint32_t m_exitNum = 0;
    std::string m_street;
  };
  std::vector<UpcomingTurn> GetUpcomingTurns(size_t maxCount) const;

  /// PiMaps (tunnels): the next tunnel on the route whose entrance is at most |maxAheadM| ahead of the current
  /// position, or the one the current position is in. Distances are from the start of the route, in metres.
  struct TunnelAhead
  {
    double m_startM = 0.0;
    double m_endM = 0.0;
    double m_currentM = 0.0;  // current position, from the start of the route
  };
  std::optional<TunnelAhead> GetTunnelAhead(double maxAheadM) const;

  /// PiMaps: metres left along the route to the destination, or -1 without a route.
  double GetRemainingRouteMeters() const;

  /// PiMaps (closures): the next stretch at most |maxAheadM| ahead (or under the current position) that the map
  /// traffic marks closed while the primary source sees traffic flowing. |m_id| names the stretch across rebuilds.
  struct UncertainClosureAhead
  {
    double m_distanceM = 0.0;  // 0 when already on it
    uint64_t m_id = 0;
  };
  std::optional<UncertainClosureAhead> GetUncertainClosureAhead(double maxAheadM) const;
  /// PiMaps (closures): the driver chose to keep the route through the uncertain closure |id| (as returned by
  /// GetUncertainClosureAhead): its segments count as open for the rest of the trip, also for the router.
  /// False if no such stretch is on the route.
  bool KeepUncertainClosure(uint64_t id);
  /// PiMaps (closures): the first kept closure at most |maxAheadM| ahead that now looks real (TomTom closed and
  /// Google stopped or crawling, G0/G1 — set in ApplyTrafficGroups), unless it was already asked about again.
  /// Same fields as GetUncertainClosureAhead; the id is the one given to KeepUncertainClosure.
  std::optional<UncertainClosureAhead> GetConfirmedKeptClosureAhead(double maxAheadM) const;
  /// PiMaps (closures): answer to the second question on the kept closure |id|. |avoid|: it is closed again for
  /// the route and the routers (the caller re-plans). Either way it is never asked again on this trip.
  void AnswerConfirmedKeptClosure(uint64_t id, bool avoid);
  /// PiMaps (closures): true while positions are estimated without GPS (tunnel), until the next real fix. A closed
  /// segment passed meanwhile is not counted as driven through, not even later.
  void SetEstimatedPosition(bool estimated);

  /// PiMaps: traffic delay only up to the next intermediate stop (the whole rest of the route if there is none).
  double GetTrafficDelayToNextStopSec() const;

  /**
   * PiMaps: next traffic jam ahead (red segments, plus the slow ones joined to them).
   * @return false if there is none. distanceM is from the current position to its start, delaySec the time it
   * costs, startFromBeginM its start measured from the route beginning (stable id for "already announced").
   */
  /// Only jams starting within |maxAheadM| are looked for.
  /// PiMaps: |jamSegments| (optional) gets the slow segments of that jam with their length ahead of the car, and
  /// |current| the segment the car is on, so a jam can be recognised after a re-plan (distances start again).
  bool GetNextTrafficJam(double & distanceM, double & delaySec, double & startFromBeginM, double maxAheadM,
                         std::vector<std::pair<Segment, double>> * jamSegments = nullptr,
                         Segment * current = nullptr,
                         std::vector<std::pair<Segment, double>> * afterSegments = nullptr) const;
  /// PiMaps: |afterSegments| gets the segments of the road after the jam's last slow segment, up to this far, with
  /// how far after the jam's end each starts (a jam announced there is the same queue grown towards the car).
  static double constexpr kJamAfterM = 500.0;
  /// PiMaps: metres from the current position along the route to |pt| (mercator), or -1 when |pt| is not
  /// within |maxOffsetM| of the route polyline in the next |maxAheadM|. |headingDeg| >= 0: direction the point
  /// applies to; stretches of route going the other way (opposite carriageway) are ignored.
  /// |maxHeadingDiffDeg|: how far the route may turn from |headingDeg| there.
  double GetDistanceAheadOnRoute(m2::PointD const & pt, double maxOffsetM, double headingDeg, double maxAheadM,
                                 double maxHeadingDiffDeg = 90.0) const;

  /// PiMaps: a point of an incident line (TomTom draws it along the road it applies to).
  struct IncidentLinePoint
  {
    m2::PointD m_pt;          // mercator
    double m_headingDeg = -1;  // direction of the line there, -1 if unknown
    double m_inM = 0.0;        // metres from the line's start
  };
  /// PiMaps: is an incident line on the road ahead? A closure on the next exit of a roundabout starts a few metres
  /// from the route but leaves it at once: the line is on the route only if at least kIncidentLineMinPoints of its
  /// points are within kIncidentLineOffsetM of the route ahead, going the same way (kIncidentLineMaxTurnDeg), one
  /// of them at least kIncidentLineInM from its start. Returns metres along the route to its start, or -1;
  /// |matched| gets how many points were on the route.
  static double constexpr kIncidentLineOffsetM = 15.0;
  static double constexpr kIncidentLineMaxTurnDeg = 45.0;
  static double constexpr kIncidentLineInM = 30.0;
  static size_t constexpr kIncidentLineMinPoints = 2;
  double GetIncidentLineAheadOnRoute(std::vector<IncidentLinePoint> const & points, double maxAheadM,
                                     size_t & matched) const;

  /// PiMaps (tunnels): expected speed on the next few hundred metres from traffic, or -1 when unknown.
  double GetExpectedSpeedAheadMps() const;
  /// PiMaps (tunnels): speed limit (OSM maxspeed) of the route where the position is, or of the first stretch within
  /// |maxAheadM| that has one; -1 when unknown.
  double GetSpeedLimitAheadMps(double maxAheadM) const;
  /// PiMaps (tunnels): first real fix after a tunnel; if it is behind the estimated position, move back onto the
  /// route instead of counting it as leaving the route. Call before OnLocationPositionChanged(). It may lie as far
  /// back as max(2500 m, |estimatedM| + 300 m), |estimatedM| being the distance the estimate went since the last
  /// real fix. Returns the metres moved back, or -1 if the fix is not on the route behind the position.
  /// The next kTunnelExitGraceFixes fixes off the route do not count towards a rebuild: the first fixes after a
  /// tunnel are often tens of metres off.
  double OnTunnelExit(location::GpsInfo const & info, double estimatedM = 0.0);
  /// PiMaps (tunnels): a rewind further back than the estimate plus this is checked with the nearest route point,
  /// looked for from this much before the estimate began to this much past the current position, at most this far
  /// from the fix (or its accuracy).
  static double constexpr kTunnelExitMaxExtraBackM = 150.0;
  static double constexpr kTunnelExitRematchBeforeM = 300.0;
  static double constexpr kTunnelExitRematchAfterM = 500.0;
  static double constexpr kTunnelExitRematchM = 50.0;

  /// PiMaps: fresh traffic is written onto the current route's segments without rebuilding it, so the
  /// route line colours follow the live flow. |fn| is called (gui thread) when the colours changed.
  void SetNumMwmIds(std::shared_ptr<NumMwmIds> numMwmIds) { m_numMwmIds = std::move(numMwmIds); }
  void SetRouteTrafficChangedListener(std::function<void()> const & fn) { m_routeTrafficChangedFn = fn; }

  /// PiMaps: traffic from an outside source (Google directions), as lines on the map: its whole route as free flow
  /// (G5) plus the congested stretches. Route segments that run along one of them, in the same direction, take its
  /// speed group: as the primary source it replaces the map traffic where it covers the route (the map traffic
  /// stays where it does not), otherwise the worse of the two wins. Kept across rebuilds; empty clears. Gui thread.
  struct ExternalTrafficSpan
  {
    std::vector<m2::PointD> m_points;  // mercator, in driving direction
    traffic::SpeedGroup m_group = traffic::SpeedGroup::Unknown;
  };
  void SetExternalTraffic(std::vector<ExternalTrafficSpan> && spans, bool primary = false);

  /// PiMaps (alternative routes): after the best route of a new trip (A) is delivered, up to two other routes are
  /// looked for with the same router (penalty method), one try after the other, while the route is only
  /// previewed. The tries: around A's queues, the whole of what was found (harder each time), one half of A.
  /// Kept when they share less than 75% of their length with each route already kept (90% with 2 km apart, any
  /// share with 300 m apart and 1 min faster), take at most 30% longer than A and have no closure. Starting, a new
  /// destination or Reset() drop them. Off: nothing changes and nothing extra is computed. Car only (the caller
  /// decides). Gui thread.
  struct RouteOption
  {
    enum Label : uint8_t
    {
      kFastest = 1,
      kLessTraffic = 2,
      kShortest = 4,
    };

    std::shared_ptr<Route> m_route;
    double m_timeSec = 0.0;
    double m_lengthM = 0.0;
    /// Extra time for traffic on the whole route, counted like GetRemainingTrafficDelaySec().
    double m_trafficDelaySec = 0.0;
    bool m_toll = false;
    bool m_motorway = false;
    bool m_ferry = false;
    uint8_t m_labels = 0;
    /// The map traffic (TomTom) each segment was built with, and Google's spans for this route.
    std::vector<traffic::SpeedGroup> m_baseGroups;
    std::vector<ExternalTrafficSpan> m_spans;
    /// The map traffic the router had when it built the route (its segment times include it).
    std::vector<traffic::SpeedGroup> m_builtGroups;
  };
  void SetAlternativesEnabled(bool enabled) { m_alternativesEnabled = enabled; }
  std::vector<RouteOption> const & GetRouteOptions() const { return m_routeOptions; }
  size_t GetSelectedRouteOption() const { return m_selectedRouteOption; }
  /// The previewed route becomes option |index|, without recalculating. False if not in preview or unknown.
  /// |byUser|: a tap on a card, a line or a car row; from then on this preview keeps the user's choice.
  bool SelectRouteOption(size_t index, bool byUser = true);
  /// PiMaps: while the user drags the phone's cards, the automatic choice of the fastest waits for the end of
  /// the gesture, so the selection does not change under the finger.
  void SetRouteOptionsHeld(bool held);
  /// Google's traffic for option |index| (one request per alternative, in preview): colours and delay.
  void SetRouteOptionTraffic(size_t index, std::vector<ExternalTrafficSpan> && spans);
  /// Called (gui thread) when options are added, re-labelled, selected, recoloured or dropped.
  void SetRouteOptionsChangedListener(std::function<void()> const & fn) { m_routeOptionsChangedFn = fn; }
  /// Drops the alternatives, keeps the selected route (starting navigation).
  void DropRouteOptions();

  /// PiMaps (A4): while following, looks once for a route from here with the traffic known now; nothing changes.
  /// When it is worth a question (FasterRouteDecider), GetFasterRouteOffer() returns it until answered. The app
  /// calls this every 2 min; nothing within 1.5 km of the destination. Gui thread.
  void CheckFasterRoute();
  struct FasterRouteOffer
  {
    uint64_t m_id = 0;
    double m_gainSec = 0.0;
    /// The longest queue of the current route that the faster one avoids: its length and road (ref, else name).
    double m_jamLengthM = 0.0;
    std::string m_road;
  };
  std::optional<FasterRouteOffer> const & GetFasterRouteOffer() const { return m_fasterOffer; }
  /// The driver's answer: yes plans again for traffic; no (or no answer) is remembered for 10 min.
  void AnswerFasterRoute(bool accept);
  /// PiMaps (A2): before the alternatives are looked for, the app may fetch traffic around A first (TomTom tiles of
  /// the corridor). It gets A's line and calls |start| (gui thread) when that is done, or after its own time limit.
  /// Unset: the alternatives start at once.
  using RouteOptionsGateFn = std::function<void(std::vector<m2::PointD> && polyline, std::function<void()> && start)>;
  void SetRouteOptionsGate(RouteOptionsGateFn const & fn) { m_routeOptionsGate = fn; }

  /// PiMaps: while driving on the route, a traffic update does not change the route by itself; the app asks the
  /// driver and calls RebuildRouteForTraffic() on a yes. Off-route and before departure it still re-plans freely.
  /// |throttled|: not more often than every 2 minutes (taps on the traffic question); a closure answer is not.
  void RebuildRouteForTraffic(bool throttled = true);

  bool IsFollowing() const;
  void Reset();

  void SetState(SessionState state);

  /**
   * @brief Whether altitude information along the route is available.
   *
   * @return True if altitude information along `m_route` is available, false otherwise.
   */
  bool HasRouteAltitude() const;
  bool IsRouteId(uint64_t routeId) const;
  bool IsRouteValid() const;

  /// \brief copies distance from route beginning to ends of route segments in meters and
  /// route altitude information to |routeSegDistanceM| and |routeAltitudes|.
  /// \returns true if there is valid route information. If the route is not valid returns false.
  bool GetRouteAltitudesAndDistancesM(std::vector<double> & routeSegDistanceM,
                                      geometry::Altitudes & routeAltitudesM) const;

  /// \brief returns points of route junctions.
  /// \returns true if there is valid route information. If the route is not valid returns false.
  bool GetRouteJunctionPoints(std::vector<geometry::PointWithAltitude> & routeJunctionPoints) const;

  SessionState OnLocationPositionChanged(location::GpsInfo const & info);
  void GetRouteFollowingInfo(FollowingInfo & info) const;
  double GetDistanceToNextTurn() const;
  double GetCurrentSpeedLimit() const;

  bool MatchLocationToRoute(location::GpsInfo & location, location::RouteMatchingInfo & routeMatchingInfo);
  void MatchLocationToRoadGraph(location::GpsInfo & location);
  // Get traffic speed for the current route position.
  // Returns SpeedGroup::Unknown if any trouble happens: position doesn't match with route or something else.
  traffic::SpeedGroup MatchTraffic(location::RouteMatchingInfo const & routeMatchingInfo) const;

  void SetUserCurrentPosition(m2::PointD const & position);

  void PushPositionAccumulator(m2::PointD const & position);
  void ClearPositionAccumulator();

  void ActivateAdditionalFeatures() {}

  /// Disable following mode on GPS updates. Following mode is disabled only for the current route.
  /// If a route is rebuilt you must call DisableFollowMode again.
  /// Returns true if following was disabled, false if a route is not ready for the following yet.
  bool DisableFollowMode();

  /// Now indicates only that user pushed start button. Route follows by default.
  /// Returns true if following was enabled, false if a route is not ready for the following yet.
  bool EnableFollowMode();

  void SetRoutingSettings(RoutingSettings const & routingSettings);
  void SetRoutingCallbacks(ReadyCallback const & buildReadyCallback, ReadyCallback const & rebuildReadyCallback,
                           NeedMoreMapsCallback const & needMoreMapsCallback,
                           RemoveRouteCallback const & removeRouteCallback);
  void SetProgressCallback(ProgressCallback const & progressCallback);
  void SetCheckpointCallback(CheckpointCallback const & checkpointCallback);
  /// \brief Sets a callback which is called every time when RoutingSession::m_state is changed.
  void SetChangeSessionStateCallback(ChangeSessionStateCallback const & changeSessionStateCallback);
  void SetOnNewTurnCallback(OnNewTurn const & onNewTurn);

  // Whether to recalculate the route when the user strays
  void SetAutoReroute(bool autoReroute);
  bool AutoReroute();

  void SetSpeedCamShowCallback(SpeedCameraShowCallback && callback);
  void SetSpeedCamClearCallback(SpeedCameraClearCallback && callback);

  // Sound notifications for turn instructions.
  void GenerateNotifications(std::vector<std::string> & notifications, bool announceStreets);
  void EnableTurnNotifications(bool enable);
  void SetTurnNotificationsUnits(measurement_utils::Units const units);
  void SetTurnNotificationsLocale(std::string const & locale);
  bool AreTurnNotificationsEnabled() const;
  std::string GetTurnNotificationsLocale() const;
  void SetLocaleWithJsonForTesting(std::string const & json, std::string const & locale);

  void EmitCloseRoutingEvent() const;

  void RouteCall(RouteCallback const & callback) const;

  // RoutingObserver overrides:
  void OnTrafficInfoClear() override;
  /// \note. This method may be called from any thread because it touches class data on gui thread.
  void OnTrafficInfoAdded(traffic::TrafficInfo && info) override;
  /// \note. This method may be called from any thread because it touches class data on gui thread.
  void OnTrafficInfoRemoved(MwmSet::MwmId const & mwmId) override;

  // TrafficCache overrides:
  /// \note. This method may be called from any thread because it touches only data
  /// protected by mutex in TrafficCache class.
  void CopyTraffic(traffic::AllMwmTrafficInfo & trafficColoring) const override;

  void AssignRouteForTesting(std::shared_ptr<Route> route, RouterResultCode e) { AssignRoute(route, e); }

  bool IsSpeedCamLimitExceeded() const { return m_speedCameraManager.IsSpeedLimitExceeded(); }
  SpeedCameraManager & GetSpeedCamManager() { return m_speedCameraManager; }
  SpeedCameraManager const & GetSpeedCamManager() const { return m_speedCameraManager; }

  /// Returns the current route plan, if available
  std::optional<routing::RoutePlan> GetRoutePlan(std::string const & locale) const;

  std::shared_ptr<Route> GetRouteForTests() const { return m_route; }
  void SetGuidesForTests(GuidesTracks guides) { m_router->SetGuidesTracks(std::move(guides)); }

  double GetCompletionPercent() const;
  std::vector<double> GetIntermediateStopsProgress() const;

  /**
   * @brief Retrieves the MWMs needed to build the route.
   *
   * Waits for the `RegionsRouter` thread to finish and returns the list of MWM names from it.
   *
   * @return the list of MWM names.
   */
  AbsentRegionsFinder::RegionsSetT GetAllRegions();

private:
  struct DoReadyCallback
  {
    RoutingSession & m_rs;
    ReadyCallback m_callback;

    DoReadyCallback(RoutingSession & rs, ReadyCallback const & cb) : m_rs(rs), m_callback(cb) {}

    void operator()(std::shared_ptr<Route> const & route, RouterResultCode e);
  };

  void AssignRoute(std::shared_ptr<Route> const & route, RouterResultCode e);
  /// RemoveRoute() removes m_route and resets route attributes (m_lastDistance, m_moveAwayCounter).
  void RemoveRoute();
  void RebuildRouteOnTrafficUpdate();

  void PassCheckpoints();

private:
  std::unique_ptr<AsyncRouter> m_router;
  std::shared_ptr<Route> m_route;
  /** PiMaps: last rebuild caused by a traffic update while driving (throttled). */
  std::chrono::steady_clock::time_point m_lastTrafficRebuild;
  void DoTrafficRebuild(m2::PointD const & startPoint);
  std::shared_ptr<NumMwmIds> m_numMwmIds;
  std::vector<double> m_freeFlowTimeSec;  // per route segment, see UpdateFreeFlowTimes()
  void UpdateFreeFlowTimes();
  size_t FirstSegmentAhead(double passedM) const;
  /// Delay on the segments ahead with index below |endSegmentIdx| (exclusive).
  double TrafficDelayUntilSegment(size_t endSegmentIdx) const;
  std::function<void()> m_routeTrafficChangedFn;

  /// PiMaps (alternative routes).
  bool m_alternativesEnabled = false;
  bool m_wantRouteOptions = false;
  uint64_t m_routeOptionsGeneration = 0;
  std::vector<RouteOption> m_routeOptions;
  /// Every route found for this trip, kept or not: the next alternative avoids them all.
  std::vector<std::shared_ptr<Route>> m_penaltyRoutes;
  /// Index of the next kind of try (kAlternativeTries in the .cpp).
  size_t m_alternativeTry = 0;
  size_t m_selectedRouteOption = 0;
  std::function<void()> m_routeOptionsChangedFn;
  std::vector<ExternalTrafficSpan> m_externalSpans;
  bool m_externalPrimary = false;
  /// Per route segment: speed group from the map traffic, and from |m_externalSpans|.
  std::vector<traffic::SpeedGroup> m_baseGroups;
  std::vector<traffic::SpeedGroup> m_externalGroups;
  /// Maps |m_externalSpans| on the route (MatchExternalGroups) and hands the result to the routers.
  void UpdateExternalGroups();
  void MatchExternalGroups();
  /// PiMaps (alternative routes).
  void StartRouteOptions();
  void RequestAlternative();
  void OnAlternativeReady(uint64_t generation, std::shared_ptr<Route> route, RouterResultCode code);
  bool AcceptAlternative(Route const & route) const;
  RouteOption MakeRouteOption(std::shared_ptr<Route> route, std::vector<traffic::SpeedGroup> baseGroups) const;
  void UpdateRouteOption(RouteOption & option) const;
  void LabelRouteOptions();
  /// PiMaps: the fastest option becomes the selected one, unless the user picked one or holds the cards.
  void AutoSelectFastest();
  /// |retried|: already started again once because the route changed while the corridor was fetched.
  void StartRouteOptionsAfterGate(bool retried = false);
  void OnFasterCandidate(uint64_t token, std::shared_ptr<Route> route, RouterResultCode code);
  void ForgetFasterRoute();
  bool FullTraffic(m2::PointD const & from, RouteSegment const & seg) const;
  FasterRouteDecider m_fasterDecider;
  std::optional<FasterRouteOffer> m_fasterOffer;
  FasterRouteDecider::Candidate m_fasterCandidate;
  uint64_t m_fasterOfferId = 0;
  uint64_t m_fasterCheckToken = 0;
  bool m_fasterCheckRunning = false;
  /// PiMaps: accuracy of the last fix (m), and the coarse fixes not counted towards leaving the route.
  double m_lastFixAccuracyM = 0.0;
  uint32_t m_coarseFixesIgnored = 0;
  std::chrono::steady_clock::time_point m_coarseFixesLoggedAt;
  // PiMaps (A6): last "persistent queues" line of the route (chains, near incidents, on route; 100 m units).
  std::array<long, 3> m_lastPersistentRouteLog{-1, -1, -1};
  void LogPersistentOnRoute();
  std::chrono::steady_clock::time_point m_fasterCheckStartedAt;
  /// Traffic of |numId| changed while the options are shown: their map traffic, times and labels follow it.
  void RefreshRouteOptionsTraffic(NumMwmId numId, traffic::TrafficInfo::Coloring const & coloring);
  RouteOptionsGateFn m_routeOptionsGate;
  uint64_t m_routeOptionsGateToken = 0;
  bool m_userPickedRouteOption = false;
  bool m_routeOptionsHeld = false;
  /// The route is shown but not driven yet. In preview the state can already be OnRoute (a position on the route
  /// moves the iterator and sets it), so the state alone does not tell.
  bool IsRoutePreview() const;
  void NotifyRouteOptions() const;
  void ClearRouteOptions();
  /// Puts |route| in place as the previewed route (what AssignRoute() does with a new route).
  void SetPreviewRoute(std::shared_ptr<Route> const & route, std::vector<traffic::SpeedGroup> const & baseGroups);
  void PublishExternalGroups() const;
  /// PiMaps (Google traffic memory): what Google said about each road segment in any of its answers (the route,
  /// the alternatives, the rechecks), kept 10 minutes (kExternalMemory). kUnknown means "Google: not slow"
  /// and is kept too, so an older slow answer for the same segment does not come back. Every routing call uses
  /// the slow ones, not only the segments of the current route.
  struct LearnedGroup
  {
    traffic::SpeedGroup m_group = traffic::SpeedGroup::Unknown;
    std::chrono::steady_clock::time_point m_at;
  };
  std::unordered_map<Segment, LearnedGroup> m_learnedExternal;
  void LearnExternal(Route const & route, std::vector<traffic::SpeedGroup> const & groups);
  /// Writes the combined group (and the uncertain-closure flag) on every segment; true if anything changed.
  bool ApplyTrafficGroups();
  /// PiMaps (closures): closed segments the driver went through on this trip; they count as open until a new trip.
  std::set<Segment> m_drivenClosures;
  /// First route segment not yet checked by MarkDrivenClosures().
  size_t m_closureScanIdx = 0;
  /// Adds the closed segments passed since the last call to |m_drivenClosures|; true if one was added.
  bool MarkDrivenClosures();
  /// PiMaps (closures): uncertain closures the driver chose to keep on the route; handled like |m_drivenClosures|.
  std::set<Segment> m_keptClosures;
  /// Kept stretches by id (the segments added to |m_keptClosures|), to find and release them later.
  std::map<uint64_t, std::vector<Segment>> m_keptStretches;
  /// Kept stretches that looked real after being kept (TomTom closed, Google G0/G1); never cleared on the trip.
  std::set<uint64_t> m_confirmedKept;
  /// Kept stretches already asked about again; not asked a second time on the trip.
  std::set<uint64_t> m_reaskedClosures;
  bool m_estimatedPosition = false;
  // PiMaps (tunnels): see SetLocationFixTimestamp; the route the fix was matched on, and where the estimate began.
  double m_fixTimestamp = -1.0;
  FollowedPolyline::Iter m_fixIter;
  Route const * m_fixRoute = nullptr;
  double m_estimateStartM = -1.0;
  bool GetFixIter(FollowedPolyline::Iter & iter) const;
  /// PiMaps (tunnels): the last fix belongs to the route it was matched on; a new or removed route forgets it (a
  /// new Route can get the address of the old one, and the old polyline index would be used on the new route).
  void ForgetFixOnRoute();
  /// After the estimate, the first real positions may still come from before the fix (extrapolation queue):
  /// closures are not marked until this time either.
  std::chrono::steady_clock::time_point m_closureMarkResumeTime;
  bool IsIgnoredClosure(Segment const & segment) const;
  /// Hands |m_drivenClosures| and |m_keptClosures| to the routers (TrafficStash::SetIgnoredClosures).
  void PublishIgnoredClosures() const;
  bool RecolorRoute(MwmSet::MwmId const & mwmId, traffic::TrafficInfo::Coloring const & coloring);
  SessionState m_state;
  bool m_isFollowing;
  Checkpoints m_checkpoints;

  EdgeProj m_proj;
  bool m_projectedToRoadGraph = false;

  /// Current position metrics to check for RouteNeedRebuild state.
  double m_lastDistance = 0.0;
  int m_moveAwayCounter = 0;
  int m_moveAwayCounterSinceLastAnnounce = 0;
  // PiMaps (tunnels): fixes after a tunnel exit that may be off the route without counting as leaving it.
  uint32_t m_tunnelExitGraceFixes = 0;
  m2::PointD m_lastGoodPosition;
  bool m_autoReroute = true;

  m2::PointD m_userCurrentPosition;
  bool m_userCurrentPositionValid = false;

  // Sound turn notification parameters.
  turns::sound::NotificationManager m_turnNotificationsMgr;

  SpeedCameraManager m_speedCameraManager;
  RoutingSettings m_routingSettings;

  PositionAccumulator m_positionAccumulator;

  ReadyCallback m_buildReadyCallback;
  ReadyCallback m_rebuildReadyCallback;
  NeedMoreMapsCallback m_needMoreMapsCallback;
  RemoveRouteCallback m_removeRouteCallback;
  ProgressCallback m_progressCallback;
  CheckpointCallback m_checkpointCallback;
  ChangeSessionStateCallback m_changeSessionStateCallback;
  OnNewTurn m_onNewTurn;

  // Statistics parameters
  // Passed distance on route including reroutes
  double m_passedDistanceOnRouteMeters = 0.0;
  // Rerouting count
  int m_routingRebuildCount = -1;         // -1 for the first rebuild called in BuildRoute().
  int m_routingRebuildAnnounceCount = 0;  // track TTS announcement state (ignore the first build)
  mutable double m_lastCompletionPercent = 0.0;

  DECLARE_THREAD_CHECKER(m_threadChecker);
};

void FormatDistance(double dist, std::string & value, std::string & suffix);

std::string DebugPrint(SessionState state);
/// PiMaps: speed group of each segment of |route| from the outside traffic lines |spans| (Unknown where none runs
/// along it in the same direction).
std::vector<traffic::SpeedGroup> MatchSpansToRoute(Route const & route,
                                                   std::vector<RoutingSession::ExternalTrafficSpan> const & spans);
}  // namespace routing
