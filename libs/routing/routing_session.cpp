#include "routing/routing_session.hpp"

#include "routing/base/followed_polyline.hpp"
#include "routing/following_info.hpp"
#include "routing/route.hpp"
#include "routing/router_delegate.hpp"
#include "routing/traffic_stash.hpp"
#include "routing/turns.hpp"
#include "routing/vehicle_mask.hpp"

#include "routing_common/maxspeed_conversion.hpp"

#include "platform/distance.hpp"
#include "platform/location.hpp"
#include "platform/measurement_utils.hpp"
#include "platform/platform.hpp"

#include "geometry/angles.hpp"
#include "geometry/mercator.hpp"
#include "geometry/rect2d.hpp"

#include <unordered_map>
#include <unordered_set>

#include "base/assert.hpp"
#include "base/logging.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <cmath>
#include <iterator>

#include <utility>

namespace
{
// PiMaps (closures): stable id of an uncertain-closure stretch, from its first segment.
uint64_t ClosureId(routing::Segment const & seg)
{
  return (static_cast<uint64_t>(seg.GetMwmId()) << 48) ^ (static_cast<uint64_t>(seg.GetFeatureId()) << 16) ^
         (static_cast<uint64_t>(seg.GetSegmentIdx() & 0x7FFF) << 1) ^ (seg.IsForward() ? 1 : 0);
}

int constexpr kOnRouteMissedCount = 10;
// PiMaps (tunnels): fixes after a tunnel exit that may be off the route (GPS still settling).
uint32_t constexpr kTunnelExitGraceFixes = 5;
// PiMaps (Google traffic memory): how long an answer of Google counts for the routers.
auto constexpr kExternalMemory = std::chrono::minutes(10);
int constexpr kAnnounceRouteMissedCount = 20;

double constexpr kShowLanesMinDistInMeters = 500.0;

// @TODO The distance may depend on the current speed.
double constexpr kShowPedestrianTurnInMeters = 20.0;

double constexpr kRunawayDistanceSensitivityMeters = 0.01;

double constexpr kCompletionPercentAccuracy = 5;

double constexpr kMinimumETASec = 60.0;
}  // namespace

namespace routing
{
using namespace location;
using namespace traffic;

void FormatDistance(double dist, std::string & value, std::string & suffix)
{
  platform::Distance d = platform::Distance::CreateFormatted(dist);
  value = d.GetDistanceString();
  suffix = d.GetUnitsString();
}

RoutingSession::RoutingSession()
  : m_router(nullptr)
  , m_route(std::make_shared<Route>(std::string{} /* router */, 0 /* route id */))
  , m_state(SessionState::NoValidRoute)
  , m_isFollowing(false)
  , m_speedCameraManager(m_turnNotificationsMgr)
  , m_routingSettings(GetRoutingSettings(VehicleType::Car))
  , m_passedDistanceOnRouteMeters(0.0)
  , m_lastCompletionPercent(0.0)
{
  // To call |m_changeSessionStateCallback| on |m_state| initialization.
  SetState(SessionState::NoValidRoute);
  m_speedCameraManager.SetRoute(m_route);
}

void RoutingSession::Init(PointCheckCallback const & pointCheckCallback)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  CHECK(!m_router, ());
  m_router = std::make_unique<AsyncRouter>(pointCheckCallback);
}

void RoutingSession::BuildRoute(Checkpoints const & checkpoints, uint32_t timeoutSec)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  CHECK(m_router, ());
  m_checkpoints = checkpoints;
  m_router->ClearState();
  // PiMaps (closures): a new trip trusts the closures again.
  m_drivenClosures.clear();
  m_keptClosures.clear();
  m_keptStretches.clear();
  m_confirmedKept.clear();
  m_reaskedClosures.clear();
  TrafficStash::SetIgnoredClosures({});
  // PiMaps (Google traffic): a new trip starts from the map traffic until Google answers for it.
  m_externalSpans.clear();
  m_externalPrimary = false;
  // What Google said in the last minutes (an earlier try for the same trip, say) still counts.
  UpdateExternalGroups();
  // PiMaps (alternative routes): a new trip looks for its own alternatives once its best route is there.
  ClearRouteOptions();
  m_wantRouteOptions = m_alternativesEnabled;
  // PiMaps (A4): a new trip forgets the faster routes declined on the last one.
  m_fasterDecider.Reset();
  ForgetFasterRoute();

  m_isFollowing = false;
  m_routingRebuildCount = -1;  // -1 for the first rebuild.
  m_routingRebuildAnnounceCount = 0;

  RebuildRoute(checkpoints.GetStart(), m_buildReadyCallback, m_needMoreMapsCallback, m_removeRouteCallback, timeoutSec,
               SessionState::RouteBuilding, false /* adjust */);
}

void RoutingSession::RebuildRoute(m2::PointD const & startPoint, ReadyCallback const & readyCallback,
                                  NeedMoreMapsCallback const & needMoreMapsCallback,
                                  RemoveRouteCallback const & removeRouteCallback, uint32_t timeoutSec,
                                  SessionState routeRebuildingState, bool adjustToPrevRoute)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  CHECK(m_router, ());
  SetState(routeRebuildingState);

  ++m_routingRebuildCount;
  auto const & direction =
      m_routingSettings.m_useDirectionForRouteBuilding ? m_positionAccumulator.GetDirection() : m2::PointD::Zero();

  Checkpoints checkpoints(m_checkpoints);
  checkpoints.SetPointFrom(startPoint);
  // Use old-style callback construction, because lambda constructs buggy function on Android
  // (callback param isn't captured by value).
  m_router->CalculateRoute(checkpoints, direction, adjustToPrevRoute, DoReadyCallback(*this, readyCallback),
                           needMoreMapsCallback, removeRouteCallback, m_progressCallback, timeoutSec);
}

void RoutingSession::RebuildWithCheckpoints(Checkpoints const & checkpoints, ReadyCallback const & readyCallback)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  CHECK(m_router, ());
  Checkpoints const previous = m_checkpoints;
  m_checkpoints = checkpoints;
  // The route picked among the options before must not come back: the trip is a new one through the stop.
  ClearRouteOptions();
  m_wantRouteOptions = false;
  m_fasterDecider.Reset();
  ForgetFasterRoute();
  m_router->ClearState();
  RebuildRoute(m_lastGoodPosition, [this, previous, readyCallback](Route const & route, RouterResultCode e)
  {
    if (e != RouterResultCode::NoError)
      m_checkpoints = previous;
    if (readyCallback)
      readyCallback(route, e);
  }, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */, RouterDelegate::kNoTimeout,
               SessionState::RouteRebuilding, false /* adjustToPrevRoute */);
}

m2::PointD RoutingSession::GetStartPoint() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return m_checkpoints.GetStart();
}

m2::PointD RoutingSession::GetEndPoint() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return m_checkpoints.GetFinish();
}

void RoutingSession::DoReadyCallback::operator()(std::shared_ptr<Route> const & route, RouterResultCode e)
{
  ASSERT(m_rs.m_route, ());
  m_rs.AssignRoute(route, e);
  m_callback(*m_rs.m_route, e);
  // PiMaps (alternative routes): the best route is on screen; now look for the others.
  if (m_rs.m_wantRouteOptions)
  {
    m_rs.m_wantRouteOptions = false;
    // Warnings (e.g. a road with a toll the driver did not avoid) do not block the route: alternatives too.
    bool const usable = e == RouterResultCode::NoError || e == RouterResultCode::HasWarnings;
    if (usable && m_rs.m_route->IsValid() && m_rs.IsRoutePreview())
      m_rs.StartRouteOptionsAfterGate();
    else
      LOG(LINFO, ("PiMaps: no alternatives for this route, code", e, "state", m_rs.m_state, "following",
                  m_rs.m_isFollowing));
  }
}

void RoutingSession::RemoveRoute()
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());

  m_lastDistance = 0.0;
  m_moveAwayCounter = 0;
  m_moveAwayCounterSinceLastAnnounce = 0;
  m_turnNotificationsMgr.Reset();

  m_route = std::make_shared<Route>(std::string{} /* router */, 0 /* route id */);
  ForgetFixOnRoute();
  m_freeFlowTimeSec.clear();
  m_baseGroups.clear();
  m_externalGroups.clear();
  m_speedCameraManager.Reset();
  m_speedCameraManager.SetRoute(m_route);
}

void RoutingSession::RebuildRouteOnTrafficUpdate()
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  m2::PointD startPoint;

  // PiMaps: traffic updates now arrive at any time (also right after arrival or while the route is
  // being reset). Rebuilding needs a router and at least one checkpoint still ahead, otherwise
  // Checkpoints::GetPointFrom() aborts with CHECK(!IsFinished()).
  if (!m_router || m_checkpoints.GetPoints().size() < 2 || m_checkpoints.IsFinished())
    return;

  // PiMaps (alternative routes): while the driver compares routes, the list does not change under the finger.
  if ((m_wantRouteOptions || !m_routeOptions.empty()) && !m_isFollowing)
    return;

  {
    startPoint = m_lastGoodPosition;

    switch (m_state)
    {
    case SessionState::NoValidRoute:
    case SessionState::RouteFinished: return;

    case SessionState::RouteNotStarted:
      startPoint = m_checkpoints.GetPointFrom();
      break;
    case SessionState::RouteBuilding:
    case SessionState::RouteNoFollowing:
    case SessionState::RouteRebuilding: startPoint = m_checkpoints.GetPointFrom(); break;

    // PiMaps: while driving the route never changes by itself for traffic: the driver confirms first
    // (RebuildRouteForTraffic), so a new way is never a surprise.
    case SessionState::OnRoute: return;
    case SessionState::OffRoute:
    case SessionState::RouteNeedsRebuild: break;
    }
  }

  DoTrafficRebuild(startPoint);
}

void RoutingSession::RebuildRouteForTraffic(bool throttled)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_router || m_checkpoints.GetPoints().size() < 2 || m_checkpoints.IsFinished())
    return;
  if (m_state != SessionState::OnRoute && m_state != SessionState::OffRoute)
    return;
  // Not more often than every 2 minutes, whatever the taps.
  auto const now = std::chrono::steady_clock::now();
  if (throttled && now - m_lastTrafficRebuild < std::chrono::minutes(2))
    return;
  m_lastTrafficRebuild = now;
  DoTrafficRebuild(m_lastGoodPosition);
}

void RoutingSession::DoTrafficRebuild(m2::PointD const & startPoint)
{
  // Cancel current route building.
  m_router->ClearState();
  RebuildRoute(startPoint, m_rebuildReadyCallback, nullptr /* needMoreMapsCallback */,
               nullptr /* removeRouteCallback */, RouterDelegate::kNoTimeout, SessionState::RouteRebuilding,
               false /* adjustToPrevRoute */);
}

bool RoutingSession::IsActive() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return (m_state != SessionState::NoValidRoute);
}

bool RoutingSession::IsNavigable() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return (m_state == SessionState::RouteNotStarted || m_state == SessionState::OnRoute ||
          m_state == SessionState::RouteFinished || m_state == SessionState::OffRoute);
}

bool RoutingSession::IsBuilt() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return (IsNavigable() || m_state == SessionState::RouteNeedsRebuild);
}

bool RoutingSession::IsBuilding() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return (m_state == SessionState::RouteBuilding || m_state == SessionState::RouteRebuilding);
}

bool RoutingSession::IsBuildingOnly() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return m_state == SessionState::RouteBuilding;
}

bool RoutingSession::IsRebuildingOnly() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return m_state == SessionState::RouteRebuilding;
}

bool RoutingSession::IsFinished() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return m_state == SessionState::RouteFinished;
}

bool RoutingSession::IsNoFollowing() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return m_state == SessionState::RouteNoFollowing;
}

bool RoutingSession::IsOnRoute() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return (m_state == SessionState::OnRoute);
}

bool RoutingSession::GetFixIter(FollowedPolyline::Iter & iter) const
{
  if (!m_route || !m_route->IsValid())
    return false;
  auto const current = m_route->GetFollowedPolyline().GetCurrentIter();
  // The fix on this route, not ahead of the current position (a rewind at a tunnel exit moves that back).
  if (m_fixRoute == m_route.get() && m_fixIter.IsValid() && current.IsValid() && m_fixIter.m_ind <= current.m_ind &&
      m_fixIter.m_ind + 1 < m_route->GetFollowedPolyline().GetPolyline().GetSize())
  {
    iter = m_fixIter;
    return true;
  }
  iter = current;
  return iter.IsValid();
}

void RoutingSession::ForgetFixOnRoute()
{
  m_fixIter = {};
  m_fixRoute = nullptr;
  m_estimateStartM = -1.0;
}

double RoutingSession::GetCurrentDistanceFromBeginMeters() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_route || !m_route->IsValid())
    return -1.0;
  return m_route->GetCurrentDistanceFromBeginMeters();
}

bool RoutingSession::GetPointAheadOnRoute(double distanceM, m2::PointD & point, double & bearingDeg,
                                          double * pointFromStartM, double * fixFromStartM) const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_route || !m_route->IsValid() || m_state != SessionState::OnRoute)
    return false;

  auto const & followed = m_route->GetFollowedPolyline();
  if (!followed.IsValid())
    return false;
  FollowedPolyline::Iter iter;
  if (!GetFixIter(iter))
    return false;
  double const fixM = followed.GetDistanceFromStartMeters(iter);
  if (fixFromStartM)
    *fixFromStartM = fixM;
  if (pointFromStartM)
    *pointFromStartM = std::min(fixM + std::max(0.0, distanceM), followed.GetTotalDistanceMeters());

  auto const & line = followed.GetPolyline();
  auto const bearingOf = [](m2::PointD const & from, m2::PointD const & to)
  {
    // Mercator is conformal: the screen angle equals the true bearing.
    double deg = math::RadToDeg(std::atan2(to.x - from.x, to.y - from.y));
    if (deg < 0.0)
      deg += 360.0;
    return deg;
  };

  m2::PointD prev = iter.m_pt;
  double remaining = std::max(0.0, distanceM);
  bearingDeg = 0.0;
  for (size_t i = iter.m_ind + 1; i < line.GetSize(); ++i)
  {
    m2::PointD const & next = line.GetPoint(i);
    double const seg = mercator::DistanceOnEarth(prev, next);
    if (seg > 0.0)
      bearingDeg = bearingOf(prev, next);
    if (seg >= remaining && seg > 0.0)
    {
      point = prev + (next - prev) * (remaining / seg);
      return true;
    }
    remaining -= seg;
    prev = next;
  }
  point = prev;  // Reached the end of the route.
  return true;
}

namespace
{
// Speed ratio (real / free flow) the edge estimator uses for a group: time = freeFlowTime / ratio.
double SpeedRatio(traffic::SpeedGroup g)
{
  if (g == traffic::SpeedGroup::TempBlock)
    return 1e-4;  // CalcTrafficFactor(): 1e4
  return 0.01 * traffic::kSpeedGroupThresholdPercentage[static_cast<size_t>(g)];
}

double SegmentLengthM(std::vector<RouteSegment> const & segs, size_t i)
{
  return segs[i].GetDistFromBeginningMeters() - (i > 0 ? segs[i - 1].GetDistFromBeginningMeters() : 0.0);
}

// PiMaps (A3): the router counts traffic in the time only within kTrafficFullEtaMinutes of the start of its request
// (straight line at 60 km/h); the session uses the same rule, so delays and free-flow times match the route's times.
bool WithinFullTraffic(m2::PointD const & from, m2::PointD const & point)
{
  return mercator::DistanceOnEarth(from, point) / 1000.0 * kTrafficMinutesPerKm <= kTrafficFullEtaMinutes;
}

// Slowdowns that are also drawn on the route line.
bool IsDrawnSlowdown(traffic::SpeedGroup g)
{
  return g == traffic::SpeedGroup::G0 || g == traffic::SpeedGroup::G1 || g == traffic::SpeedGroup::G2 ||
         g == traffic::SpeedGroup::G3;
}

double BearingDeg(m2::PointD const & from, m2::PointD const & to)
{
  // Mercator is conformal: the screen angle equals the true bearing.
  double deg = math::RadToDeg(std::atan2(to.x - from.x, to.y - from.y));
  return deg < 0.0 ? deg + 360.0 : deg;
}
}  // namespace

void RoutingSession::UpdateFreeFlowTimes()
{
  // PiMaps: free-flow time of each segment, from the time and traffic group it was built with. Delays computed
  // from it stay right after RecolorRoute() changes the groups (segment times only change on a rebuild).
  m_freeFlowTimeSec.clear();
  if (!m_route || !m_route->IsValid())
    return;
  auto const & segs = m_route->GetRouteSegments();
  m_freeFlowTimeSec.reserve(segs.size());
  double prevTime = 0.0;
  m2::PointD const start = m_route->GetPoly().Front();
  for (auto const & s : segs)
  {
    double const segTime = std::max(0.0, s.GetTimeFromBeginningSec() - prevTime);
    prevTime = s.GetTimeFromBeginningSec();
    // PiMaps (A3): beyond the full-traffic distance the router's time has no traffic in it.
    bool const withTraffic = FullTraffic(start, s);
    m_freeFlowTimeSec.push_back(withTraffic ? segTime * SpeedRatio(s.GetTraffic()) : segTime);
  }
}

size_t RoutingSession::FirstSegmentAhead(double passedM) const
{
  auto const & segs = m_route->GetRouteSegments();
  auto const it = std::upper_bound(segs.begin(), segs.end(), passedM, [](double d, RouteSegment const & s)
  { return d < s.GetDistFromBeginningMeters(); });
  return static_cast<size_t>(std::distance(segs.begin(), it));
}

double RoutingSession::GetRemainingTrafficDelaySec() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return TrafficDelayUntilSegment(std::numeric_limits<size_t>::max());
}

std::optional<RoutingSession::TunnelAhead> RoutingSession::GetTunnelAhead(double maxAheadM) const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_route || !m_route->IsValid())
    return {};
  auto const & segs = m_route->GetRouteSegments();
  double const passedM = m_route->GetCurrentDistanceFromBeginMeters();
  for (size_t i = FirstSegmentAhead(passedM); i < segs.size(); ++i)
  {
    double const segStart = i == 0 ? 0.0 : segs[i - 1].GetDistFromBeginningMeters();
    if (segStart > passedM + maxAheadM)
      break;
    if (!segs[i].IsTunnel())
      continue;
    size_t j = i;
    while (j + 1 < segs.size() && segs[j + 1].IsTunnel())
      ++j;
    TunnelAhead t;
    t.m_startM = segStart;
    t.m_endM = segs[j].GetDistFromBeginningMeters();
    t.m_currentM = passedM;
    return t;
  }
  return {};
}

double RoutingSession::GetRemainingRouteMeters() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_route || !m_route->IsValid())
    return -1.0;
  return m_route->GetCurrentDistanceToEndMeters();
}

std::optional<RoutingSession::UncertainClosureAhead> RoutingSession::GetUncertainClosureAhead(double maxAheadM) const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_route || !m_route->IsValid())
    return {};
  auto const & segs = m_route->GetRouteSegments();
  double const passedM = m_route->GetCurrentDistanceFromBeginMeters();
  for (size_t i = FirstSegmentAhead(passedM); i < segs.size(); ++i)
  {
    double const segStart = i == 0 ? 0.0 : segs[i - 1].GetDistFromBeginningMeters();
    if (segStart > passedM + maxAheadM)
      break;
    if (!segs[i].IsUncertainClosure())
      continue;
    // The id comes from the first segment of the stretch, so the same closure keeps it after a rebuild.
    size_t first = i;
    while (first > 0 && segs[first - 1].IsUncertainClosure())
      --first;
    UncertainClosureAhead c;
    c.m_distanceM = std::max(0.0, segStart - passedM);
    c.m_id = ClosureId(segs[first].GetSegment());
    return c;
  }
  return {};
}

bool RoutingSession::KeepUncertainClosure(uint64_t id)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_route || !m_route->IsValid())
    return false;
  auto const & segs = m_route->GetRouteSegments();
  for (size_t first = 0; first < segs.size(); ++first)
  {
    // Same stretches and ids as GetUncertainClosureAhead: consecutive uncertain segments, named by the first.
    if (!segs[first].IsUncertainClosure() || (first > 0 && segs[first - 1].IsUncertainClosure()))
      continue;
    if (ClosureId(segs[first].GetSegment()) != id)
      continue;
    auto & stretch = m_keptStretches[id];
    for (size_t i = first; i < segs.size() && segs[i].IsUncertainClosure(); ++i)
    {
      m_keptClosures.insert(segs[i].GetSegment());
      stretch.push_back(segs[i].GetSegment());
    }
    LOG(LINFO, ("PiMaps: uncertain closure kept on the route for this trip:", segs[first].GetSegment()));
    PublishIgnoredClosures();
    if (ApplyTrafficGroups() && m_routeTrafficChangedFn)
      m_routeTrafficChangedFn();
    return true;
  }
  return false;
}

std::optional<RoutingSession::UncertainClosureAhead> RoutingSession::GetConfirmedKeptClosureAhead(
    double maxAheadM) const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (m_confirmedKept.empty() || !m_route || !m_route->IsValid())
    return {};
  auto const & segs = m_route->GetRouteSegments();
  double const passedM = m_route->GetCurrentDistanceFromBeginMeters();
  for (size_t i = FirstSegmentAhead(passedM); i < segs.size(); ++i)
  {
    double const segStart = i == 0 ? 0.0 : segs[i - 1].GetDistFromBeginningMeters();
    if (segStart > passedM + maxAheadM)
      break;
    Segment const & seg = segs[i].GetSegment();
    if (m_keptClosures.count(seg) == 0)
      continue;
    for (uint64_t const id : m_confirmedKept)
    {
      if (m_reaskedClosures.count(id) != 0)
        continue;
      auto const it = m_keptStretches.find(id);
      if (it == m_keptStretches.cend() || std::find(it->second.cbegin(), it->second.cend(), seg) == it->second.cend())
        continue;
      UncertainClosureAhead c;
      c.m_distanceM = std::max(0.0, segStart - passedM);
      c.m_id = id;
      return c;
    }
  }
  return {};
}

void RoutingSession::AnswerConfirmedKeptClosure(uint64_t id, bool avoid)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  m_reaskedClosures.insert(id);
  if (!avoid)
    return;
  auto const it = m_keptStretches.find(id);
  if (it == m_keptStretches.cend())
    return;
  // Released only where no other kept stretch holds the same segment.
  std::vector<Segment> const released = it->second;
  m_keptStretches.erase(it);
  for (Segment const & seg : released)
  {
    bool const stillKept = std::any_of(m_keptStretches.cbegin(), m_keptStretches.cend(), [&seg](auto const & kv)
    { return std::find(kv.second.cbegin(), kv.second.cend(), seg) != kv.second.cend(); });
    if (!stillKept)
      m_keptClosures.erase(seg);
  }
  LOG(LINFO, ("PiMaps: kept closure looks real, closed again for this trip:", id));
  PublishIgnoredClosures();
  if (ApplyTrafficGroups() && m_routeTrafficChangedFn)
    m_routeTrafficChangedFn();
}

void RoutingSession::SetEstimatedPosition(bool estimated)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_estimatedPosition && estimated)
  {
    // PiMaps (tunnels): the estimate counts from the last fix, for the re-match at the exit.
    FollowedPolyline::Iter iter;
    m_estimateStartM = GetFixIter(iter) ? m_route->GetFollowedPolyline().GetDistanceFromStartMeters(iter) : -1.0;
  }
  if (m_estimatedPosition && !estimated)
    m_closureMarkResumeTime = std::chrono::steady_clock::now() + std::chrono::milliseconds(1500);
  m_estimatedPosition = estimated;
}

bool RoutingSession::IsIgnoredClosure(Segment const & segment) const
{
  return m_drivenClosures.count(segment) != 0 || m_keptClosures.count(segment) != 0;
}

void RoutingSession::PublishIgnoredClosures() const
{
  std::vector<Segment> ignored(m_drivenClosures.begin(), m_drivenClosures.end());
  ignored.insert(ignored.end(), m_keptClosures.begin(), m_keptClosures.end());
  TrafficStash::SetIgnoredClosures(ignored);
}

bool RoutingSession::MarkDrivenClosures()
{
  if (!m_route || !m_route->IsValid())
    return false;
  auto const & segs = m_route->GetRouteSegments();
  if (m_baseGroups.size() != segs.size())
    return false;
  bool const hasExternal = m_externalGroups.size() == segs.size();
  size_t const firstAhead = FirstSegmentAhead(m_route->GetCurrentDistanceFromBeginMeters());
  if (m_estimatedPosition || std::chrono::steady_clock::now() < m_closureMarkResumeTime)
  {
    // Passed without GPS (tunnel estimate): skip these segments for good, mark nothing.
    m_closureScanIdx = std::max(m_closureScanIdx, std::min(firstAhead, segs.size()));
    return false;
  }
  bool added = false;
  for (; m_closureScanIdx < firstAhead && m_closureScanIdx < segs.size(); ++m_closureScanIdx)
  {
    size_t const i = m_closureScanIdx;
    Segment const & seg = segs[i].GetSegment();
    if (!seg.IsRealSegment())
      continue;
    bool const closed = m_baseGroups[i] == SpeedGroup::TempBlock ||
                        (hasExternal && m_externalGroups[i] == SpeedGroup::TempBlock) ||
                        segs[i].IsUncertainClosure();
    if (closed && m_drivenClosures.insert(seg).second)
    {
      LOG(LINFO, ("PiMaps: closure driven through, ignored for this trip:", seg));
      added = true;
    }
  }
  if (added)
    PublishIgnoredClosures();
  return added;
}

std::vector<RoutingSession::UpcomingTurn> RoutingSession::GetUpcomingTurns(size_t maxCount) const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  std::vector<UpcomingTurn> out;
  if (!m_route || !m_route->IsValid())
    return out;
  auto const & segs = m_route->GetRouteSegments();
  double const passedM = m_route->GetCurrentDistanceFromBeginMeters();
  for (size_t i = FirstSegmentAhead(passedM); i < segs.size() && out.size() < maxCount; ++i)
  {
    auto const & turn = segs[i].GetTurn();
    using turns::CarDirection;
    // Only real manoeuvres: "keep going" and "stay on the roundabout" are not steps a driver looks for.
    if (turn.m_turn == CarDirection::None || turn.m_turn == CarDirection::GoStraight ||
        turn.m_turn == CarDirection::StayOnRoundAbout || turn.m_turn == CarDirection::StartAtEndOfStreet)
      continue;
    UpcomingTurn t;
    t.m_distM = std::max(0.0, segs[i].GetDistFromBeginningMeters() - passedM);
    t.m_direction = turn.m_turn;
    t.m_exitNum = turn.m_exitNum;
    RouteSegment::RoadNameInfo name;
    m_route->GetClosestStreetNameAfterIdx(turn.m_index, name);
    if (!name.m_name.empty())
      t.m_street = name.m_name;
    else if (!name.m_ref.empty())
      t.m_street = name.m_ref;
    else if (!name.m_destination.empty())
      t.m_street = name.m_destination;
    out.push_back(std::move(t));
  }
  return out;
}

double RoutingSession::GetTrafficDelayToNextStopSec() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_route || !m_route->IsValid())
    return 0.0;
  size_t const subroute = m_route->GetCurrentSubrouteIdx();
  if (subroute >= m_route->GetSubrouteCount())
    return 0.0;
  return TrafficDelayUntilSegment(m_route->GetSubrouteAttrs(subroute).GetEndSegmentIdx());
}

double RoutingSession::TrafficDelayUntilSegment(size_t endSegmentIdx) const
{
  if (!m_route || !m_route->IsValid())
    return 0.0;
  auto const & segs = m_route->GetRouteSegments();
  if (m_freeFlowTimeSec.size() != segs.size())
    return 0.0;

  double const passedM = m_route->GetCurrentDistanceFromBeginMeters();
  double delay = 0.0;
  size_t const end = std::min(endSegmentIdx, segs.size());
  m2::PointD const here = m_route->GetFollowedPolyline().GetCurrentIter().m_pt;
  for (size_t i = FirstSegmentAhead(passedM); i < end; ++i)
  {
    auto const group = segs[i].GetTraffic();
    // Only the slowdowns drawn on the route line (G0..G3), so a red ETA always has a coloured stretch behind it.
    if (!IsDrawnSlowdown(group))
      continue;
    // PiMaps (A3): only queues within the full-traffic distance from here; a queue beyond counts again as the car
    // gets closer.
    if (!FullTraffic(here, segs[i]))
      continue;
    double const freeFlow = m_freeFlowTimeSec[i];
    double segDelay = freeFlow / SpeedRatio(group) - freeFlow;
    // Only the part of the current segment that is still ahead.
    double const segEnd = segs[i].GetDistFromBeginningMeters();
    double const segStart = i > 0 ? segs[i - 1].GetDistFromBeginningMeters() : 0.0;
    double const segLen = segEnd - segStart;
    if (segLen > 0.0 && passedM > segStart)
      segDelay *= (segEnd - passedM) / segLen;
    delay += segDelay;
  }
  return delay;
}

double RoutingSession::GetSpeedLimitAheadMps(double maxAheadM) const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_route || !m_route->IsValid())
    return -1.0;
  auto const & segs = m_route->GetRouteSegments();
  double const passedM = m_route->GetCurrentDistanceFromBeginMeters();
  for (size_t i = FirstSegmentAhead(passedM); i < segs.size(); ++i)
  {
    double const segStart = i > 0 ? segs[i - 1].GetDistFromBeginningMeters() : 0.0;
    if (segStart > passedM + maxAheadM)
      break;
    auto const & limit = segs[i].GetSpeedLimit();
    if (limit.IsValid() && limit.IsNumeric())
      return measurement_utils::KmphToMps(static_cast<double>(limit.GetSpeedKmPH()));
  }
  return -1.0;
}

double RoutingSession::GetExpectedSpeedAheadMps() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_route || !m_route->IsValid())
    return -1.0;
  auto const & segs = m_route->GetRouteSegments();
  if (m_freeFlowTimeSec.size() != segs.size())
    return -1.0;
  // Average over the next ~300 m: traffic speed = free-flow speed x current ratio.
  double constexpr kWindowM = 300.0;
  double const passedM = m_route->GetCurrentDistanceFromBeginMeters();
  double len = 0.0, time = 0.0;
  bool known = false;
  for (size_t i = FirstSegmentAhead(passedM); i < segs.size() && len < kWindowM; ++i)
  {
    double const segStart = i > 0 ? segs[i - 1].GetDistFromBeginningMeters() : 0.0;
    double const segLen = segs[i].GetDistFromBeginningMeters() - segStart;
    auto const group = segs[i].GetTraffic();
    known |= group != traffic::SpeedGroup::Unknown;
    len += segLen;
    time += m_freeFlowTimeSec[i] / SpeedRatio(group);
  }
  if (!known || time <= 0.0)
    return -1.0;
  return len / time;
}

double RoutingSession::OnTunnelExit(location::GpsInfo const & info, double estimatedM)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_route || !m_route->IsValid())
    return -1.0;
  m_tunnelExitGraceFixes = kTunnelExitGraceFixes;
  // An estimate stopped at its limit (exit + 200 m) can be well ahead of a slower car: look back that far too.
  // The nearest match behind is taken, and none when a match ahead is nearer (the car outran the estimate).
  double const maxBackM = std::max(2500.0, estimatedM + 300.0);
  double const before = m_route->GetCurrentDistanceFromBeginMeters();
  bool const rewound = m_route->RewindIterator(info, maxBackM);
  double back = std::max(0.0, before - m_route->GetCurrentDistanceFromBeginMeters());
  // A failed rewind, or one much further back than the estimate went (dev-41: 894 m after 325 m estimated), is
  // checked again: the route point nearest to the fix between a little before the estimate began and a little
  // past the current position. The car is put there, without a re-plan, if it is close enough.
  if (!rewound || back > estimatedM + kTunnelExitMaxExtraBackM)
  {
    double const startM = m_estimateStartM >= 0.0 ? m_estimateStartM : std::max(0.0, before - estimatedM);
    double const maxDistM = std::max(kTunnelExitRematchM, info.m_horizontalAccuracy);
    if (m_route->MatchIteratorNearest(info, std::max(0.0, startM - kTunnelExitRematchBeforeM),
                                      before + kTunnelExitRematchAfterM, maxDistM))
    {
      double const at = m_route->GetCurrentDistanceFromBeginMeters();
      LOG(LINFO, ("Tunnel exit: re-matched at", std::lround(at), "m (estimate start", std::lround(startM),
                  "m, iterator", std::lround(before), "m)"));
      back = std::max(0.0, before - at);
    }
    else if (!rewound)
    {
      LOG(LINFO, ("PiMaps: tunnel exit, fix not behind the estimate (looked back", maxBackM, "m)"));
      return -1.0;
    }
  }
  // The fix is on the route: not a move away.
  m_moveAwayCounter = 0;
  m_moveAwayCounterSinceLastAnnounce = 0;
  m_lastDistance = 0.0;
  LOG(LINFO, ("PiMaps: tunnel exit, moved back", back, "m"));
  return back;
}

double RoutingSession::GetDistanceAheadOnRoute(m2::PointD const & pt, double maxOffsetM, double headingDeg,
                                               double maxAheadM, double maxHeadingDiffDeg) const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_route || !m_route->IsValid())
    return -1.0;
  auto const & segs = m_route->GetRouteSegments();
  if (segs.empty())
    return -1.0;
  double const passedM = m_route->GetCurrentDistanceFromBeginMeters();
  double best = -1.0;
  double bestOffset = maxOffsetM;
  // Distance to the route polyline (segment by segment), not to its nodes: motorway nodes can be far apart.
  for (size_t i = FirstSegmentAhead(passedM); i < segs.size(); ++i)
  {
    double const segStartDist = i > 0 ? segs[i - 1].GetDistFromBeginningMeters() : 0.0;
    if (segStartDist - passedM > maxAheadM)
      break;
    m2::PointD const b = segs[i].GetJunction().GetPoint();
    m2::PointD const a = i > 0 ? segs[i - 1].GetJunction().GetPoint() : b;
    double const segLen = segs[i].GetDistFromBeginningMeters() - segStartDist;
    m2::PointD const ab = b - a;
    double const len2 = ab.SquaredLength();
    double t = len2 > 0.0 ? std::clamp(m2::DotProduct(pt - a, ab) / len2, 0.0, 1.0) : 0.0;
    double const offset = mercator::DistanceOnEarth(pt, a + ab * t);
    if (offset > bestOffset)
      continue;
    // An incident for the opposite carriageway must not trigger a warning.
    if (headingDeg >= 0.0 && len2 > 0.0)
    {
      double diff = std::fabs(BearingDeg(a, b) - headingDeg);
      if (diff > 180.0)
        diff = 360.0 - diff;
      if (diff > maxHeadingDiffDeg)
        continue;
    }
    double const along = segStartDist + t * segLen - passedM;
    if (along < 0.0 || along > maxAheadM)
      continue;
    bestOffset = offset;
    best = along;
  }
  return best;
}

double RoutingSession::GetIncidentLineAheadOnRoute(std::vector<IncidentLinePoint> const & points,
                                                   double maxAheadM, size_t & matched) const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  matched = 0;
  bool inside = false;
  double start = -1.0;
  for (auto const & p : points)
  {
    double const along = GetDistanceAheadOnRoute(p.m_pt, kIncidentLineOffsetM, p.m_headingDeg,
                                                 maxAheadM + p.m_inM, kIncidentLineMaxTurnDeg);
    if (along < 0.0)
      continue;
    ++matched;
    inside |= p.m_inM >= kIncidentLineInM;
    // Where the line starts along the route, from the first point found on it.
    if (start < 0.0)
      start = std::max(0.0, along - p.m_inM);
  }
  if (matched < kIncidentLineMinPoints || !inside || start > maxAheadM)
    return -1.0;
  return start;
}

bool RoutingSession::GetNextTrafficJam(double & distanceM, double & delaySec, double & startFromBeginM,
                                       double maxAheadM, std::vector<std::pair<Segment, double>> * jamSegments,
                                       Segment * current, std::vector<std::pair<Segment, double>> * afterSegments) const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_route || !m_route->IsValid())
    return false;
  auto const & segs = m_route->GetRouteSegments();
  if (m_freeFlowTimeSec.size() != segs.size())
    return false;

  using traffic::SpeedGroup;
  auto const isJam = [](SpeedGroup g) { return g == SpeedGroup::G0 || g == SpeedGroup::G1 || g == SpeedGroup::G2; };
  auto const isSlow = [&isJam](SpeedGroup g) { return isJam(g) || g == SpeedGroup::G3; };
  // A jam ends after this much free-flowing road.
  double constexpr kJamGapM = 300.0;
  // Longest jam worth measuring: past this the delay is announced as it is.
  double constexpr kMaxJamLengthM = 20000.0;

  double const passedM = m_route->GetCurrentDistanceFromBeginMeters();
  bool inJam = false;
  double jamStart = 0.0;
  double lastSlowEnd = 0.0;
  double delay = 0.0;
  size_t lastSlowIdx = 0;
  if (jamSegments)
    jamSegments->clear();
  if (afterSegments)
    afterSegments->clear();
  size_t const firstAhead = FirstSegmentAhead(passedM);
  if (current && firstAhead < segs.size())
    *current = segs[firstAhead].GetSegment();
  for (size_t i = firstAhead; i < segs.size(); ++i)
  {
    double const segStart = i > 0 ? segs[i - 1].GetDistFromBeginningMeters() : 0.0;
    double const segEnd = segs[i].GetDistFromBeginningMeters();
    if (!inJam && segStart - passedM > maxAheadM)
      break;
    if (inJam && segStart - jamStart > kMaxJamLengthM)
      break;

    auto const g = segs[i].GetTraffic();
    if (!inJam)
    {
      if (!isJam(g))
        continue;
      inJam = true;
      jamStart = std::max(segStart, passedM);
    }
    else if (!isSlow(g))
    {
      if (segStart - lastSlowEnd > kJamGapM)
        break;
      continue;
    }

    if (isSlow(g))
    {
      double const freeFlow = m_freeFlowTimeSec[i];
      delay += freeFlow / SpeedRatio(g) - freeFlow;
      lastSlowEnd = segEnd;
      lastSlowIdx = i;
      if (jamSegments && segs[i].GetSegment().IsRealSegment())
        jamSegments->emplace_back(segs[i].GetSegment(), std::max(0.0, segEnd - std::max(segStart, passedM)));
    }
  }

  if (!inJam)
    return false;
  if (afterSegments)
  {
    for (size_t i = lastSlowIdx + 1; i < segs.size(); ++i)
    {
      double const gap = segs[i - 1].GetDistFromBeginningMeters() - lastSlowEnd;
      if (gap > kJamAfterM)
        break;
      if (segs[i].GetSegment().IsRealSegment())
        afterSegments->emplace_back(segs[i].GetSegment(), std::max(0.0, gap));
    }
  }
  distanceM = jamStart - passedM;
  delaySec = delay;
  startFromBeginM = jamStart;
  return true;
}

bool RoutingSession::IsFollowing() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return m_isFollowing;
}

void RoutingSession::Reset()
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  ASSERT(m_router != nullptr, ());

  RemoveRoute();
  ForgetFixOnRoute();
  SetState(SessionState::NoValidRoute);
  m_router->ClearState();
  ClearRouteOptions();
  m_wantRouteOptions = false;
  // PiMaps (Google traffic): the trip is over, the routers forget Google's groups.
  TrafficStash::SetExternalGroups({}, false /* primary */);

  m_passedDistanceOnRouteMeters = 0.0;
  m_isFollowing = false;
  m_lastCompletionPercent = 0;

  // reset announcement counters
  m_routingRebuildCount = -1;
  m_routingRebuildAnnounceCount = 0;
}

void RoutingSession::SetState(SessionState state)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (m_changeSessionStateCallback && m_state != state)
    m_changeSessionStateCallback(m_state, state);

  m_state = state;
}

SessionState RoutingSession::OnLocationPositionChanged(GpsInfo const & info)
{
  m_lastFixAccuracyM = info.m_horizontalAccuracy;  // PiMaps
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  ASSERT_NOT_EQUAL(m_state, SessionState::NoValidRoute, ());
  ASSERT(m_router, ());

  if (m_state == SessionState::RouteFinished || m_state == SessionState::RouteBuilding ||
      m_state == SessionState::RouteNoFollowing || m_state == SessionState::NoValidRoute)
  {
    return m_state;
  }

  CHECK(m_route, (m_state));
  // Note. The route may not be valid here. It happens in case when while the first route
  // build is cancelled because of traffic jam were downloaded. After that route rebuilding
  // happens. While the rebuilding may be called OnLocationPositionChanged(...)
  if (!m_route->IsValid())
    return m_state;

  m_turnNotificationsMgr.SetSpeedMetersPerSecond(info.m_speed);

  auto const formerIter = m_route->GetCurrentIteratorTurn();
  if (m_route->MoveIterator(info))
  {
    // PiMaps (tunnels): a fix itself, not a position extrapolated from it.
    if (info.m_timestamp == m_fixTimestamp)
    {
      m_fixIter = m_route->GetFollowedPolyline().GetCurrentIter();
      m_fixRoute = m_route.get();
    }
    m_tunnelExitGraceFixes = 0;
    m_moveAwayCounter = 0;
    m_moveAwayCounterSinceLastAnnounce = 0;
    m_lastDistance = 0.0;

    PassCheckpoints();

    if (m_checkpoints.IsFinished())
    {
      m_passedDistanceOnRouteMeters += m_route->GetTotalDistanceMeters();
      SetState(SessionState::RouteFinished);
    }
    else
    {
      SetState(SessionState::OnRoute);
      m_speedCameraManager.OnLocationPositionChanged(info);
      // PiMaps (closures): a closed segment the driver just went through is not closed after all.
      if (MarkDrivenClosures() && ApplyTrafficGroups() && m_routeTrafficChangedFn)
        m_routeTrafficChangedFn();
    }

    if (m_userCurrentPositionValid)
      m_lastGoodPosition = m_userCurrentPosition;

    auto const curIter = m_route->GetCurrentIteratorTurn();
    // If we are moving to the next segment after passing the turn
    // it means the turn is changed. So the |m_onNewTurn| should be called.
    if (formerIter && curIter && IsNormalTurn(*formerIter) && formerIter->m_index < curIter->m_index && m_onNewTurn)
      m_onNewTurn();

    return m_state;
  }

  // PiMaps (tunnels): right after a tunnel exit, a fix off the route is more likely GPS still settling.
  if (m_tunnelExitGraceFixes > 0)
  {
    --m_tunnelExitGraceFixes;
    LOG(LINFO, ("PiMaps: tunnel exit, fix off the route ignored,", m_tunnelExitGraceFixes, "left"));
    return m_state;
  }

  // PiMaps: a coarse fix (in a tunnel queue, 400-500 m phone fixes) says nothing about leaving the route.
  // Only while following the route: before the start, the upstream rule is kept.
  double const maxAccuracy = m_routingSettings.m_maxAccuracyForMoveAwayM;
  if (m_state == SessionState::OnRoute && maxAccuracy > 0.0 && info.m_horizontalAccuracy > maxAccuracy)
  {
    ++m_coarseFixesIgnored;
    auto const now = std::chrono::steady_clock::now();
    if (now - m_coarseFixesLoggedAt >= std::chrono::minutes(1))
    {
      LOG(LINFO, ("PiMaps: coarse fixes not counted as leaving the route:", m_coarseFixesIgnored));
      m_coarseFixesLoggedAt = now;
      m_coarseFixesIgnored = 0;
    }
    return m_state;
  }

  if (m_state != SessionState::RouteNeedsRebuild && m_state != SessionState::RouteRebuilding)
  {
    // Distance from the last known projection on route
    // (check if we are moving far from the last known projection).
    auto const & lastGoodPoint = m_route->GetFollowedPolyline().GetCurrentIter().m_pt;
    double const dist =
        mercator::DistanceOnEarth(lastGoodPoint, mercator::FromLatLon(info.m_latitude, info.m_longitude));
    if (AlmostEqualAbs(dist, m_lastDistance, kRunawayDistanceSensitivityMeters))
      return m_state;

    if (!info.HasSpeed() || info.m_speed < m_routingSettings.m_minSpeedForRouteRebuildMpS)
    {
      m_moveAwayCounter += 1;
      m_moveAwayCounterSinceLastAnnounce += 1;
    }
    else
    {
      m_moveAwayCounter += 2;
      m_moveAwayCounterSinceLastAnnounce += 2;
    }

    m_lastDistance = dist;

    if (m_moveAwayCounter > kOnRouteMissedCount)
    {
      // PiMaps: why a rebuild starts, for the logs.
      LOG(LINFO, ("PiMaps: off the route,", static_cast<int>(dist), "m from the last point on it, counter",
                  m_moveAwayCounter));
      if (m_autoReroute)
      {
        m_passedDistanceOnRouteMeters += m_route->GetCurrentDistanceFromBeginMeters();
        SetState(SessionState::RouteNeedsRebuild);
      }
      else
        SetState(SessionState::OffRoute);
    }
  }

  return m_state;
}

double RoutingSession::GetDistanceToNextTurn() const
{
  if (!m_route->IsValid())
    return -1;

  double distanceToTurnMeters = 0.;
  turns::TurnItem turn;
  m_route->GetNearestTurn(distanceToTurnMeters, turn);
  return distanceToTurnMeters;
}

double RoutingSession::GetCurrentSpeedLimit() const
{
  if (!m_route->IsValid())
    return -1;

  SpeedInUnits speedLimit;
  m_route->GetCurrentSpeedLimit(speedLimit);
  if (speedLimit.IsNumeric())
    return measurement_utils::KmphToMps(speedLimit.GetSpeedKmPH());
  else if (speedLimit.GetSpeed() == kNoneMaxSpeed)
    return 0;
  else
    return -1.0;
}

void RoutingSession::GetRouteFollowingInfo(FollowingInfo & info) const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());

  ASSERT(m_route, ());

  if (!m_route->IsValid())
  {
    // Nothing should be displayed on the screen about turns if these lines are executed.
    info = FollowingInfo();
    info.m_routingSessionState = m_state;
    info.m_indexOfNextStop = -1;  // Invalid next stop index.
    return;
  }

  if (!IsNavigable())
  {
    info = FollowingInfo();
    info.m_distToTarget = platform::Distance::CreateFormatted(m_route->GetTotalDistanceMeters());
    info.m_time = static_cast<int>(std::max(kMinimumETASec, m_route->GetCurrentTimeToEndSec()));
    info.m_routingSessionState = m_state;
    info.m_indexOfNextStop = -1;  // Invalid next stop index.
    return;
  }

  info.m_distToTarget = platform::Distance::CreateFormatted(m_route->GetCurrentDistanceToEndMeters());

  double distanceToTurnMeters = 0.;
  turns::TurnItem turn;
  m_route->GetNearestTurn(distanceToTurnMeters, turn);
  info.m_distToTurn = platform::Distance::CreateFormatted(distanceToTurnMeters);
  info.m_routeId = m_route->GetRouteId();
  info.m_turnIndex = turn.m_index;
  info.m_currentStep = m_route->GetStepSequenceForTurn(turn.m_index);
  // Provide next step, m_nextTurn comes from the TTS engine only when you are close to the turn
  if (info.m_currentStep)
    info.m_nextStep = m_route->GetNextStepSequence(*info.m_currentStep, turns::sound::kSecondTurnThresholdDistM);
  info.m_firstNotificationDistM = m_turnNotificationsMgr.GetFirstNotificationDistM();
  info.m_secondNotificationDistM = m_turnNotificationsMgr.GetSecondNotificationDistM();
  info.m_turn = turn.m_turn;

  info.m_speedLimitMps = GetCurrentSpeedLimit();

  // The turn after the next one.
  if (m_routingSettings.m_showTurnAfterNext)
    info.m_nextTurn = m_turnNotificationsMgr.GetSecondTurnNotification();
  else
    info.m_nextTurn = routing::turns::CarDirection::None;

  info.m_exitNum = turn.m_exitNum;
  info.m_time = static_cast<int>(std::max(kMinimumETASec, m_route->GetCurrentTimeToEndSec()));

  RouteSegment::RoadNameInfo currentRoadNameInfo;
  m_route->GetCurrentStreetName(currentRoadNameInfo);
  GetFullRoadName(currentRoadNameInfo, info.m_currentStreetShields, info.m_currentStreetName);
  RouteSegment::RoadNameInfo nextRoadNameInfo;
  m_route->GetNextTurnStreetName(nextRoadNameInfo);
  RoadInfo const nextRoadInfo = GetRoadInfo(nextRoadNameInfo);
  info.m_nextStreetName = nextRoadInfo.m_formattedName;
  info.m_nextStreetShields = nextRoadInfo.m_shields;
  // Carry the structured components so platform UIs can build their own instruction variants
  info.m_nextRoadInfo = nextRoadInfo;
  if (info.m_currentStep)
  {
    auto const stepTurnIndex = m_route->GetTurnIndexForStepSequence(*info.m_currentStep);
    if (stepTurnIndex && *stepTurnIndex != turn.m_index)
    {
      RouteSegment::RoadNameInfo stepRoadNameInfo;
      m_route->GetClosestStreetNameAfterIdx(*stepTurnIndex, stepRoadNameInfo);
      info.m_nextRoadInfo = GetRoadInfo(stepRoadNameInfo);
    }
  }

  RouteSegment::RoadNameInfo nextNextRoadNameInfo;
  m_route->GetNextNextTurnStreetName(nextNextRoadNameInfo);
  GetFullRoadName(nextNextRoadNameInfo, info.m_nextNextStreetShields, info.m_nextNextStreetName);

  info.m_completionPercent = GetCompletionPercent();

  // Lane information.
  info.m_lanes.clear();
  if (distanceToTurnMeters < kShowLanesMinDistInMeters || m_route->GetCurrentTimeToNearestTurnSec() < 60.0)
    info.m_lanes = turn.m_lanes;

  // Pedestrian info.
  info.m_pedestrianTurn =
      (distanceToTurnMeters < kShowPedestrianTurnInMeters) ? turn.m_pedestrianTurn : turns::PedestrianDirection::None;

  // Routing session state.
  info.m_routingSessionState = m_state;

  // Get number of subroutes.
  size_t subrouteCount = m_route->GetSubrouteCount();

  // Get index of the subroute that we're currently in.
  size_t currentSubrouteIdx = m_route->GetCurrentSubrouteIdx();

  // Set index of next intermediate stop:
  //  0 = there are no next intermediate stops.
  //  1 = intermediate stop #1.
  //  2 = intermediate stop #2.
  //  and so on...
  if (currentSubrouteIdx == (subrouteCount - 1))
  {
    // We're in the last subroute (There are no more intermediate stops).
    info.m_indexOfNextStop = 0;
    return;
  }

  // Set the index of the next intermediate stop.
  info.m_indexOfNextStop = (int)currentSubrouteIdx + 1;

  // Get index of end segment of the subroute.
  size_t subrouteEndSegmentIdx = m_route->GetSubrouteAttrs(currentSubrouteIdx).GetEndSegmentIdx();

  // Get remaining distance to end of subroute.
  info.m_distToNextStop =
      platform::Distance::CreateFormatted(m_route->GetCurrentDistanceToSegmentMeters(subrouteEndSegmentIdx));

  // Get remaining time to end of subroute.
  info.m_timeToNextStop = std::max(kMinimumETASec, m_route->GetCurrentTimeToSegmentSec(subrouteEndSegmentIdx));
}

double RoutingSession::GetCompletionPercent() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  ASSERT(m_route, ());

  double const denominator = m_passedDistanceOnRouteMeters + m_route->GetTotalDistanceMeters();
  if (!m_route->IsValid() || denominator == 0.0)
    return 0;

  double const percent =
      100.0 * (m_passedDistanceOnRouteMeters + m_route->GetCurrentDistanceFromBeginMeters()) / denominator;
  if (percent - m_lastCompletionPercent > kCompletionPercentAccuracy)
    m_lastCompletionPercent = percent;
  return percent;
}

AbsentRegionsFinder::RegionsSetT RoutingSession::GetAllRegions()
{
  ASSERT(m_router, ("m_router is null, this is most likely an error and will cause unexpected behavior"));
  if (!m_router)
    return {};
  return m_router->GetAllRegions();
}

std::vector<double> RoutingSession::GetIntermediateStopsProgress() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  ASSERT(m_route, ());

  std::vector<double> progressArray;

  if (m_route->IsValid())
  {
    double totalRouteDistance = m_passedDistanceOnRouteMeters + m_route->GetTotalDistanceMeters();

    for (size_t i = 0; i < (m_route->GetSubrouteCount() - 1); i++)
    {
      size_t subrouteEndSegmentIdx = m_route->GetSubrouteAttrs(i).GetEndSegmentIdx();
      double distanceToSubrouteEndSegment = m_passedDistanceOnRouteMeters +
        m_route->GetDistanceFromBeginToSegmentMeters(subrouteEndSegmentIdx);
      progressArray.push_back(distanceToSubrouteEndSegment * 100.0 / totalRouteDistance);
    }
  }

  return progressArray;
}

void RoutingSession::PassCheckpoints()
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  while (!m_checkpoints.IsFinished() && m_route->IsSubroutePassed(m_checkpoints.GetPassedIdx()))
  {
    m_route->PassNextSubroute();
    m_checkpoints.PassNextPoint();
    LOG(LINFO, ("Pass checkpoint, ", m_checkpoints));
    m_checkpointCallback(m_checkpoints.GetPassedIdx());
  }
}

void RoutingSession::GenerateNotifications(std::vector<std::string> & notifications, bool announceStreets)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  notifications.clear();

  ASSERT(m_route, ());

  // Generate recalculating notification if needed and reset
  if (m_routingRebuildCount > m_routingRebuildAnnounceCount)
  {
    m_routingRebuildAnnounceCount = m_routingRebuildCount;
    notifications.emplace_back(m_turnNotificationsMgr.GenerateRecalculatingText());
    m_turnNotificationsMgr.LogSpoken(notifications, nullptr, {});
    return;
  }

  // Route missed notifications
  if (!m_autoReroute /* if we will not be rerouting (see case above) */
      // if this is the first announcement, we can use a shorter threshold as the user wants to know right away
      && ((m_moveAwayCounter == m_moveAwayCounterSinceLastAnnounce &&
           m_moveAwayCounterSinceLastAnnounce > kOnRouteMissedCount)
          // for second or higher announcement, we use a longer interval to avoid being repetitive
          || (m_moveAwayCounterSinceLastAnnounce > kAnnounceRouteMissedCount)))
  {
    m_moveAwayCounterSinceLastAnnounce = 0;
    notifications.emplace_back(m_turnNotificationsMgr.GenerateOffRouteText(m_lastDistance));
    m_turnNotificationsMgr.LogSpoken(notifications, nullptr, {});
    return;
  }

  // Voice turn notifications.
  if (!m_routingSettings.m_soundDirection)
    return;

  if (!m_route->IsValid() || !IsNavigable())
    return;

  // Generate turns notifications.
  std::vector<turns::TurnItemDist> turns;
  RouteSegment::RoadNameInfo nextStreetInfo;
  if (m_route->GetNextTurns(turns))
  {
    // only populate nextStreetInfo if TtsStreetNames is enabled
    if (announceStreets)
      m_route->GetNextTurnStreetName(nextStreetInfo);

    m_turnNotificationsMgr.GenerateTurnNotifications(turns, notifications, nextStreetInfo);
  }
  size_t const turnPhrases = notifications.size();

  m_speedCameraManager.GenerateNotifications(notifications);

  // PiMaps: what the voice says, without street names (see NotificationManager::LogSpoken).
  if (turnPhrases > 0)
    m_turnNotificationsMgr.LogSpoken({notifications.begin(), notifications.begin() + turnPhrases},
                                     turns.empty() ? nullptr : &turns.front(), nextStreetInfo);
  if (notifications.size() > turnPhrases)
    m_turnNotificationsMgr.LogSpoken({notifications.begin() + turnPhrases, notifications.end()}, nullptr, {});
}

void RoutingSession::SetAutoReroute(bool autoReroute)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());

  if (autoReroute)
  {
    // If we are off the route, recalculate immediately.
    AutoReroute();
  }

  m_autoReroute = autoReroute;
}

bool RoutingSession::AutoReroute()
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());

  if (m_state == SessionState::OffRoute)
  {
    SetState(SessionState::RouteNeedsRebuild);
    return true;
  }

  return false;
}

void RoutingSession::AssignRoute(std::shared_ptr<Route> const & route, RouterResultCode e)
{
  // PiMaps (A4): a new route (re-plan, rebuild) makes a pending faster-route question pointless.
  ForgetFasterRoute();
  CHECK_THREAD_CHECKER(m_threadChecker, ());

  if (e != RouterResultCode::NoError)
  {
    // Route building was not success. If the former route is valid let's continue moving along it.
    // If not, let's set corresponding state.
    if (m_route->IsValid())
      SetState(SessionState::OnRoute);
    else
      SetState(SessionState::NoValidRoute);
    return;
  }

  // PiMaps (alternative routes): a re-plan in preview (e.g. the car moved off the route) replaces the options; they
  // are looked for again for the new route.
  if (!m_routeOptions.empty())
  {
    ClearRouteOptions();
    m_wantRouteOptions = m_alternativesEnabled && !m_isFollowing;
  }

  RemoveRoute();
  SetState(SessionState::RouteNotStarted);
  m_lastCompletionPercent = 0;
  m_checkpoints.SetPointFrom(route->GetPoly().Front());

  route->SetRoutingSettings(m_routingSettings);
  m_route = route;
  ForgetFixOnRoute();
  UpdateFreeFlowTimes();
  // PiMaps: keep the groups the route was built with as the map traffic, then add the outside source.
  m_baseGroups.clear();
  for (auto const & s : m_route->GetRouteSegments())
    m_baseGroups.push_back(s.GetTraffic());
  m_closureScanIdx = 0;
  UpdateExternalGroups();
  ApplyTrafficGroups();
  LogPersistentOnRoute();
  m_speedCameraManager.Reset();
  m_speedCameraManager.SetRoute(m_route);
}

void RoutingSession::LogPersistentOnRoute()
{
  // PiMaps (A6): where the persistent queues come from, and how much of them the route meets; once per change.
  if (!m_numMwmIds || !m_route || !m_route->IsValid())
    return;
  auto const & segs = m_route->GetRouteSegments();
  double onRouteM = 0.0;
  for (size_t i = 0; i < segs.size(); ++i)
    if (segs[i].GetSegment().IsRealSegment() && TrafficStash::IsPersistentNow(*m_numMwmIds, segs[i].GetSegment()))
      onRouteM += SegmentLengthM(segs, i);
  auto const [chainsM, nearM] = TrafficStash::GetPersistentSummary();
  std::array<long, 3> const key{std::lround(chainsM / 100.0), std::lround(nearM / 100.0), std::lround(onRouteM / 100.0)};
  if (key == m_lastPersistentRouteLog)
    return;
  m_lastPersistentRouteLog = key;
  LOG(LINFO, ("PiMaps: persistent queues: chains", key[0] / 10.0, "km, near incidents", key[1] / 10.0,
              "km, on route", key[2] / 10.0, "km"));
}

void RoutingSession::SetRouter(std::unique_ptr<IRouter> && router, std::unique_ptr<AbsentRegionsFinder> && finder)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  ASSERT(m_router != nullptr, ());
  Reset();
  m_router->SetRouter(std::move(router), std::move(finder));
}

void RoutingSession::MatchLocationToRoadGraph(location::GpsInfo & location)
{
  auto const locationMerc = mercator::FromLatLon(location.m_latitude, location.m_longitude);
  double const radius = m_route->GetCurrentRoutingSettings().m_matchingThresholdM;

  m2::PointD const direction = m_positionAccumulator.GetDirection();

  static auto constexpr kEps = 1e-5;
  if (AlmostEqualAbs(direction, m2::PointD::Zero(), kEps))
    return;

  EdgeProj proj;
  if (!m_router->FindClosestProjectionToRoad(locationMerc, direction, radius, proj))
  {
    m_projectedToRoadGraph = false;
    return;
  }

  // First matching to the same road. We pull coordinates and angle on the following matchings.
  if (!m_projectedToRoadGraph)
  {
    m_projectedToRoadGraph = true;
    m_proj = proj;
    return;
  }

  if (m_proj.m_edge.GetFeatureId() == proj.m_edge.GetFeatureId())
  {
    if (m_route->GetCurrentRoutingSettings().m_matchRoute)
    {
      if (!AlmostEqualAbs(m_proj.m_point, proj.m_point, kEps))
        location.m_bearing = location::AngleToBearing(math::RadToDeg(ang::AngleTo(m_proj.m_point, proj.m_point)));
    }

    location.m_latitude = mercator::YToLat(proj.m_point.y);
    location.m_longitude = mercator::XToLon(proj.m_point.x);
  }
  else
  {
    m_projectedToRoadGraph = false;
  }

  m_proj = proj;
}

bool RoutingSession::MatchLocationToRoute(location::GpsInfo & location, location::RouteMatchingInfo & routeMatchingInfo)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!IsOnRoute())
    return true;

  ASSERT(m_route, ());

  bool const matchedToRoute = m_route->MatchLocationToRoute(location, routeMatchingInfo);
  if (matchedToRoute)
    m_projectedToRoadGraph = false;

  return matchedToRoute;
}

traffic::SpeedGroup RoutingSession::MatchTraffic(location::RouteMatchingInfo const & routeMatchingInfo) const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!routeMatchingInfo.IsMatched())
    return SpeedGroup::Unknown;

  size_t const index = routeMatchingInfo.GetIndexInRoute();

  return m_route->GetTraffic(index);
}

bool RoutingSession::DisableFollowMode()
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  LOG(LINFO, ("Routing disables a following mode. SessionState: ", m_state));
  if (m_state == SessionState::RouteNotStarted || m_state == SessionState::OnRoute || m_state == SessionState::OffRoute)
  {
    SetState(SessionState::RouteNoFollowing);
    m_isFollowing = false;
    return true;
  }
  return false;
}

bool RoutingSession::EnableFollowMode()
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  LOG(LINFO, ("Routing enables a following mode. SessionState: ", m_state));
  if (m_state == SessionState::RouteNotStarted || m_state == SessionState::OnRoute)
  {
    SetState(SessionState::OnRoute);
    m_isFollowing = true;
    // PiMaps (alternative routes): driving the chosen one; the others are dropped.
    DropRouteOptions();
  }
  else if (m_state == SessionState::OffRoute)
  {
    m_isFollowing = true;
  }
  return m_isFollowing;
}

void RoutingSession::SetRoutingSettings(RoutingSettings const & routingSettings)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  m_routingSettings = routingSettings;
}

void RoutingSession::SetRoutingCallbacks(ReadyCallback const & buildReadyCallback,
                                         ReadyCallback const & rebuildReadyCallback,
                                         NeedMoreMapsCallback const & needMoreMapsCallback,
                                         RemoveRouteCallback const & removeRouteCallback)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  m_buildReadyCallback = buildReadyCallback;
  m_rebuildReadyCallback = rebuildReadyCallback;
  m_needMoreMapsCallback = needMoreMapsCallback;
  m_removeRouteCallback = removeRouteCallback;
}

void RoutingSession::SetSpeedCamShowCallback(SpeedCameraShowCallback && callback)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  m_speedCameraManager.SetSpeedCamShowCallback(std::move(callback));
}

void RoutingSession::SetSpeedCamClearCallback(SpeedCameraClearCallback && callback)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  m_speedCameraManager.SetSpeedCamClearCallback(std::move(callback));
}

void RoutingSession::SetProgressCallback(ProgressCallback const & progressCallback)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  m_progressCallback = progressCallback;
}

void RoutingSession::SetCheckpointCallback(CheckpointCallback const & checkpointCallback)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  m_checkpointCallback = checkpointCallback;
}

void RoutingSession::SetChangeSessionStateCallback(ChangeSessionStateCallback const & changeSessionStateCallback)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  m_changeSessionStateCallback = changeSessionStateCallback;
}

void RoutingSession::SetOnNewTurnCallback(OnNewTurn const & onNewTurn)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  m_onNewTurn = onNewTurn;
}

void RoutingSession::SetUserCurrentPosition(m2::PointD const & position)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());

  m_userCurrentPosition = position;
  m_userCurrentPositionValid = true;
}

void RoutingSession::PushPositionAccumulator(m2::PointD const & position)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());

  m_positionAccumulator.PushNextPoint(position);
}
void RoutingSession::ClearPositionAccumulator()
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());

  m_positionAccumulator.Clear();
}

void RoutingSession::EnableTurnNotifications(bool enable)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  m_turnNotificationsMgr.Enable(enable);
}

bool RoutingSession::AreTurnNotificationsEnabled() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return m_turnNotificationsMgr.IsEnabled();
}

void RoutingSession::SetTurnNotificationsUnits(measurement_utils::Units const units)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  m_turnNotificationsMgr.SetLengthUnits(units);
}

void RoutingSession::SetTurnNotificationsLocale(std::string const & locale)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  LOG(LINFO, ("The language for turn notifications is", locale));
  m_turnNotificationsMgr.SetLocale(locale);
}

std::string RoutingSession::GetTurnNotificationsLocale() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return m_turnNotificationsMgr.GetLocale();
}

void RoutingSession::RouteCall(RouteCallback const & callback) const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  CHECK(m_route, ());
  callback(*m_route);
}

void RoutingSession::EmitCloseRoutingEvent() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  ASSERT(m_route, ());

  if (!m_route->IsValid())
  {
    ASSERT(false, ());
    return;
  }
}

bool RoutingSession::HasRouteAltitude() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  ASSERT(m_route, ());
  return m_route->HaveAltitudes();
}

bool RoutingSession::IsRouteId(uint64_t routeId) const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return m_route->IsRouteId(routeId);
}

bool RoutingSession::IsRouteValid() const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  return m_route && m_route->IsValid();
}

bool RoutingSession::GetRouteJunctionPoints(std::vector<geometry::PointWithAltitude> & routeJunctionPoints) const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  ASSERT(m_route, ());

  if (!m_route->IsValid())
    return false;

  auto const & segments = m_route->GetRouteSegments();
  CHECK(!segments.empty(), ());

  routeJunctionPoints.reserve(segments.size());
  for (auto const & s : segments)
    routeJunctionPoints.push_back(s.GetJunction());

  return true;
}

bool RoutingSession::GetRouteAltitudesAndDistancesM(std::vector<double> & routeSegDistanceM,
                                                    geometry::Altitudes & routeAltitudesM) const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  ASSERT(m_route, ());

  if (!m_route->IsValid() || !m_route->HaveAltitudes())
    return false;

  auto const & distances = m_route->GetSegDistanceMeters();
  routeSegDistanceM.reserve(distances.size() + 1);
  routeSegDistanceM.push_back(0);
  routeSegDistanceM.insert(routeSegDistanceM.end(), distances.begin(), distances.end());

  m_route->GetAltitudes(routeAltitudesM);

  ASSERT_EQUAL(routeSegDistanceM.size(), routeAltitudesM.size(), ());
  return true;
}

void RoutingSession::OnTrafficInfoClear()
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  Clear();
  RebuildRouteOnTrafficUpdate();
}

void RoutingSession::OnTrafficInfoAdded(TrafficInfo && info)
{
  TrafficInfo::Coloring const & fullColoring = info.GetColoring();
  auto coloring = std::make_shared<TrafficInfo::Coloring>();
  for (auto const & kv : fullColoring)
  {
    ASSERT_NOT_EQUAL(kv.second, SpeedGroup::Unknown, ());
    coloring->insert(kv);
  }

  // Note. |coloring| should not be used after this call on gui thread.
  auto const mwmId = info.GetMwmId();
  GetPlatform().RunTask(Platform::Thread::Gui, [this, mwmId, coloring]()
  {
    Set(mwmId, coloring);
    if (RecolorRoute(mwmId, *coloring) && m_routeTrafficChangedFn)
      m_routeTrafficChangedFn();
    // PiMaps (A2): the route options in preview follow the new traffic too.
    if (!m_routeOptions.empty() && m_numMwmIds && mwmId.IsAlive())
    {
      auto const & countryFile = mwmId.GetInfo()->GetLocalFile().GetCountryFile();
      if (m_numMwmIds->ContainsFile(countryFile))
        RefreshRouteOptionsTraffic(m_numMwmIds->GetId(countryFile), *coloring);
    }
    RebuildRouteOnTrafficUpdate();
  });
}

bool RoutingSession::RecolorRoute(MwmSet::MwmId const & mwmId, TrafficInfo::Coloring const & coloring)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_route || !m_route->IsValid() || !m_numMwmIds || !mwmId.IsAlive())
    return false;
  auto const & countryFile = mwmId.GetInfo()->GetLocalFile().GetCountryFile();
  if (!m_numMwmIds->ContainsFile(countryFile))
    return false;
  NumMwmId const numId = m_numMwmIds->GetId(countryFile);

  auto const & segs = m_route->GetRouteSegments();
  if (m_baseGroups.size() != segs.size())
    return false;
  for (size_t i = 0; i < segs.size(); ++i)
  {
    Segment const & seg = segs[i].GetSegment();
    if (seg.GetMwmId() != numId || seg.GetSegmentIdx() > 0x7FFF /* RoadSegmentId::m_idx has 15 bits */)
      continue;
    auto const it = coloring.find(TrafficInfo::RoadSegmentId(
        seg.GetFeatureId(), static_cast<uint16_t>(seg.GetSegmentIdx()),
        seg.IsForward() ? TrafficInfo::RoadSegmentId::kForwardDirection : TrafficInfo::RoadSegmentId::kReverseDirection));
    m_baseGroups[i] = it == coloring.cend() ? SpeedGroup::Unknown : it->second;
  }
  return ApplyTrafficGroups();
}

namespace
{
// PiMaps: how bad a speed group is; higher is worse, -1 for Unknown.
int Severity(SpeedGroup g)
{
  switch (g)
  {
  case SpeedGroup::TempBlock: return 7;
  case SpeedGroup::G0: return 6;
  case SpeedGroup::G1: return 5;
  case SpeedGroup::G2: return 4;
  case SpeedGroup::G3: return 3;
  case SpeedGroup::G4: return 2;
  case SpeedGroup::G5: return 1;
  default: return -1;
  }
}

SpeedGroup Worse(SpeedGroup a, SpeedGroup b) { return Severity(b) > Severity(a) ? b : a; }

// Squared mercator distance from |p| to segment |a|-|b|, and the segment's direction in |dir|.
double DistSqToSegment(m2::PointD const & p, m2::PointD const & a, m2::PointD const & b)
{
  m2::PointD const ab = b - a;
  double const len2 = ab.SquaredLength();
  double t = len2 > 0.0 ? m2::DotProduct(p - a, ab) / len2 : 0.0;
  t = std::clamp(t, 0.0, 1.0);
  return (a + ab * t - p).SquaredLength();
}
}  // namespace

void RoutingSession::SetExternalTraffic(std::vector<ExternalTrafficSpan> && spans, bool primary)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  m_externalSpans = std::move(spans);
  m_externalPrimary = primary && !m_externalSpans.empty();
  MatchExternalGroups();
  if (!primary)
  {
    // Google switched off, or its last answer is too old: forget all it said.
    if (!m_learnedExternal.empty())
      LOG(LINFO, ("PiMaps: Google traffic memory cleared"));
    m_learnedExternal.clear();
  }
  else if (m_route && m_route->IsValid())
  {
    LearnExternal(*m_route, m_externalGroups);
  }
  PublishExternalGroups();
  if (ApplyTrafficGroups() && m_routeTrafficChangedFn)
    m_routeTrafficChangedFn();
}

void RoutingSession::UpdateExternalGroups()
{
  MatchExternalGroups();
  PublishExternalGroups();
}

void RoutingSession::PublishExternalGroups() const
{
  // PiMaps (Google traffic): the routers weigh segments with Google too (TrafficStash::GetSpeedGroup), so a
  // re-plan avoids a queue only Google sees. The memory covers every route Google answered for in the last
  // minutes; the current route's own spans fill in what the memory does not have.
  auto const now = std::chrono::steady_clock::now();
  std::unordered_map<Segment, SpeedGroup> merged;
  for (auto const & [segment, learned] : m_learnedExternal)
    if (now - learned.m_at <= kExternalMemory)
      merged.emplace(segment, learned.m_group);
  if (m_route && m_route->IsValid() && m_externalGroups.size() == m_route->GetRouteSegments().size())
  {
    auto const & segs = m_route->GetRouteSegments();
    for (size_t i = 0; i < segs.size(); ++i)
      if (m_externalGroups[i] != SpeedGroup::Unknown && segs[i].GetSegment().IsRealSegment())
        merged.emplace(segs[i].GetSegment(), m_externalGroups[i]);  // Only where the memory has nothing.
  }
  std::vector<std::pair<Segment, SpeedGroup>> groups;
  groups.reserve(merged.size());
  for (auto const & [segment, group] : merged)
    if (group != SpeedGroup::Unknown)
      groups.emplace_back(segment, group);
  // The memory only holds Google's answers, so it is the main source as much as the current spans.
  bool const primary = m_externalPrimary || !m_learnedExternal.empty();
  TrafficStash::SetExternalGroups(groups, primary);

  // PiMaps (A6): Google's long queues (3 km or more of G0/G1 in a row) along the routes the session knows (the
  // route, the alternatives): Google only answers for those, so that is where its runs can be measured.
  std::vector<Segment> persistent;
  double persistentM = 0.0;
  size_t stretches = 0;
  auto const walk = [&](Route const & route)
  {
    auto const & segs = route.GetRouteSegments();
    std::vector<std::pair<SpeedGroup, double>> pieces;
    pieces.reserve(segs.size());
    for (size_t i = 0; i < segs.size(); ++i)
    {
      auto const it = merged.find(segs[i].GetSegment());
      pieces.emplace_back(it == merged.cend() ? SpeedGroup::Unknown : it->second, SegmentLengthM(segs, i));
    }
    auto const marks = PersistentRuns(pieces);
    bool inRun = false;
    for (size_t i = 0; i < marks.size(); ++i)
    {
      if (marks[i])
      {
        persistent.push_back(segs[i].GetSegment());
        persistentM += pieces[i].second;
        if (!inRun)
          ++stretches;
      }
      inRun = marks[i];
    }
  };
  if (m_route && m_route->IsValid())
    walk(*m_route);
  for (auto const & option : m_routeOptions)
    if (option.m_route && option.m_route != m_route)
      walk(*option.m_route);
  if (!persistent.empty())
    LOG(LINFO, ("PiMaps: persistent queues", std::round(persistentM / 100.0) / 10.0, "km on", stretches,
                "stretches (Google)"));
  TrafficStash::SetPersistentExternal(persistent);
}

void RoutingSession::LearnExternal(Route const & route, std::vector<SpeedGroup> const & groups)
{
  auto const & segs = route.GetRouteSegments();
  if (groups.size() != segs.size())
    return;
  auto const now = std::chrono::steady_clock::now();
  for (auto it = m_learnedExternal.begin(); it != m_learnedExternal.end();)
  {
    if (now - it->second.m_at > kExternalMemory)
      it = m_learnedExternal.erase(it);
    else
      ++it;
  }
  for (size_t i = 0; i < segs.size(); ++i)
    if (segs[i].GetSegment().IsRealSegment())
      m_learnedExternal[segs[i].GetSegment()] = LearnedGroup{groups[i], now};
  size_t slow = 0;
  for (auto const & [segment, learned] : m_learnedExternal)
    if (learned.m_group != SpeedGroup::Unknown)
      ++slow;
  LOG(LINFO, ("PiMaps: Google traffic memory:", m_learnedExternal.size(), "segments,", slow, "slow"));
}

std::vector<SpeedGroup> MatchSpansToRoute(Route const & route,
                                          std::vector<RoutingSession::ExternalTrafficSpan> const & spans)
{
  std::vector<SpeedGroup> groups;
  if (!route.IsValid())
    return groups;
  auto const & segs = route.GetRouteSegments();
  groups.assign(segs.size(), SpeedGroup::Unknown);
  if (spans.empty())
    return groups;

  // A route segment takes a span's group when its middle lies within kMaxOffsetM of the span and both run the
  // same way (within kMaxAngleDeg), so the opposite carriageway and crossing roads stay uncoloured.
  double constexpr kMaxOffsetM = 30.0;
  double constexpr kMaxAngleDeg = 50.0;
  m2::PointD const front = route.GetPoly().Front();
  // Mercator units per metre near the route; routes are local enough for one value.
  double const unitsPerM = mercator::MetersToMercator(1.0) / std::cos(math::DegToRad(mercator::YToLat(front.y)));
  double const maxOffset = kMaxOffsetM * unitsPerM;
  double const cell = 4.0 * maxOffset;

  // Grid of span pieces, so each route segment only looks at the pieces near it (a Google route can have
  // thousands of points and a long route tens of thousands of segments).
  auto const key = [](int64_t cx, int64_t cy) { return (cx << 32) ^ (cy & 0xFFFFFFFF); };
  std::unordered_map<int64_t, std::vector<std::pair<uint32_t, uint32_t>>> grid;
  for (uint32_t k = 0; k < spans.size(); ++k)
  {
    auto const & pts = spans[k].m_points;
    for (uint32_t j = 0; j + 1 < pts.size(); ++j)
    {
      m2::RectD r(pts[j], pts[j + 1]);
      r.Inflate(maxOffset, maxOffset);
      auto const x0 = static_cast<int64_t>(std::floor(r.minX() / cell));
      auto const x1 = static_cast<int64_t>(std::floor(r.maxX() / cell));
      auto const y0 = static_cast<int64_t>(std::floor(r.minY() / cell));
      auto const y1 = static_cast<int64_t>(std::floor(r.maxY() / cell));
      // A piece longer than a few hundred cells is a data error; skip it rather than fill the grid.
      if ((x1 - x0 + 1) * (y1 - y0 + 1) > 400)
        continue;
      for (auto cx = x0; cx <= x1; ++cx)
        for (auto cy = y0; cy <= y1; ++cy)
          grid[key(cx, cy)].emplace_back(k, j);
    }
  }

  m2::PointD prev = front;
  for (size_t i = 0; i < segs.size(); ++i)
  {
    m2::PointD const cur = segs[i].GetJunction().GetPoint();
    m2::PointD const a = prev;
    prev = cur;
    if (a.EqualDxDy(cur, mercator::kPointEqualityEps))
      continue;
    m2::PointD const mid = (a + cur) * 0.5;
    auto const it = grid.find(key(static_cast<int64_t>(std::floor(mid.x / cell)),
                                  static_cast<int64_t>(std::floor(mid.y / cell))));
    if (it == grid.end())
      continue;
    double const segBearing = BearingDeg(a, cur);
    for (auto const & [k, j] : it->second)
    {
      auto const & span = spans[k];
      if (Severity(span.m_group) <= Severity(groups[i]))
        continue;
      if (DistSqToSegment(mid, span.m_points[j], span.m_points[j + 1]) > maxOffset * maxOffset)
        continue;
      double diff = std::fabs(segBearing - BearingDeg(span.m_points[j], span.m_points[j + 1]));
      if (diff > 180.0)
        diff = 360.0 - diff;
      if (diff <= kMaxAngleDeg)
        groups[i] = span.m_group;
    }
  }
  return groups;
}

void RoutingSession::MatchExternalGroups()
{
  m_externalGroups.clear();
  if (!m_route || !m_route->IsValid())
    return;
  m_externalGroups = MatchSpansToRoute(*m_route, m_externalSpans);
}

bool RoutingSession::ApplyTrafficGroups()
{
  if (!m_route || !m_route->IsValid())
    return false;
  auto & segs = m_route->GetRouteSegments();
  if (m_baseGroups.size() != segs.size())
    return false;
  bool const hasExternal = m_externalGroups.size() == segs.size();
  bool changed = false;
  for (size_t i = 0; i < segs.size(); ++i)
  {
    SpeedGroup base = m_baseGroups[i];
    SpeedGroup ext = hasExternal ? m_externalGroups[i] : SpeedGroup::Unknown;
    // A kept closure that TomTom still closes while Google sees traffic stopped or crawling looks real after all:
    // remembered, so the driver is asked once more (GetConfirmedKeptClosureAhead). It stays kept until answered.
    if (base == SpeedGroup::TempBlock && (ext == SpeedGroup::G0 || ext == SpeedGroup::G1) &&
        m_keptClosures.count(segs[i].GetSegment()) != 0)
    {
      for (auto const & [id, stretch] : m_keptStretches)
      {
        if (m_confirmedKept.count(id) == 0 &&
            std::find(stretch.cbegin(), stretch.cend(), segs[i].GetSegment()) != stretch.cend())
        {
          m_confirmedKept.insert(id);
          LOG(LINFO, ("PiMaps: kept closure looks confirmed (TomTom closed, Google stopped):", id));
        }
      }
    }
    // A closure the driver already went through, or chose to keep, on this trip is ignored, from either source.
    if (IsIgnoredClosure(segs[i].GetSegment()))
    {
      if (base == SpeedGroup::TempBlock)
        base = SpeedGroup::Unknown;
      if (ext == SpeedGroup::TempBlock)
        ext = SpeedGroup::Unknown;
    }
    SpeedGroup group = base;
    bool uncertain = false;
    if (base == SpeedGroup::TempBlock)
    {
      // A closure from the map traffic (TomTom) stays, unless the primary source sees traffic flowing on the same
      // segment: then it is uncertain. It is drawn apart and asked about, and the delay counts the flowing traffic.
      if (m_externalPrimary && (ext == SpeedGroup::G4 || ext == SpeedGroup::G5))
      {
        group = ext;
        uncertain = true;
      }
    }
    else if (ext != SpeedGroup::Unknown)
    {
      // Primary source: where it covers the route its answer wins, free flow included; elsewhere (Unknown) the map
      // traffic stays as the fallback. Otherwise: the worse of the two.
      group = m_externalPrimary ? ext : Worse(base, ext);
    }
    if (segs[i].GetTraffic() != group || segs[i].IsUncertainClosure() != uncertain)
    {
      segs[i].SetTraffic(group);
      segs[i].SetUncertainClosure(uncertain);
      changed = true;
    }
  }
  return changed;
}

void RoutingSession::OnTrafficInfoRemoved(MwmSet::MwmId const & mwmId)
{
  GetPlatform().RunTask(Platform::Thread::Gui, [this, mwmId]()
  {
    CHECK_THREAD_CHECKER(m_threadChecker, ());
    Remove(mwmId);
    RebuildRouteOnTrafficUpdate();
  });
}

void RoutingSession::CopyTraffic(traffic::AllMwmTrafficInfo & trafficColoring) const
{
  TrafficCache::CopyTraffic(trafficColoring);
}

std::optional<routing::RoutePlan> RoutingSession::GetRoutePlan(std::string const & locale) const
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_route || !m_route->IsValid())
    return std::nullopt;

  return routing::RoutePlan{m_route->GetRouteId(), m_route->GetTurnsForDisplay(locale)};
}

void RoutingSession::SetLocaleWithJsonForTesting(std::string const & json, std::string const & locale)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  m_turnNotificationsMgr.SetLocaleWithJsonForTesting(json, locale);
}

std::string DebugPrint(SessionState state)
{
  switch (state)
  {
  case SessionState::NoValidRoute: return "NoValidRoute";
  case SessionState::RouteBuilding: return "RouteBuilding";
  case SessionState::RouteNotStarted: return "RouteNotStarted";
  case SessionState::OnRoute: return "OnRoute";
  case SessionState::RouteNeedsRebuild: return "RouteNeedsRebuild";
  case SessionState::RouteFinished: return "RouteFinished";
  case SessionState::RouteNoFollowing: return "RouteNoFollowing";
  case SessionState::RouteRebuilding: return "RouteRebuilding";
  case SessionState::OffRoute: return "OffRoute";
  }
  UNREACHABLE();
}

// PiMaps (alternative routes) ---------------------------------------------------------------------------------
namespace
{
double constexpr kAlternativePenalty = 1.4;
// PiMaps: each further try penalises harder (1.4, 2.1, 2.8, 3.5): on dev-35 both tries at 1.4 came back 82-97%
// the same as A on a 22 km trip to work, and the driver saw no choice.
double constexpr kAlternativePenaltyStep = 0.7;
// PiMaps (step 2): the kinds of try, in order. Jam: only A's slow stretches (plus 1 km each side) are heavy,
// so the try looks for the way around the queue. Whole: all routes found so far, harder each time. Halves:
// only one half of A, so a try can differ where the other one could not.
enum class AltRecipe
{
  Jam,
  Whole,
  SecondHalf,
  FirstHalf,
};
struct AltTry
{
  AltRecipe m_recipe;
  double m_penalty;
};
AltTry constexpr kAlternativeTries[] = {{AltRecipe::Jam, 4.0},        {AltRecipe::Whole, 1.4},
                                        {AltRecipe::Whole, 2.1},      {AltRecipe::SecondHalf, 3.0},
                                        {AltRecipe::FirstHalf, 3.0},  {AltRecipe::Whole, 2.8}};
double constexpr kJamMarginM = 1000.0;
double constexpr kJamMinLengthM = 300.0;
// A try that is this much faster than a route is a real choice even when it differs by little (a way around a
// queue can be 1 km).
double constexpr kFasterMinGainSec = 60.0;
double constexpr kFasterMinDifferentM = 300.0;

char const * RecipeName(AltRecipe r)
{
  switch (r)
  {
  case AltRecipe::Jam: return "around the queues";
  case AltRecipe::Whole: return "whole route";
  case AltRecipe::SecondHalf: return "second half";
  case AltRecipe::FirstHalf: return "first half";
  }
  return "";
}
double constexpr kMaxSharedShare = 0.75;
// A different stretch this long is a real choice even when the rest is shared (82% of 22 km is 4 km apart).
double constexpr kMinDifferentM = 2000.0;
double constexpr kMaxSharedShareLong = 0.9;
double constexpr kMaxSlowerShare = 1.3;
size_t constexpr kMaxRouteOptions = 3;
double constexpr kLessTrafficMinGainSec = 3 * 60;
double constexpr kShorterMinShare = 0.9;

// Share of |route|'s length on segments that |other| uses too.
double SharedShare(Route const & route, std::unordered_set<Segment> const & other)
{
  auto const & segs = route.GetRouteSegments();
  double shared = 0.0;
  double total = 0.0;
  for (size_t i = 0; i < segs.size(); ++i)
  {
    double const len = SegmentLengthM(segs, i);
    total += len;
    if (other.count(segs[i].GetSegment()) != 0)
      shared += len;
  }
  return total > 0.0 ? shared / total : 1.0;
}

std::unordered_set<Segment> RealSegments(Route const & route)
{
  std::unordered_set<Segment> out;
  for (auto const & s : route.GetRouteSegments())
    if (s.GetSegment().IsRealSegment())
      out.insert(s.GetSegment());
  return out;
}
}  // namespace

void RoutingSession::StartRouteOptionsAfterGate(bool retried)
{
  if (!m_routeOptionsGate)
  {
    StartRouteOptions();
    return;
  }
  uint64_t const token = ++m_routeOptionsGateToken;
  std::shared_ptr<Route> const route = m_route;
  auto const askedAt = std::chrono::steady_clock::now();
  m_routeOptionsGate(std::vector<m2::PointD>(route->GetPoly().GetPoints()),
                     [this, token, route, askedAt, retried]()
  {
    CHECK_THREAD_CHECKER(m_threadChecker, ());
    // dev-40/dev-42, the first route of the day: the route was replaced while its corridor was fetched and no
    // alternatives came. If nothing newer asked for them, ask once more for the route now shown.
    if (token == m_routeOptionsGateToken && m_route != route && IsRoutePreview() && !retried && m_route &&
        m_route->IsValid())
    {
      LOG(LINFO, ("PiMaps: alternatives retried after the route changed"));
      StartRouteOptionsAfterGate(true /* retried */);
      return;
    }
    if (token != m_routeOptionsGateToken || m_route != route || !IsRoutePreview())
    {
      LOG(LINFO, ("PiMaps: alternatives not started, the route changed while its corridor was fetched"));
      return;
    }
    auto const waited =
        std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - askedAt).count();
    LOG(LINFO, ("PiMaps: alternatives start after", waited, "ms for the corridor traffic"));
    StartRouteOptions();
  });
}

void RoutingSession::RefreshRouteOptionsTraffic(NumMwmId numId, TrafficInfo::Coloring const & coloring)
{
  if (m_routeOptions.empty() || !IsRoutePreview())
    return;
  for (auto & option : m_routeOptions)
  {
    auto const & segs = option.m_route->GetRouteSegments();
    if (option.m_baseGroups.size() != segs.size())
      continue;
    for (size_t i = 0; i < segs.size(); ++i)
    {
      Segment const & seg = segs[i].GetSegment();
      if (seg.GetMwmId() != numId || seg.GetSegmentIdx() > 0x7FFF)
        continue;
      auto const it = coloring.find(TrafficInfo::RoadSegmentId(
          seg.GetFeatureId(), static_cast<uint16_t>(seg.GetSegmentIdx()),
          seg.IsForward() ? TrafficInfo::RoadSegmentId::kForwardDirection
                          : TrafficInfo::RoadSegmentId::kReverseDirection));
      option.m_baseGroups[i] = it == coloring.cend() ? SpeedGroup::Unknown : it->second;
    }
    UpdateRouteOption(option);
  }
  // Late corridor traffic: the routes found stay, their times and labels follow the new data.
  LabelRouteOptions();
  AutoSelectFastest();
  NotifyRouteOptions();
}

void RoutingSession::StartRouteOptions()
{
  ClearRouteOptions();
  m_routeOptions.push_back(MakeRouteOption(m_route, m_baseGroups));
  m_routeOptions.back().m_spans = m_externalSpans;
  m_penaltyRoutes.push_back(m_route);
  m_selectedRouteOption = 0;
  LabelRouteOptions();
  NotifyRouteOptions();
  RequestAlternative();
}

void RoutingSession::RequestAlternative()
{
  if (m_routeOptions.empty())
    return;
  Route const & a = *m_routeOptions.front().m_route;
  auto const & segs = a.GetRouteSegments();
  double const total = a.GetTotalDistanceMeters();
  // The next try that has something to penalise; a try with nothing (no queue on A) costs no call.
  while (m_alternativeTry < std::size(kAlternativeTries))
  {
    AltTry const t = kAlternativeTries[m_alternativeTry++];
    auto penalised = std::make_shared<std::unordered_set<Segment>>();
    switch (t.m_recipe)
    {
    case AltRecipe::Whole:
      for (auto const & route : m_penaltyRoutes)
      {
        auto const real = RealSegments(*route);
        penalised->insert(real.begin(), real.end());
      }
      break;
    case AltRecipe::SecondHalf:
    case AltRecipe::FirstHalf:
      for (size_t i = 0; i < segs.size(); ++i)
      {
        double const startM = i > 0 ? segs[i - 1].GetDistFromBeginningMeters() : 0.0;
        bool const second = startM >= 0.5 * total;
        if (segs[i].GetSegment().IsRealSegment() && second == (t.m_recipe == AltRecipe::SecondHalf))
          penalised->insert(segs[i].GetSegment());
      }
      break;
    case AltRecipe::Jam:
    {
      // Slow stretches of A (merged traffic, Google memory included), each widened by kJamMarginM.
      std::vector<std::pair<double, double>> jams;
      double slowM = 0.0;
      for (size_t i = 0; i < segs.size(); ++i)
      {
        if (!IsDrawnSlowdown(segs[i].GetTraffic()))
          continue;
        double const startM = i > 0 ? segs[i - 1].GetDistFromBeginningMeters() : 0.0;
        double const endM = segs[i].GetDistFromBeginningMeters();
        slowM += endM - startM;
        if (!jams.empty() && startM - jams.back().second <= kJamMarginM)
          jams.back().second = endM;
        else
          jams.emplace_back(startM, endM);
      }
      if (slowM < kJamMinLengthM)
        break;
      for (size_t i = 0; i < segs.size(); ++i)
      {
        double const startM = i > 0 ? segs[i - 1].GetDistFromBeginningMeters() : 0.0;
        double const endM = segs[i].GetDistFromBeginningMeters();
        for (auto const & [from, to] : jams)
        {
          if (endM >= from - kJamMarginM && startM <= to + kJamMarginM && segs[i].GetSegment().IsRealSegment())
          {
            penalised->insert(segs[i].GetSegment());
            break;
          }
        }
      }
      break;
    }
    }
    if (penalised->empty())
      continue;
    Checkpoints checkpoints(m_checkpoints);
    checkpoints.SetPointFrom(a.GetPoly().Front());
    uint64_t const generation = m_routeOptionsGeneration;
    LOG(LINFO, ("PiMaps: looking for alternative", m_alternativeTry, "(", RecipeName(t.m_recipe), ") with penalty",
                t.m_penalty, "on", penalised->size(), "segments"));
    m_router->CalculateAlternative(checkpoints, m2::PointD::Zero(), std::move(penalised), t.m_penalty,
                                   [this, generation](std::shared_ptr<Route> route, RouterResultCode code)
                                   { OnAlternativeReady(generation, std::move(route), code); });
    return;
  }
}

bool RoutingSession::IsRoutePreview() const
{
  if (m_isFollowing || !m_route || !m_route->IsValid())
    return false;
  return m_state == SessionState::RouteNotStarted || m_state == SessionState::OnRoute ||
         m_state == SessionState::OffRoute;
}

void RoutingSession::OnAlternativeReady(uint64_t generation, std::shared_ptr<Route> route, RouterResultCode code)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (generation != m_routeOptionsGeneration)
  {
    LOG(LINFO, ("PiMaps: alternative dropped, generation", generation, "expected", m_routeOptionsGeneration));
    return;
  }
  if (!IsRoutePreview())
  {
    LOG(LINFO, ("PiMaps: alternative dropped, not in preview: state", m_state, "following", m_isFollowing));
    return;
  }
  if (m_routeOptions.empty())
  {
    LOG(LINFO, ("PiMaps: alternative dropped, no route options"));
    return;
  }
  if (code != RouterResultCode::NoError || !route || !route->IsValid())
  {
    LOG(LINFO, ("PiMaps: no alternative route,", code));
    return;
  }
  route->SetRoutingSettings(m_routingSettings);
  m_penaltyRoutes.push_back(route);
  if (AcceptAlternative(*route))
  {
    std::vector<SpeedGroup> base;
    for (auto const & s : route->GetRouteSegments())
      base.push_back(s.GetTraffic());
    m_routeOptions.push_back(MakeRouteOption(route, std::move(base)));
    LOG(LINFO, ("PiMaps: alternative", m_routeOptions.size() == 2 ? "B" : "C", "kept, route", route->GetRouteId(),
                "ETA", route->GetTotalTimeSec(), "s,", route->GetTotalDistanceMeters(), "m"));
    LabelRouteOptions();
    AutoSelectFastest();
    NotifyRouteOptions();
  }
  // The next kind of try, until there are B and C or the tries run out.
  if (m_routeOptions.size() < kMaxRouteOptions)
    RequestAlternative();
}

bool RoutingSession::AcceptAlternative(Route const & route) const
{
  double const fastest = m_routeOptions.front().m_route->GetTotalTimeSec();
  if (route.GetTotalTimeSec() > kMaxSlowerShare * fastest)
  {
    LOG(LINFO, ("PiMaps: alternative too slow:", route.GetTotalTimeSec(), "s against", fastest, "s"));
    return false;
  }
  for (auto const & s : route.GetRouteSegments())
  {
    if (s.GetTraffic() == SpeedGroup::TempBlock)
    {
      LOG(LINFO, ("PiMaps: alternative goes through a closure"));
      return false;
    }
  }
  for (auto const & option : m_routeOptions)
  {
    double const shared = SharedShare(route, RealSegments(*option.m_route));
    double const differentM = (1.0 - shared) * route.GetTotalDistanceMeters();
    bool const longDifference = shared < kMaxSharedShareLong && differentM >= kMinDifferentM;
    bool const faster = route.GetTotalTimeSec() + kFasterMinGainSec <= option.m_route->GetTotalTimeSec() &&
                        differentM >= kFasterMinDifferentM;
    if (shared >= kMaxSharedShare && !longDifference && !faster)
    {
      LOG(LINFO, ("PiMaps: alternative too similar:", shared, "shared,", static_cast<int>(differentM), "m apart"));
      return false;
    }
  }
  return true;
}

RoutingSession::RouteOption RoutingSession::MakeRouteOption(std::shared_ptr<Route> route,
                                                            std::vector<SpeedGroup> baseGroups) const
{
  RouteOption option;
  option.m_route = std::move(route);
  option.m_builtGroups = baseGroups;
  option.m_baseGroups = std::move(baseGroups);
  for (auto const & s : option.m_route->GetRouteSegments())
  {
    auto const types = s.GetRoadTypes();
    option.m_toll = option.m_toll || types.Has(RoutingOptions::Option::Toll);
    option.m_motorway = option.m_motorway || types.Has(RoutingOptions::Option::Motorway);
    option.m_ferry = option.m_ferry || types.Has(RoutingOptions::Option::Ferry);
  }
  UpdateRouteOption(option);
  return option;
}

void RoutingSession::UpdateRouteOption(RouteOption & option) const
{
  Route & route = *option.m_route;
  auto & segs = route.GetRouteSegments();
  option.m_timeSec = route.GetTotalTimeSec();
  option.m_lengthM = route.GetTotalDistanceMeters();
  if (option.m_baseGroups.size() != segs.size())
    return;
  // PiMaps (A2): map traffic that came after the route was built (the corridor) changes its time too.
  if (option.m_builtGroups.size() == segs.size())
  {
    double time = 0.0;
    double prev = 0.0;
    m2::PointD const start = route.GetPoly().Front();
    for (size_t i = 0; i < segs.size(); ++i)
    {
      double const segTime = std::max(0.0, segs[i].GetTimeFromBeginningSec() - prev);
      prev = segs[i].GetTimeFromBeginningSec();
      // PiMaps (A3): traffic beyond the full-traffic distance is not in the time (see WithinFullTraffic).
      if (FullTraffic(start, segs[i]))
        time += segTime * SpeedRatio(option.m_builtGroups[i]) / SpeedRatio(option.m_baseGroups[i]);
      else
        time += segTime;
    }
    option.m_timeSec = time;
  }
  // Google's groups replace the map traffic where they cover the route (it is the main source), except closures.
  auto const external = MatchSpansToRoute(route, option.m_spans);
  double delay = 0.0;
  double prevTime = 0.0;
  for (size_t i = 0; i < segs.size(); ++i)
  {
    SpeedGroup const base = option.m_baseGroups[i];
    double const segTime = std::max(0.0, segs[i].GetTimeFromBeginningSec() - prevTime);
    prevTime = segs[i].GetTimeFromBeginningSec();
    SpeedGroup group = base;
    if (external.size() == segs.size() && external[i] != SpeedGroup::Unknown && base != SpeedGroup::TempBlock)
      group = external[i];
    // Only the selected route is the session's; the others are drawn with their merged groups.
    if (option.m_route != m_route)
      segs[i].SetTraffic(group);
    if (IsDrawnSlowdown(group) && FullTraffic(route.GetPoly().Front(), segs[i]))
    {
      double const freeFlow = segTime * SpeedRatio(base);
      delay += freeFlow / SpeedRatio(group) - freeFlow;
    }
  }
  option.m_trafficDelaySec = delay;
}

bool RoutingSession::FullTraffic(m2::PointD const & from, RouteSegment const & seg) const
{
  // PiMaps (A3/A6): traffic counts in full within the full-traffic distance, and on persistent queues anywhere.
  return WithinFullTraffic(from, seg.GetJunction().GetPoint()) ||
         (m_numMwmIds && TrafficStash::IsPersistentNow(*m_numMwmIds, seg.GetSegment()));
}

void RoutingSession::ForgetFasterRoute()
{
  ++m_fasterCheckToken;
  m_fasterCheckRunning = false;
  m_fasterOffer.reset();
}

void RoutingSession::CheckFasterRoute()
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_isFollowing || m_state != SessionState::OnRoute || !m_route || !m_route->IsValid() || !m_router ||
      m_checkpoints.IsFinished() || m_fasterOffer)
    return;
  if (m_route->GetCurrentDistanceToEndMeters() < 1500.0)
    return;
  // PiMaps: not from a guessed position (tunnel estimate) or a coarse fix: dev-40 computed "gain -584 s" from a
  // fix 500 m off.
  if (m_estimatedPosition || m_lastFixAccuracyM > 40.0)
    return;
  auto const now = std::chrono::steady_clock::now();
  // A check that never came back (dropped by a re-plan) does not block the next one for long.
  if (m_fasterCheckRunning && now - m_fasterCheckStartedAt < std::chrono::minutes(1))
    return;
  m_fasterCheckRunning = true;
  m_fasterCheckStartedAt = now;
  uint64_t const token = ++m_fasterCheckToken;
  Checkpoints checkpoints(m_checkpoints);
  checkpoints.SetPointFrom(m_lastGoodPosition);
  m_router->CalculateAlternative(checkpoints, m2::PointD::Zero(), std::make_shared<std::unordered_set<Segment>>(),
                                 1.0 /* no penalty */,
                                 [this, token](std::shared_ptr<Route> route, RouterResultCode code)
                                 { OnFasterCandidate(token, std::move(route), code); });
}

void RoutingSession::OnFasterCandidate(uint64_t token, std::shared_ptr<Route> route, RouterResultCode code)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (token != m_fasterCheckToken)
    return;
  m_fasterCheckRunning = false;
  if (code != RouterResultCode::NoError || !route || !route->IsValid() || !m_route || !m_route->IsValid() ||
      !m_isFollowing)
    return;
  auto const & segs = m_route->GetRouteSegments();
  if (m_freeFlowTimeSec.size() != segs.size())
    return;

  // The rest of the current route with the traffic known now (same rules as the delay shown).
  double const passedM = m_route->GetCurrentDistanceFromBeginMeters();
  m2::PointD const here = m_route->GetFollowedPolyline().GetCurrentIter().m_pt;
  size_t const first = FirstSegmentAhead(passedM);
  double remaining = 0.0;
  std::unordered_set<Segment> ahead;
  for (size_t i = first; i < segs.size(); ++i)
  {
    double t = m_freeFlowTimeSec[i];
    if (FullTraffic(here, segs[i]))
      t /= SpeedRatio(segs[i].GetTraffic());
    double const segEnd = segs[i].GetDistFromBeginningMeters();
    double const segStart = i > 0 ? segs[i - 1].GetDistFromBeginningMeters() : 0.0;
    if (segEnd - segStart > 0.0 && passedM > segStart)
      t *= (segEnd - passedM) / (segEnd - segStart);
    remaining += t;
    if (segs[i].GetSegment().IsRealSegment())
      ahead.insert(segs[i].GetSegment());
  }

  FasterRouteDecider::Candidate candidate;
  candidate.m_remainingSec = remaining;
  candidate.m_gainSec = remaining - route->GetTotalTimeSec();
  auto const & cand = route->GetRouteSegments();
  std::unordered_set<Segment> candidateSet;
  for (size_t i = 0; i < cand.size(); ++i)
  {
    double const len = SegmentLengthM(cand, i);
    candidate.m_segments.emplace_back(cand[i].GetSegment(), len);
    candidateSet.insert(cand[i].GetSegment());
    if (cand[i].GetSegment().IsRealSegment() && ahead.count(cand[i].GetSegment()) == 0)
      candidate.m_differentM += len;
  }

  auto const now = std::chrono::steady_clock::now();
  if (!m_fasterDecider.ShouldOffer(candidate, now))
  {
    LOG(LINFO, ("PiMaps: faster route not worth asking: gain", static_cast<int>(candidate.m_gainSec), "s of",
                static_cast<int>(remaining), "s left,", static_cast<int>(candidate.m_differentM), "m different"));
    return;
  }

  // The reason: the longest slow stretch ahead (within full traffic) that the faster route leaves out.
  FasterRouteOffer offer;
  offer.m_id = ++m_fasterOfferId;
  offer.m_gainSec = candidate.m_gainSec;
  double bestLen = 0.0;
  double curLen = 0.0;
  std::map<std::string, double> curNames;
  std::map<std::string, double> bestNames;
  auto const closeStretch = [&]()
  {
    if (curLen > bestLen)
    {
      bestLen = curLen;
      bestNames = curNames;
    }
    curLen = 0.0;
    curNames.clear();
  };
  for (size_t i = first; i < segs.size(); ++i)
  {
    bool const avoidedJam = IsDrawnSlowdown(segs[i].GetTraffic()) && candidateSet.count(segs[i].GetSegment()) == 0 &&
                            FullTraffic(here, segs[i]);
    if (!avoidedJam)
    {
      closeStretch();
      continue;
    }
    double const len = SegmentLengthM(segs, i);
    curLen += len;
    auto const & name = segs[i].GetRoadNameInfo();
    std::string const road = !name.m_ref.empty() ? name.m_ref : name.m_name;
    if (!road.empty())
      curNames[road] += len;
  }
  closeStretch();
  offer.m_jamLengthM = bestLen;
  double bestRoadLen = 0.0;
  for (auto const & [road, len] : bestNames)
  {
    if (len > bestRoadLen)
    {
      bestRoadLen = len;
      offer.m_road = road;
    }
  }
  LOG(LINFO, ("PiMaps: faster route found:", static_cast<int>(offer.m_gainSec), "s earlier, queue avoided",
              static_cast<int>(bestLen), "m", offer.m_road.empty() ? "" : "(road named)"));
  m_fasterCandidate = std::move(candidate);
  m_fasterOffer = std::move(offer);
}

void RoutingSession::AnswerFasterRoute(bool accept)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!m_fasterOffer)
    return;
  LOG(LINFO, ("PiMaps: faster route", accept ? "accepted" : "declined or expired"));
  if (!accept)
    m_fasterDecider.Declined(m_fasterCandidate, std::chrono::steady_clock::now());
  m_fasterOffer.reset();
  if (accept)
    RebuildRouteForTraffic(false /* throttled */);
}

void RoutingSession::LabelRouteOptions()
{
  if (m_routeOptions.empty())
    return;
  for (auto & option : m_routeOptions)
    option.m_labels = 0;
  auto const minBy = [this](auto && key)
  {
    size_t best = 0;
    for (size_t i = 1; i < m_routeOptions.size(); ++i)
      if (key(m_routeOptions[i]) < key(m_routeOptions[best]))
        best = i;
    return best;
  };
  size_t const fastest = minBy([](RouteOption const & o) { return o.m_timeSec; });
  m_routeOptions[fastest].m_labels |= RouteOption::kFastest;

  size_t const lessTraffic = minBy([](RouteOption const & o) { return o.m_trafficDelaySec; });
  if (lessTraffic != fastest && m_routeOptions[lessTraffic].m_trafficDelaySec <=
                                    m_routeOptions[fastest].m_trafficDelaySec - kLessTrafficMinGainSec)
    m_routeOptions[lessTraffic].m_labels |= RouteOption::kLessTraffic;

  size_t const shortest = minBy([](RouteOption const & o) { return o.m_lengthM; });
  if (m_routeOptions[shortest].m_labels == 0 &&
      m_routeOptions[shortest].m_lengthM <= kShorterMinShare * m_routeOptions[fastest].m_lengthM)
    m_routeOptions[shortest].m_labels |= RouteOption::kShortest;
}

void RoutingSession::AutoSelectFastest()
{
  // PiMaps: "Start" right away must go with the fastest route, not with A just because it came first. The cards
  // keep their order; only the selection moves. A choice of the user is never overridden.
  if (m_userPickedRouteOption || m_routeOptionsHeld || m_routeOptions.size() < 2)
    return;
  for (size_t i = 0; i < m_routeOptions.size(); ++i)
  {
    if ((m_routeOptions[i].m_labels & RouteOption::kFastest) != 0)
    {
      if (i != m_selectedRouteOption)
        SelectRouteOption(i, false /* byUser */);
      return;
    }
  }
}

void RoutingSession::SetRouteOptionsHeld(bool held)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (m_routeOptionsHeld == held)
    return;
  m_routeOptionsHeld = held;
  if (!held)
    AutoSelectFastest();
}

void RoutingSession::NotifyRouteOptions() const
{
  if (m_routeOptionsChangedFn)
    m_routeOptionsChangedFn();
}

void RoutingSession::ClearRouteOptions()
{
  ++m_routeOptionsGeneration;
  ++m_routeOptionsGateToken;
  if (m_router)
    m_router->CancelAlternative();
  bool const had = m_routeOptions.size() > 1;
  m_routeOptions.clear();
  m_penaltyRoutes.clear();
  m_alternativeTry = 0;
  m_selectedRouteOption = 0;
  m_userPickedRouteOption = false;
  if (had)
    NotifyRouteOptions();
}

void RoutingSession::DropRouteOptions()
{
  if (m_routeOptions.empty() && !m_wantRouteOptions)
    return;
  m_wantRouteOptions = false;
  ++m_routeOptionsGeneration;
  m_router->CancelAlternative();
  bool const had = m_routeOptions.size() > 1;
  m_routeOptions.clear();
  m_penaltyRoutes.clear();
  m_alternativeTry = 0;
  m_selectedRouteOption = 0;
  m_userPickedRouteOption = false;
  if (had)
    NotifyRouteOptions();
}

bool RoutingSession::SelectRouteOption(size_t index, bool byUser)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!IsRoutePreview() || index >= m_routeOptions.size())
    return false;
  if (byUser)
    m_userPickedRouteOption = true;
  if (index == m_selectedRouteOption)
    return true;
  // The route given up keeps Google's spans of its own and is drawn as an alternative again.
  auto & previous = m_routeOptions[m_selectedRouteOption];
  previous.m_spans = m_externalSpans;
  auto & chosen = m_routeOptions[index];
  m_selectedRouteOption = index;
  m_externalSpans = chosen.m_spans;
  m_externalPrimary = !m_externalSpans.empty();
  SetPreviewRoute(chosen.m_route, chosen.m_baseGroups);
  UpdateRouteOption(previous);
  m_router->UseAlternative(chosen.m_route->GetRouteId());
  LOG(LINFO, ("PiMaps: route option", index, byUser ? "selected by the user" : "selected as the fastest", ", route",
              chosen.m_route->GetRouteId()));
  NotifyRouteOptions();
  return true;
}

void RoutingSession::SetPreviewRoute(std::shared_ptr<Route> const & route, std::vector<SpeedGroup> const & baseGroups)
{
  // The segments get back the map traffic they were built with; the session adds the outside source on top.
  auto & segs = route->GetRouteSegments();
  for (size_t i = 0; i < segs.size() && i < baseGroups.size(); ++i)
    segs[i].SetTraffic(baseGroups[i]);
  RemoveRoute();
  m_route = route;
  UpdateFreeFlowTimes();
  m_baseGroups = baseGroups;
  m_closureScanIdx = 0;
  UpdateExternalGroups();
  ApplyTrafficGroups();
  m_speedCameraManager.Reset();
  m_speedCameraManager.SetRoute(m_route);
}

void RoutingSession::SetRouteOptionTraffic(size_t index, std::vector<ExternalTrafficSpan> && spans)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ());
  if (!IsRoutePreview() || index >= m_routeOptions.size())
    return;
  if (index == m_selectedRouteOption)
  {
    m_routeOptions[index].m_spans = spans;
    SetExternalTraffic(std::move(spans), true /* primary */);
  }
  else
  {
    // What Google says about this alternative counts for every later calculation too.
    LearnExternal(*m_routeOptions[index].m_route, MatchSpansToRoute(*m_routeOptions[index].m_route, spans));
    PublishExternalGroups();
    m_routeOptions[index].m_spans = std::move(spans);
  }
  UpdateRouteOption(m_routeOptions[index]);
  LabelRouteOptions();
  AutoSelectFastest();
  NotifyRouteOptions();
}
}  // namespace routing
