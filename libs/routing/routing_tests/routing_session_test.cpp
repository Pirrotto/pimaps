#include "testing/testing.hpp"

#include "routing/routing_tests/tools.hpp"

#include "routing/absent_regions_finder.hpp"
#include "routing/following_info.hpp"
#include "routing/route.hpp"
#include "routing/router.hpp"
#include "routing/routing_callbacks.hpp"
#include "routing/routing_helpers.hpp"
#include "routing/pimaps_faster_route.hpp"
#include "routing/routing_session.hpp"
#include "routing/routing_settings.hpp"
#include "routing/vehicle_mask.hpp"
#include "routing/traffic_stash.hpp"

#include "platform/location.hpp"

#include "geometry/distance_on_sphere.hpp"
#include "geometry/mercator.hpp"
#include "geometry/point2d.hpp"
#include "geometry/point_with_altitude.hpp"

#include "base/logging.hpp"
#include "base/math.hpp"

#include "traffic/speed_groups.hpp"
#include "traffic/traffic_cache.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <initializer_list>
#include <limits>
#include <memory>
#include <mutex>
#include <optional>
#include <string>
#include <thread>
#include <vector>

namespace routing_session_test
{
using namespace routing;
using namespace std;

using chrono::seconds;
using chrono::steady_clock;

vector<m2::PointD> kTestRoute = {{0., 1.}, {0., 1.}, {0., 3.}, {0., 4.}};
vector<Segment> const kTestSegments = {{0, 0, 0, true}, {0, 0, 1, true}, {0, 0, 2, true}};
vector<turns::TurnItem> const kTestTurnsReachOnly = {turns::TurnItem(1, turns::CarDirection::None),
                                                     turns::TurnItem(2, turns::CarDirection::None),
                                                     turns::TurnItem(3, turns::CarDirection::ReachedYourDestination)};
vector<turns::TurnItem> const kTestTurns = {turns::TurnItem(1, turns::CarDirection::None),
                                            turns::TurnItem(2, turns::CarDirection::TurnLeft),
                                            turns::TurnItem(3, turns::CarDirection::ReachedYourDestination)};
vector<double> const kTestTimes = {5.0, 10.0, 15.0};
auto const kRouteBuildingMaxDuration = seconds(30);

void FillSubroutesInfo(Route & route, vector<turns::TurnItem> const & turns = kTestTurnsReachOnly,
                       vector<RouteSegment::RoadNameInfo> const & names = {});

UNIT_TEST(FollowingInfoProvidesRoadShieldsForUnannotatedLink)
{
  auto route = make_shared<Route>("dummy", kTestRoute.begin(), kTestRoute.end(), 0 /* route id */);
  vector<RouteSegment::RoadNameInfo> names(kTestSegments.size());
  names.back() = RouteSegment::RoadNameInfo("Storoveien", "150;Ring 3", "", "", "", true);
  names.back().m_highwayClass = ftypes::HighwayClass::Trunk;
  FillSubroutesInfo(*route, kTestTurns, names);

  RoutingSession session;
  session.AssignRouteForTesting(std::move(route), RouterResultCode::NoError);

  FollowingInfo info;
  session.GetRouteFollowingInfo(info);

  TEST_EQUAL(info.m_nextStreetName, "Storoveien", ());
  TEST_EQUAL(info.m_nextStreetShields.m_targetRoadShields.size(), 2, ());
  TEST_EQUAL(info.m_nextStreetShields.m_targetRoadShields[0].m_name, "150", ());
  TEST_EQUAL(info.m_nextStreetShields.m_targetRoadShields[1].m_name, "Ring 3", ());
}

// Simple router. It returns route given to him on creation.
class DummyRouter : public IRouter
{
private:
  Route m_route;
  RouterResultCode m_code;
  size_t & m_buildCount;

public:
  DummyRouter(Route & route, RouterResultCode code, size_t & buildCounter)
    : m_route(route)
    , m_code(code)
    , m_buildCount(buildCounter)
  {}

  string GetName() const override { return "dummy"; }
  void ClearState() override {}
  void SetGuides(GuidesTracks && /* guides */) override {}

  RouterResultCode CalculateRoute(Checkpoints const & /* checkpoints */, m2::PointD const & /* startDirection */,
                                  bool /* adjust */, RouterDelegate const & /* delegate */, Route & route) override
  {
    ++m_buildCount;
    route = m_route;
    return m_code;
  }

  bool FindClosestProjectionToRoad(m2::PointD const & point, m2::PointD const & direction, double radius,
                                   EdgeProj & proj) override
  {
    return false;
  }
};

// Router which every next call of CalculateRoute() method return different return codes.
class ReturnCodesRouter : public IRouter
{
public:
  ReturnCodesRouter(initializer_list<RouterResultCode> const & returnCodes, vector<m2::PointD> const & route)
    : m_returnCodes(returnCodes)
    , m_route(route)
  {}

  // IRouter overrides:
  string GetName() const override { return "return codes router"; }
  void ClearState() override {}
  void SetGuides(GuidesTracks && /* guides */) override {}

  RouterResultCode CalculateRoute(Checkpoints const & /* checkpoints */, m2::PointD const & /* startDirection */,
                                  bool /* adjust */, RouterDelegate const & /* delegate */, Route & route) override
  {
    TEST_LESS(m_returnCodesIdx, m_returnCodes.size(), ());
    route = Route(GetName(), m_route.begin(), m_route.end(), 0 /* route id */);
    FillSubroutesInfo(route);
    return m_returnCodes[m_returnCodesIdx++];
  }

  bool FindClosestProjectionToRoad(m2::PointD const & point, m2::PointD const & direction, double radius,
                                   EdgeProj & proj) override
  {
    return false;
  }

private:
  vector<RouterResultCode> m_returnCodes;
  vector<m2::PointD> m_route;
  size_t m_returnCodesIdx = 0;
};

class TimedSignal
{
public:
  TimedSignal() : m_flag(false) {}
  void Signal()
  {
    lock_guard<mutex> guard(m_waitingMutex);
    m_flag = true;
    m_cv.notify_one();
  }

  bool WaitUntil(steady_clock::time_point const & time)
  {
    unique_lock<mutex> lock(m_waitingMutex);
    m_cv.wait_until(lock, time, [this, &time] { return m_flag || steady_clock::now() > time; });
    return m_flag;
  }

private:
  mutex m_waitingMutex;
  condition_variable m_cv;
  bool m_flag;
};

/// \brief This class is developed to test callback on RoutingSession::m_state changing.
/// An new instance of the class should be constructed for every new test.
class SessionStateTest
{
public:
  SessionStateTest(initializer_list<SessionState> expectedStates, RoutingSession & routingSession)
    : m_expectedStates(expectedStates)
    , m_session(routingSession)
  {
    for (size_t i = 1; i < expectedStates.size(); ++i)
    {
      // Note. Change session state callback is called only if the state is change.
      if (m_expectedStates[i - 1] != m_expectedStates[i])
        ++m_expectedNumberOfStateChanging;
    }

    TimedSignal timedSignal;
    GetPlatform().RunTask(Platform::Thread::Gui, [this, &timedSignal]()
    {
      m_session.SetChangeSessionStateCallback([this](SessionState previous, SessionState current)
      { TestChangeSessionStateCallbackCall(previous, current); });
      timedSignal.Signal();
    });
    TEST(timedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Callback is not set."));
  }

  ~SessionStateTest()
  {
    TEST_EQUAL(m_numberOfTestCalls, m_expectedNumberOfStateChanging,
               ("Wrong number of calls of SetState() callback.", m_expectedStates));
    TimedSignal timedSignal;
    GetPlatform().RunTask(Platform::Thread::Gui, [this, &timedSignal]()
    {
      m_session.SetChangeSessionStateCallback(nullptr);
      timedSignal.Signal();
    });
    TEST(timedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Callback is not set."));
  }

private:
  void TestChangeSessionStateCallbackCall(SessionState previous, SessionState current)
  {
    TEST_LESS(m_numberOfTestCalls + 1, m_expectedStates.size(),
              ("Too many calls of the method. previous:", previous, ", current:", current));
    TEST_EQUAL(previous, m_expectedStates[m_numberOfTestCalls], (previous, current));
    TEST_EQUAL(current, m_expectedStates[m_numberOfTestCalls + 1], (previous, current));

    ++m_numberOfTestCalls;
  }

  size_t m_numberOfTestCalls = 0;
  vector<SessionState> const m_expectedStates;
  size_t m_expectedNumberOfStateChanging = 0;
  RoutingSession & m_session;
};

void FillSubroutesInfo(Route & route, vector<turns::TurnItem> const & turns /* = kTestTurnsReachOnly */,
                       vector<RouteSegment::RoadNameInfo> const & names /* = {} */)
{
  vector<geometry::PointWithAltitude> junctions;
  for (auto const & point : kTestRoute)
    junctions.emplace_back(point, geometry::kDefaultAltitudeMeters);

  vector<RouteSegment> segmentInfo;
  RouteSegmentsFrom(kTestSegments, kTestRoute, turns, names, segmentInfo);
  FillSegmentInfo(kTestTimes, segmentInfo);
  route.SetRouteSegments(std::move(segmentInfo));
  route.SetSubroteAttrs(vector<Route::SubrouteAttrs>(
      {Route::SubrouteAttrs(junctions.front(), junctions.back(), 0, kTestSegments.size())}));
}

void TestMovingByUpdatingLat(SessionStateTest const & sessionState, vector<double> const & lats,
                             location::GpsInfo const & info, RoutingSession & session)
{
  location::GpsInfo uptInfo(info);
  TimedSignal signal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&session, &signal, &lats, &uptInfo]()
  {
    for (auto const lat : lats)
    {
      uptInfo.m_latitude = lat;
      session.OnLocationPositionChanged(uptInfo);
    }

    signal.Signal();
  });
  TEST(signal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Along route moving timeout."));
}

void TestLeavingRoute(RoutingSession & session, location::GpsInfo const & info)
{
  vector<double> const latitudes = {0.0,    -0.001, -0.002, -0.003, -0.004, -0.005,
                                    -0.006, -0.007, -0.008, -0.009, -0.01,  -0.011};
  SessionStateTest sessionStateTest({SessionState::OnRoute, SessionState::RouteNeedsRebuild}, session);
  TestMovingByUpdatingLat(sessionStateTest, latitudes, info, session);
}

UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestRouteBuilding)
{
  // Multithreading synchronization note. |counter| and |session| are constructed on the main thread,
  // then used on gui thread and then if timeout in timedSignal.WaitUntil() is not reached,
  // |counter| is used again.
  TimedSignal timedSignal;
  size_t counter = 0;

  GetPlatform().RunTask(Platform::Thread::Gui, [&timedSignal, &counter, this]()
  {
    InitRoutingSession();
    Route masterRoute("dummy", kTestRoute.begin(), kTestRoute.end(), 0 /* route id */);

    unique_ptr<DummyRouter> router = make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, counter);
    m_session->SetRouter(std::move(router), nullptr);
    m_session->SetRoutingCallbacks([&timedSignal](Route const &, RouterResultCode)
    {
      LOG(LINFO, ("Ready"));
      timedSignal.Signal();
    }, nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout);
  });

  // Manual check of the routeBuilding mutex to avoid spurious results.
  TEST(timedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  TEST_EQUAL(counter, 1, ());
}

// Test on route rebuilding when current position moving from the route. Each next position
// is farther from the route then previous one.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestRouteRebuildingMovingAway)
{
  location::GpsInfo info;
  size_t counter = 0;

  TimedSignal alongTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&alongTimedSignal, this, &counter]()
  {
    InitRoutingSession();
    Route masterRoute("dummy", kTestRoute.begin(), kTestRoute.end(), 0 /* route id */);
    FillSubroutesInfo(masterRoute);

    unique_ptr<DummyRouter> router = make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, counter);
    m_session->SetRouter(std::move(router), nullptr);

    // Go along the route.
    m_session->SetRoutingCallbacks([&alongTimedSignal](Route const &, RouterResultCode) { alongTimedSignal.Signal(); },
                                   nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */,
                                   nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()),
                          RouterDelegate::RouterDelegate::kNoTimeout);
  });
  TEST(alongTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  TEST_EQUAL(counter, 1, ());

  {
    SessionStateTest sessionStateTest({SessionState::RouteNotStarted, SessionState::OnRoute,
                                       SessionState::RouteBuilding, SessionState::RouteNotStarted},
                                      *m_session);
    TimedSignal oppositeTimedSignal;
    GetPlatform().RunTask(Platform::Thread::Gui, [&oppositeTimedSignal, &info, this]()
    {
      info.m_horizontalAccuracy = 0.01;
      info.m_verticalAccuracy = 0.01;
      info.m_longitude = 0.;
      info.m_latitude = 1.;
      SessionState code = SessionState::NoValidRoute;

      {
        while (info.m_latitude < kTestRoute.back().y)
        {
          code = m_session->OnLocationPositionChanged(info);
          TEST_EQUAL(code, SessionState::OnRoute, ());
          info.m_latitude += 0.01;
        }
      }

      // Rebuild route and go in opposite direction. So initiate a route rebuilding flag.
      m_session->SetRoutingCallbacks([&oppositeTimedSignal](Route const &, RouterResultCode)
      { oppositeTimedSignal.Signal(); }, nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */,
                                     nullptr /* removeRouteCallback */);
      {
        m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout);
      }
    });
    TEST(oppositeTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  }

  // Going away from route to set rebuilding flag.
  TimedSignal checkTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&checkTimedSignal, &info, this]()
  {
    info.m_longitude = 0.;
    info.m_latitude = 1.;
    info.m_speed = measurement_utils::KmphToMps(60);
    SessionState code = SessionState::NoValidRoute;
    for (size_t i = 0; i < 10; ++i)
    {
      code = m_session->OnLocationPositionChanged(info);
      info.m_latitude -= 0.1;
    }
    TEST_EQUAL(code, SessionState::RouteNeedsRebuild, ());
    checkTimedSignal.Signal();
  });
  TEST(checkTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not rebuilt."));
}

// Test on route rebuilding when current position moving to the route starting far from the route.
// Each next position is closer to the route then previous one but is not covered by route matching passage.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestRouteRebuildingMovingToRoute)
{
  location::GpsInfo info;
  size_t counter = 0;

  TimedSignal alongTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&alongTimedSignal, this, &counter]()
  {
    InitRoutingSession();
    Route masterRoute("dummy", kTestRoute.begin(), kTestRoute.end(), 0 /* route id */);
    FillSubroutesInfo(masterRoute);

    unique_ptr<DummyRouter> router = make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, counter);
    m_session->SetRouter(std::move(router), nullptr);

    m_session->SetRoutingCallbacks([&alongTimedSignal](Route const &, RouterResultCode) { alongTimedSignal.Signal(); },
                                   nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */,
                                   nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout);
  });
  TEST(alongTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  TEST_EQUAL(counter, 1, ());

  // Going starting far from the route and moving to the route but rebuild flag still is set.
  {
    SessionStateTest sessionStateTest({SessionState::RouteNotStarted, SessionState::RouteNeedsRebuild}, *m_session);
    TimedSignal checkTimedSignalAway;
    GetPlatform().RunTask(Platform::Thread::Gui, [&checkTimedSignalAway, &info, this]()
    {
      info.m_longitude = 0.0;
      info.m_latitude = 0.0;
      info.m_speed = measurement_utils::KmphToMps(60);
      SessionState code = SessionState::NoValidRoute;
      {
        for (size_t i = 0; i < 8; ++i)
        {
          code = m_session->OnLocationPositionChanged(info);
          info.m_latitude += 0.1;
        }
      }
      TEST_EQUAL(code, SessionState::RouteNeedsRebuild, ());
      checkTimedSignalAway.Signal();
    });
    TEST(checkTimedSignalAway.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not rebuilt."));
  }
}

UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestFollowRouteFlagPersistence)
{
  location::GpsInfo info;
  size_t counter = 0;

  TimedSignal alongTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&alongTimedSignal, this, &counter]()
  {
    InitRoutingSession();
    Route masterRoute("dummy", kTestRoute.begin(), kTestRoute.end(), 0 /* route id */);
    FillSubroutesInfo(masterRoute, kTestTurns);
    unique_ptr<DummyRouter> router = make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, counter);
    m_session->SetRouter(std::move(router), nullptr);

    // Go along the route.
    m_session->SetRoutingCallbacks([&alongTimedSignal](Route const &, RouterResultCode) { alongTimedSignal.Signal(); },
                                   nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */,
                                   nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout);
  });
  TEST(alongTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  TEST_EQUAL(m_onNewTurnCallbackCounter, 0, ());

  TimedSignal oppositeTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&oppositeTimedSignal, &info, this, &counter]()
  {
    TEST(!m_session->IsFollowing(), ());
    m_session->EnableFollowMode();
    TEST(m_session->IsFollowing(), ());

    info.m_horizontalAccuracy = 0.01;
    info.m_verticalAccuracy = 0.01;
    info.m_longitude = 0.;
    info.m_latitude = 1.;
    while (info.m_latitude < kTestRoute.back().y)
    {
      m_session->OnLocationPositionChanged(info);
      TEST(m_session->IsOnRoute(), ());
      TEST(m_session->IsFollowing(), ());
      info.m_latitude += 0.01;
    }
    TEST_EQUAL(counter, 1, ());

    // Rebuild route and go in opposite direction. So initiate a route rebuilding flag.
    m_session->SetRoutingCallbacks([&oppositeTimedSignal](Route const &, RouterResultCode)
    { oppositeTimedSignal.Signal(); }, nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */,
                                   nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout);
  });
  TEST(oppositeTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  TEST_EQUAL(m_onNewTurnCallbackCounter, 1, ());

  TimedSignal rebuildTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&rebuildTimedSignal, &info, this]
  {
    // Manual route building resets the following flag.
    TEST(!m_session->IsFollowing(), ());
    m_session->EnableFollowMode();
    TEST(m_session->IsFollowing(), ());
    info.m_longitude = 0.;
    info.m_latitude = 1.;
    info.m_speed = measurement_utils::KmphToMps(60);
    SessionState code = SessionState::NoValidRoute;
    for (size_t i = 0; i < 10; ++i)
    {
      code = m_session->OnLocationPositionChanged(info);
      info.m_latitude -= 0.1;
    }
    TEST_EQUAL(code, SessionState::RouteNeedsRebuild, ());
    TEST(m_session->IsFollowing(), ());

    m_session->RebuildRoute(kTestRoute.front(), [&rebuildTimedSignal](Route const &, RouterResultCode)
    { rebuildTimedSignal.Signal(); }, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */,
                            RouterDelegate::kNoTimeout, SessionState::RouteBuilding, false /* adjust */);
  });
  TEST(rebuildTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  TEST_EQUAL(m_onNewTurnCallbackCounter, 1, ());

  TimedSignal checkTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&checkTimedSignal, this]
  {
    TEST(m_session->IsFollowing(), ());
    checkTimedSignal.Signal();
  });
  TEST(checkTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route checking timeout."));
  TEST_EQUAL(m_onNewTurnCallbackCounter, 1, ());
}

UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestFollowingTurnIdentityAdvancesWhenLocationSkipsTurnSegment)
{
  vector<m2::PointD> const routePoints =
      {{0.0, 0.0}, {0.0, 0.01}, {0.0, 0.02}, {0.0, 0.03}, {0.0, 0.04}, {0.0, 0.05}};
  vector<turns::TurnItem> const turns = {
      {1, turns::CarDirection::None},
      {2, turns::CarDirection::None},
      {3, turns::CarDirection::TurnLeft},
      {4, turns::CarDirection::TurnRight},
      {5, turns::CarDirection::ReachedYourDestination}};

  TimedSignal routeBuiltSignal;
  size_t buildCounter = 0;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();

    Route masterRoute("dummy", routePoints.begin(), routePoints.end(), 73 /* route id */);
    vector<RouteSegment> routeSegments;
    RouteSegmentsFrom({}, routePoints, turns, {}, routeSegments);
    FillSegmentInfo({1.0, 2.0, 3.0, 4.0, 5.0}, routeSegments);
    masterRoute.SetRouteSegments(std::move(routeSegments));
    masterRoute.SetSubroteAttrs(vector<Route::SubrouteAttrs>{Route::SubrouteAttrs(
        geometry::PointWithAltitude(routePoints.front(), geometry::kDefaultAltitudeMeters),
        geometry::PointWithAltitude(routePoints.back(), geometry::kDefaultAltitudeMeters), 0,
        routePoints.size() - 1)});

    m_session->SetRouter(make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, buildCounter), nullptr);
    m_session->SetRoutingCallbacks(
        [&routeBuiltSignal](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); },
        nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(routePoints.front(), routePoints.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  FollowingInfo beforeTurn;
  FollowingInfo afterTurn;
  TimedSignal turnPassedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    TEST(m_session->EnableFollowMode(), ());

    location::GpsInfo info;
    info.m_latitude = mercator::YToLat(0.001);
    info.m_longitude = mercator::XToLon(0.0);
    info.m_horizontalAccuracy = 2.0;
    info.m_speed = 10.0;
    m_session->OnLocationPositionChanged(info);
    m_session->GetRouteFollowingInfo(beforeTurn);

    info.m_latitude = mercator::YToLat(0.039);
    m_session->OnLocationPositionChanged(info);
    m_session->GetRouteFollowingInfo(afterTurn);
    turnPassedSignal.Signal();
  });
  TEST(turnPassedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Turn was not passed."));

  TEST_EQUAL(beforeTurn.m_routeId, 73, ());
  TEST_EQUAL(beforeTurn.m_turnIndex, 3, ());
  TEST_EQUAL(beforeTurn.m_turn, turns::CarDirection::TurnLeft, ());
  TEST_EQUAL(afterTurn.m_routeId, 73, ());
  TEST_EQUAL(afterTurn.m_turnIndex, 4, ());
  TEST_EQUAL(afterTurn.m_turn, turns::CarDirection::TurnRight, ());
}

UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestRoundaboutEntranceUsesExitRoadInfo)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0},   {0.0, 0.0},   {0.0, 0.001},
                                           {0.0, 0.002}, {0.0, 0.003}, {0.0, 0.004},
                                           {0.0, 0.005}};
  vector<turns::TurnItem> const turns = {
      {1, turns::CarDirection::None},
      {2, turns::CarDirection::EnterRoundAbout, 3},
      {3, turns::CarDirection::None},
      {4, turns::CarDirection::LeaveRoundAbout, 3},
      {5, turns::CarDirection::None},
      {6, turns::CarDirection::ReachedYourDestination}};
  vector<RouteSegment::RoadNameInfo> const names = {
      {"Incoming Road"},
      {"Incoming Road"},
      {"Sinsenkrysset"},
      {"Sinsenkrysset"},
      {"Ring 3", "150", "67", "E6", "Smestad", true},
      {"Ring 3"}};

  TimedSignal routeBuiltSignal;
  size_t buildCounter = 0;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();

    Route masterRoute("dummy", routePoints.begin(), routePoints.end(), 0 /* route id */);
    vector<RouteSegment> routeSegments;
    RouteSegmentsFrom({}, routePoints, turns, names, routeSegments);
    FillSegmentInfo({1.0, 2.0, 3.0, 4.0, 5.0, 6.0}, routeSegments);
    masterRoute.SetRouteSegments(std::move(routeSegments));
    masterRoute.SetSubroteAttrs(vector<Route::SubrouteAttrs>{Route::SubrouteAttrs(
        geometry::PointWithAltitude(routePoints.front(), geometry::kDefaultAltitudeMeters),
        geometry::PointWithAltitude(routePoints.back(), geometry::kDefaultAltitudeMeters), 0,
        routePoints.size() - 1)});

    m_session->SetRouter(make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, buildCounter), nullptr);
    m_session->SetRoutingCallbacks(
        [&routeBuiltSignal](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); },
        nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(routePoints.front(), routePoints.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  FollowingInfo followingInfoInCallback;
  bool callbackCalled = false;
  TimedSignal turnPassedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    TEST(m_session->EnableFollowMode(), ());
    m_session->SetTurnNotificationsUnits(measurement_utils::Units::Metric);

    location::GpsInfo info;
    info.m_latitude = mercator::YToLat(0.0009);
    info.m_longitude = mercator::XToLon(0.0);
    info.m_horizontalAccuracy = 2.0;
    info.m_speed = 10.0;
    m_session->OnLocationPositionChanged(info);

    vector<string> notifications;
    m_session->GenerateNotifications(notifications, false /* announceStreets */);

    FollowingInfo beforeEntrance;
    m_session->GetRouteFollowingInfo(beforeEntrance);
    TEST_EQUAL(beforeEntrance.m_turn, turns::CarDirection::EnterRoundAbout, ());
    TEST_EQUAL(beforeEntrance.m_currentStep, 1, ());
    TEST_EQUAL(beforeEntrance.m_nextStreetName, "Sinsenkrysset", ());
    TEST_EQUAL(beforeEntrance.m_nextRoadInfo.m_name, "Ring 3", ());
    TEST_EQUAL(beforeEntrance.m_nextRoadInfo.m_ref, "150", ());
    TEST_EQUAL(beforeEntrance.m_nextRoadInfo.m_junctionRef, "67", ());
    TEST_EQUAL(beforeEntrance.m_nextRoadInfo.m_destinationRef, "E6", ());
    TEST_EQUAL(beforeEntrance.m_nextRoadInfo.m_destination, "Smestad", ());
    TEST(beforeEntrance.m_nextRoadInfo.m_isLink, ());

    followingInfoInCallback = beforeEntrance;

    m_session->SetOnNewTurnCallback([&, this]()
    {
      callbackCalled = true;
      m_session->GetRouteFollowingInfo(followingInfoInCallback);
    });

    info.m_latitude = mercator::YToLat(0.0011);
    m_session->OnLocationPositionChanged(info);
    turnPassedSignal.Signal();
  });
  TEST(turnPassedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Turn was not passed."));

  TEST(callbackCalled, ());
  TEST_EQUAL(followingInfoInCallback.m_turn, turns::CarDirection::LeaveRoundAbout, ());
  TEST_EQUAL(followingInfoInCallback.m_currentStep, 1, ());
  TEST_EQUAL(followingInfoInCallback.m_nextRoadInfo.m_name, "Ring 3", ());
  TEST_EQUAL(followingInfoInCallback.m_nextRoadInfo.m_junctionRef, "67", ());
  TEST_EQUAL(followingInfoInCallback.m_nextRoadInfo.m_destination, "Smestad", ());
}

UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestFollowingInfoReferencesRouteSteps)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0},   {0.0, 0.0},   {0.0, 0.001}, {0.0, 0.002},
                                           {0.0, 0.003}, {0.0, 0.004}, {0.0, 0.005}, {0.0, 0.010}};
  vector<turns::TurnItem> const turns = {
      {1, turns::CarDirection::None},
      {2, turns::CarDirection::TurnLeft},
      {3, turns::CarDirection::EnterRoundAbout, 2},
      {4, turns::CarDirection::None},
      {5, turns::CarDirection::LeaveRoundAbout, 2},
      {6, turns::CarDirection::None},
      {7, turns::CarDirection::ReachedYourDestination}};
  vector<RouteSegment::RoadNameInfo> const names = {
      {"Incoming Road"},
      {"Incoming Road"},
      {"Main Street"},
      {"Sinsenkrysset"},
      {"Sinsenkrysset"},
      {"Ring 3", "150", "67", "E6", "Smestad", true},
      {"Ring 3"}};

  TimedSignal routeBuiltSignal;
  size_t buildCounter = 0;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();

    Route masterRoute("dummy", routePoints.begin(), routePoints.end(), 0 /* route id */);
    vector<RouteSegment> routeSegments;
    RouteSegmentsFrom({}, routePoints, turns, names, routeSegments);
    FillSegmentInfo({1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0}, routeSegments);
    masterRoute.SetRouteSegments(std::move(routeSegments));
    masterRoute.SetSubroteAttrs(vector<Route::SubrouteAttrs>{Route::SubrouteAttrs(
        geometry::PointWithAltitude(routePoints.front(), geometry::kDefaultAltitudeMeters),
        geometry::PointWithAltitude(routePoints.back(), geometry::kDefaultAltitudeMeters), 0,
        routePoints.size() - 1)});

    m_session->SetRouter(make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, buildCounter), nullptr);
    m_session->SetRoutingCallbacks(
        [&routeBuiltSignal](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); },
        nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(routePoints.front(), routePoints.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  vector<RouteStepInfo> steps;
  vector<uint32_t> followingTurnIndexes;
  vector<optional<uint32_t>> currentSteps;
  vector<optional<uint32_t>> nextSteps;
  TimedSignal routeFollowedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    TEST(m_session->EnableFollowMode(), ());
    auto const routePlan = m_session->GetRoutePlan("en");
    if (routePlan)
      steps = routePlan->m_steps;

    location::GpsInfo info;
    info.m_longitude = mercator::XToLon(0.0);
    info.m_horizontalAccuracy = 2.0;
    info.m_speed = 10.0;
    for (double const y : {0.0009, 0.0011, 0.0031, 0.0051})
    {
      info.m_latitude = mercator::YToLat(y);
      m_session->OnLocationPositionChanged(info);
      FollowingInfo followingInfo;
      m_session->GetRouteFollowingInfo(followingInfo);
      followingTurnIndexes.push_back(followingInfo.m_turnIndex);
      currentSteps.push_back(followingInfo.m_currentStep);
      nextSteps.push_back(followingInfo.m_nextStep);
    }
    routeFollowedSignal.Signal();
  });
  TEST(routeFollowedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not followed."));

  TEST_EQUAL(steps.size(), 3, ());
  TEST_EQUAL(steps[0].m_index, 1, ());
  TEST_EQUAL(steps[0].m_sequence, 1, ());
  TEST_EQUAL(steps[0].m_turn, turns::CarDirection::TurnLeft, ());
  TEST_EQUAL(steps[0].m_toRoad.m_name, "Main Street", ());
  TEST_EQUAL(steps[1].m_index, 4, ());
  TEST_EQUAL(steps[1].m_sequence, 2, ());
  TEST_EQUAL(steps[1].m_turn, turns::CarDirection::LeaveRoundAbout, ());
  TEST_EQUAL(steps[1].m_exitNum, 2, ());
  TEST_EQUAL(steps[1].m_toRoad.m_name, "Ring 3", ());
  TEST_EQUAL(steps[1].m_toRoad.m_ref, "150", ());
  TEST_EQUAL(steps[1].m_toRoad.m_junctionRef, "67", ());
  TEST_EQUAL(steps[1].m_toRoad.m_destinationRef, "E6", ());
  TEST_EQUAL(steps[1].m_toRoad.m_destination, "Smestad", ());
  TEST(steps[1].m_toRoad.m_isLink, ());
  TEST_EQUAL(steps[2].m_index, 6, ());
  TEST_EQUAL(steps[2].m_sequence, 3, ());
  TEST_EQUAL(steps[2].m_turn, turns::CarDirection::ReachedYourDestination, ());

  vector<uint32_t> const expectedFollowingTurnIndexes = {2, 3, 5, 7};
  vector<optional<uint32_t>> const expectedCurrentSteps = {1, 2, 2, 3};
  vector<optional<uint32_t>> const expectedNextSteps = {2, nullopt, nullopt, nullopt};
  TEST_EQUAL(followingTurnIndexes, expectedFollowingTurnIndexes, ());
  for (size_t i = 0; i < expectedFollowingTurnIndexes.size(); ++i)
  {
    TEST_EQUAL(currentSteps[i], expectedCurrentSteps[i], (i));
    TEST_EQUAL(nextSteps[i], expectedNextSteps[i], (i));
  }
}

UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestRouteStepsKeepRoundaboutEntranceWhenRouteEndsOnRing)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0},   {0.0, 0.0},   {0.0, 0.001}, {0.0, 0.002},
                                           {0.0, 0.003}, {0.0, 0.004}, {0.0, 0.005}};
  vector<turns::TurnItem> const turns = {{1, turns::CarDirection::None},
                                         {2, turns::CarDirection::TurnLeft},
                                         {3, turns::CarDirection::EnterRoundAbout, 1},
                                         {4, turns::CarDirection::None},
                                         {5, turns::CarDirection::None},
                                         {6, turns::CarDirection::ReachedYourDestination}};
  vector<RouteSegment::RoadNameInfo> const names = {{"Incoming Road"}, {"Incoming Road"}, {"Main Street"},
                                                    {"Sinsenkrysset"}, {"Sinsenkrysset"}, {"Sinsenkrysset"}};

  TimedSignal routeBuiltSignal;
  size_t buildCounter = 0;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();

    Route masterRoute("dummy", routePoints.begin(), routePoints.end(), 0 /* route id */);
    vector<RouteSegment> routeSegments;
    RouteSegmentsFrom({}, routePoints, turns, names, routeSegments);
    FillSegmentInfo({1.0, 2.0, 3.0, 4.0, 5.0, 6.0}, routeSegments);
    masterRoute.SetRouteSegments(std::move(routeSegments));
    masterRoute.SetSubroteAttrs(vector<Route::SubrouteAttrs>{Route::SubrouteAttrs(
        geometry::PointWithAltitude(routePoints.front(), geometry::kDefaultAltitudeMeters),
        geometry::PointWithAltitude(routePoints.back(), geometry::kDefaultAltitudeMeters), 0,
        routePoints.size() - 1)});

    m_session->SetRouter(make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, buildCounter), nullptr);
    m_session->SetRoutingCallbacks(
        [&routeBuiltSignal](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); },
        nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(routePoints.front(), routePoints.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  vector<RouteStepInfo> steps;
  TimedSignal stepsSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    auto const routePlan = m_session->GetRoutePlan("en");
    if (routePlan)
      steps = routePlan->m_steps;
    stepsSignal.Signal();
  });
  TEST(stepsSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Steps were not read."));

  TEST_EQUAL(steps.size(), 3, ());
  TEST_EQUAL(steps[0].m_index, 1, ());
  TEST_EQUAL(steps[0].m_turn, turns::CarDirection::TurnLeft, ());
  TEST_EQUAL(steps[1].m_index, 2, ());
  TEST_EQUAL(steps[1].m_turn, turns::CarDirection::EnterRoundAbout, ());
  TEST_EQUAL(steps[2].m_index, 5, ());
  TEST_EQUAL(steps[2].m_turn, turns::CarDirection::ReachedYourDestination, ());
}

UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestFollowRoutePercentTest)
{
  TimedSignal alongTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&alongTimedSignal, this]()
  {
    InitRoutingSession();
    Route masterRoute("dummy", kTestRoute.begin(), kTestRoute.end(), 0 /* route id */);
    FillSubroutesInfo(masterRoute);

    size_t counter = 0;
    unique_ptr<DummyRouter> router = make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, counter);
    m_session->SetRouter(std::move(router), nullptr);

    // Get completion percent of unexisted route.
    TEST_EQUAL(m_session->GetCompletionPercent(), 0, (m_session->GetCompletionPercent()));
    // Go along the route.
    m_session->SetRoutingCallbacks([&alongTimedSignal](Route const &, RouterResultCode) { alongTimedSignal.Signal(); },
                                   nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */,
                                   nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout);
  });
  TEST(alongTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  TimedSignal checkTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&checkTimedSignal, this]
  {
    // Get completion percent of unstarted route.
    TEST_EQUAL(m_session->GetCompletionPercent(), 0, (m_session->GetCompletionPercent()));

    location::GpsInfo info;
    info.m_horizontalAccuracy = 0.01;
    info.m_verticalAccuracy = 0.01;

    // Go through the route.
    info.m_longitude = 0.;
    info.m_latitude = 1.;
    m_session->OnLocationPositionChanged(info);
    TEST(AlmostEqualAbs(m_session->GetCompletionPercent(), 0., 0.5), (m_session->GetCompletionPercent()));

    info.m_longitude = 0.;
    info.m_latitude = 2.;
    m_session->OnLocationPositionChanged(info);
    TEST(AlmostEqualAbs(m_session->GetCompletionPercent(), 33.3, 0.5), (m_session->GetCompletionPercent()));

    info.m_longitude = 0.;
    info.m_latitude = 3.;
    m_session->OnLocationPositionChanged(info);
    TEST(AlmostEqualAbs(m_session->GetCompletionPercent(), 66.6, 0.5), (m_session->GetCompletionPercent()));

    info.m_longitude = 0.;
    info.m_latitude = 3.99;
    m_session->OnLocationPositionChanged(info);
    TEST(AlmostEqualAbs(m_session->GetCompletionPercent(), 100., 0.5), (m_session->GetCompletionPercent()));
    checkTimedSignal.Signal();
  });
  TEST(checkTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route checking timeout."));
}

UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestRouteRebuildingError)
{
  vector<m2::PointD> const kRoute = {{0.0, 0.001}, {0.0, 0.002}, {0.0, 0.003}, {0.0, 0.004}};
  // Creation RoutingSession.
  TimedSignal createTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [this, &kRoute, &createTimedSignal]()
  {
    InitRoutingSession();
    unique_ptr<ReturnCodesRouter> router = make_unique<ReturnCodesRouter>(
        initializer_list<RouterResultCode>{RouterResultCode::NoError, RouterResultCode::InternalError}, kRoute);
    m_session->SetRouter(std::move(router), nullptr);
    createTimedSignal.Signal();
  });
  TEST(createTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("RouteSession was not created."));

  // Building a route.
  {
    SessionStateTest sessionStateTest(
        {SessionState::NoValidRoute, SessionState::RouteBuilding, SessionState::RouteNotStarted}, *m_session);
    TimedSignal buildTimedSignal;
    GetPlatform().RunTask(Platform::Thread::Gui, [this, &kRoute, &buildTimedSignal]()
    {
      m_session->SetRoutingCallbacks([&buildTimedSignal](Route const &, RouterResultCode)
      { buildTimedSignal.Signal(); }, nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */,
                                     nullptr /* removeRouteCallback */);

      m_session->BuildRoute(Checkpoints(kRoute.front(), kRoute.back()), RouterDelegate::kNoTimeout);
    });
    TEST(buildTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  }

  location::GpsInfo info;
  info.m_horizontalAccuracy = 5.0;  // meters
  info.m_verticalAccuracy = 5.0;    // meters
  info.m_longitude = 0.0;

  // Moving along route.
  {
    SessionStateTest sessionStateTest({SessionState::RouteNotStarted, SessionState::OnRoute}, *m_session);
    vector<double> const latitudes = {0.001, 0.0015, 0.002};
    TestMovingByUpdatingLat(sessionStateTest, latitudes, info, *m_session);
  }

  // Test 1. Leaving the route and returning to the route when state is |SessionState::RouteNeedRebuil|.
  TestLeavingRoute(*m_session, info);

  // Continue moving along the route.
  {
    SessionStateTest sessionStateTest({SessionState::RouteNeedsRebuild, SessionState::OnRoute}, *m_session);
    vector<double> const latitudes = {0.002, 0.0025, 0.003};
    TestMovingByUpdatingLat(sessionStateTest, latitudes, info, *m_session);
  }

  // Test 2. Leaving the route until, can not rebuilding it, and going along an old route.
  // It happens we the route is left and it's impossible to build a new route.
  // In this case the navigation is continued based on the former route.
  TestLeavingRoute(*m_session, info);
  {
    SessionStateTest sessionStateTest({SessionState::RouteNeedsRebuild, SessionState::RouteRebuilding}, *m_session);
    TimedSignal signal;
    GetPlatform().RunTask(Platform::Thread::Gui, [this, &signal]()
    {
      m_session->SetState(SessionState::RouteRebuilding);
      signal.Signal();
    });
    TEST(signal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("State was not set."));
  }

  // Continue moving along the route again.
  {
    // Test on state is not changed.
    SessionStateTest sessionStateTest({SessionState::RouteRebuilding, SessionState::OnRoute}, *m_session);
    vector<double> const latitudes = {0.003, 0.0035, 0.004};
    TestMovingByUpdatingLat(sessionStateTest, latitudes, info, *m_session);
  }
}
// PiMaps: traffic delay, next jam and distance along the route on a fake 5-segment route going north.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsTrafficDelayJamAndDistanceAhead)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0}, {0.0, 0.01}, {0.0, 0.02}, {0.0, 0.03}, {0.0, 0.04}, {0.0, 0.05}};

  TimedSignal routeBuiltSignal;
  size_t buildCounter = 0;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();

    Route masterRoute("dummy", routePoints.begin(), routePoints.end(), 74 /* route id */);
    vector<RouteSegment> routeSegments;
    vector<turns::TurnItem> const turns = {{1, turns::CarDirection::None},
                                           {2, turns::CarDirection::None},
                                           {3, turns::CarDirection::None},
                                           {4, turns::CarDirection::None},
                                           {5, turns::CarDirection::ReachedYourDestination}};
    RouteSegmentsFrom({}, routePoints, turns, {}, routeSegments);
    // 60 s per segment; the third one was built with traffic G2 (speed ratio 0.33).
    FillSegmentInfo({60.0, 120.0, 180.0, 240.0, 300.0}, routeSegments);
    routeSegments[2].SetTraffic(traffic::SpeedGroup::G2);
    masterRoute.SetRouteSegments(std::move(routeSegments));
    masterRoute.SetSubroteAttrs(vector<Route::SubrouteAttrs>{Route::SubrouteAttrs(
        geometry::PointWithAltitude(routePoints.front(), geometry::kDefaultAltitudeMeters),
        geometry::PointWithAltitude(routePoints.back(), geometry::kDefaultAltitudeMeters), 0,
        routePoints.size() - 1)});

    m_session->SetRouter(make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, buildCounter), nullptr);
    m_session->SetRoutingCallbacks(
        [&routeBuiltSignal](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); },
        nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(routePoints.front(), routePoints.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    double const ratio = 0.01 * traffic::kSpeedGroupThresholdPercentage[static_cast<size_t>(traffic::SpeedGroup::G2)];
    double const freeFlow = 60.0 * ratio;
    double const expectedDelay = freeFlow / ratio - freeFlow;  // = 60 - freeFlow
    TEST_ALMOST_EQUAL_ABS(m_session->GetRemainingTrafficDelaySec(), expectedDelay, 0.5, ());

    double distance = 0.0, delay = 0.0, start = 0.0;
    // FillSegmentInfo counts segment distances from the first junction (routePoints[1]), so the third
    // segment starts where the second one ends: one segment length from the beginning.
    double const jamStart = mercator::DistanceOnEarth(routePoints[1], routePoints[2]);
    TEST(m_session->GetNextTrafficJam(distance, delay, start, 5000.0), ());
    TEST_ALMOST_EQUAL_ABS(distance, jamStart, 5.0, ());
    TEST_ALMOST_EQUAL_ABS(delay, expectedDelay, 0.5, ());
    // A jam beyond the look-ahead distance is not reported.
    TEST(!m_session->GetNextTrafficJam(distance, delay, start, 1000.0), ());

    // A point 20 m east of the middle of the second segment, applying to northbound traffic.
    m2::PointD const mid = (routePoints[1] + routePoints[2]) * 0.5;
    m2::PointD const side = mercator::FromLatLon(mercator::YToLat(mid.y), mercator::XToLon(mid.x) + 0.00018);
    double const along = m_session->GetDistanceAheadOnRoute(side, 40.0, 0.0 /* north */, 5000.0);
    // Same counting as above: segment distances start at routePoints[1].
    TEST_ALMOST_EQUAL_ABS(along, mercator::DistanceOnEarth(routePoints[1], mid), 10.0, ());
    // Opposite carriageway (southbound): ignored.
    TEST_EQUAL(m_session->GetDistanceAheadOnRoute(side, 40.0, 180.0, 5000.0), -1.0, ());
    // Unknown direction: accepted.
    TEST_GREATER(m_session->GetDistanceAheadOnRoute(side, 40.0, -1.0, 5000.0), 0.0, ());
    // Too far from the route.
    m2::PointD const far = mercator::FromLatLon(mercator::YToLat(mid.y), mercator::XToLon(mid.x) + 0.002);
    TEST_EQUAL(m_session->GetDistanceAheadOnRoute(far, 40.0, 0.0, 5000.0), -1.0, ());
    // Beyond the look-ahead distance.
    TEST_EQUAL(m_session->GetDistanceAheadOnRoute(side, 40.0, 0.0, 500.0), -1.0, ());

    // Outside traffic (Google): a northbound jam along the fourth segment adds its delay; a southbound one along
    // the fifth (opposite carriageway) is ignored; clearing restores the map traffic only.
    using Span = RoutingSession::ExternalTrafficSpan;
    std::vector<Span> spans(2);
    spans[0].m_points = {routePoints[3], routePoints[4]};
    spans[0].m_group = traffic::SpeedGroup::G1;
    spans[1].m_points = {routePoints[5], routePoints[4]};
    spans[1].m_group = traffic::SpeedGroup::G0;
    m_session->SetExternalTraffic(std::move(spans));
    double const ratioG1 = 0.01 * traffic::kSpeedGroupThresholdPercentage[static_cast<size_t>(traffic::SpeedGroup::G1)];
    double const extra = 60.0 / ratioG1 - 60.0;
    TEST_ALMOST_EQUAL_ABS(m_session->GetRemainingTrafficDelaySec(), expectedDelay + extra, 0.5, ());
    m_session->SetExternalTraffic({});
    TEST_ALMOST_EQUAL_ABS(m_session->GetRemainingTrafficDelaySec(), expectedDelay, 0.5, ());

    // Outside traffic as the primary source: its whole route as free flow replaces the map jam on the third
    // segment, and only its own jam (fourth segment) counts.
    std::vector<Span> primary(2);
    primary[0].m_points = {routePoints.begin(), routePoints.end()};
    primary[0].m_group = traffic::SpeedGroup::G5;
    primary[1].m_points = {routePoints[3], routePoints[4]};
    primary[1].m_group = traffic::SpeedGroup::G1;
    m_session->SetExternalTraffic(std::move(primary), true /* primary */);
    TEST_ALMOST_EQUAL_ABS(m_session->GetRemainingTrafficDelaySec(), extra, 0.5, ());
    m_session->SetExternalTraffic({}, true /* primary */);
    TEST_ALMOST_EQUAL_ABS(m_session->GetRemainingTrafficDelaySec(), expectedDelay, 0.5, ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks timed out."));
}

// PiMaps (tunnels): the next tunnel ahead on the route, from the segments' tunnel flag.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsTunnelAhead)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0}, {0.0, 0.01}, {0.0, 0.02}, {0.0, 0.03}, {0.0, 0.04}, {0.0, 0.05}};

  TimedSignal routeBuiltSignal;
  size_t buildCounter = 0;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();

    Route masterRoute("dummy", routePoints.begin(), routePoints.end(), 75 /* route id */);
    vector<RouteSegment> routeSegments;
    vector<turns::TurnItem> const turns = {{1, turns::CarDirection::None},
                                           {2, turns::CarDirection::None},
                                           {3, turns::CarDirection::None},
                                           {4, turns::CarDirection::None},
                                           {5, turns::CarDirection::ReachedYourDestination}};
    RouteSegmentsFrom({}, routePoints, turns, {}, routeSegments);
    FillSegmentInfo({60.0, 120.0, 180.0, 240.0, 300.0}, routeSegments);
    // The third and fourth segments form one tunnel.
    routeSegments[2].SetTunnel(true);
    routeSegments[3].SetTunnel(true);
    masterRoute.SetRouteSegments(std::move(routeSegments));
    masterRoute.SetSubroteAttrs(vector<Route::SubrouteAttrs>{Route::SubrouteAttrs(
        geometry::PointWithAltitude(routePoints.front(), geometry::kDefaultAltitudeMeters),
        geometry::PointWithAltitude(routePoints.back(), geometry::kDefaultAltitudeMeters), 0,
        routePoints.size() - 1)});

    m_session->SetRouter(make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, buildCounter), nullptr);
    m_session->SetRoutingCallbacks(
        [&routeBuiltSignal](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); },
        nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(routePoints.front(), routePoints.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    // FillSegmentInfo counts segment distances from the first junction: the tunnel starts one segment length
    // (routePoints[1] to [2]) from the beginning and ends three segment lengths from it.
    double const segLen = mercator::DistanceOnEarth(routePoints[1], routePoints[2]);

    // Entrance further than the look-ahead: nothing.
    TEST(!m_session->GetTunnelAhead(500.0).has_value(), ());

    auto const tunnel = m_session->GetTunnelAhead(2000.0);
    TEST(tunnel.has_value(), ());
    TEST_ALMOST_EQUAL_ABS(tunnel->m_startM, segLen, 1.0, ());
    TEST_ALMOST_EQUAL_ABS(tunnel->m_endM, mercator::DistanceOnEarth(routePoints[1], routePoints[4]), 1.0, ());
    TEST_ALMOST_EQUAL_ABS(tunnel->m_currentM, 0.0, 1.0, ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// PiMaps (tunnels): the estimate ran 800 m ahead of the car and stopped at its limit; the first real fix behind it
// moves the position back onto the route instead of counting as leaving it.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsTunnelExitAfterLimit)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0}, {0.0, 0.01}, {0.0, 0.02}, {0.0, 0.03}, {0.0, 0.04}, {0.0, 0.05}};

  TimedSignal routeBuiltSignal;
  size_t buildCounter = 0;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();
    Route masterRoute("dummy", routePoints.begin(), routePoints.end(), 76 /* route id */);
    vector<RouteSegment> routeSegments;
    vector<turns::TurnItem> const turns = {{1, turns::CarDirection::None},
                                           {2, turns::CarDirection::None},
                                           {3, turns::CarDirection::None},
                                           {4, turns::CarDirection::None},
                                           {5, turns::CarDirection::ReachedYourDestination}};
    RouteSegmentsFrom({}, routePoints, turns, {}, routeSegments);
    FillSegmentInfo({60.0, 120.0, 180.0, 240.0, 300.0}, routeSegments);
    masterRoute.SetRouteSegments(std::move(routeSegments));
    masterRoute.SetSubroteAttrs(vector<Route::SubrouteAttrs>{Route::SubrouteAttrs(
        geometry::PointWithAltitude(routePoints.front(), geometry::kDefaultAltitudeMeters),
        geometry::PointWithAltitude(routePoints.back(), geometry::kDefaultAltitudeMeters), 0,
        routePoints.size() - 1)});
    m_session->SetRouter(make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, buildCounter), nullptr);
    m_session->SetRoutingCallbacks(
        [&routeBuiltSignal](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); },
        nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(routePoints.front(), routePoints.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    m_session->EnableFollowMode();
    location::GpsInfo info;
    info.m_horizontalAccuracy = 5.0;
    info.m_verticalAccuracy = 5.0;
    info.m_longitude = 0.0;
    info.m_speed = measurement_utils::KmphToMps(50);
    info.m_bearing = 0.0;
    // Real fixes up to the tunnel.
    for (double lat : {0.004, 0.005, 0.006})
    {
      info.m_latitude = lat;
      TEST_EQUAL(m_session->OnLocationPositionChanged(info), SessionState::OnRoute, (lat));
    }
    // The estimate goes on to about 800 m beyond the car and stops there.
    m_session->SetEstimatedPosition(true);
    for (double lat : {0.008, 0.010, 0.012, 0.0132})
    {
      info.m_latitude = lat;
      m_session->OnLocationPositionChanged(info);
    }
    m_session->SetEstimatedPosition(false);
    double const ahead = m_session->GetRouteForTests()->GetCurrentDistanceFromBeginMeters();

    // First real fix, about 800 m behind the estimate.
    info.m_latitude = 0.0062;
    double const back = m_session->OnTunnelExit(info, 850.0 /* estimatedM */);
    TEST_GREATER(back, 600.0, ());
    TEST_LESS(back, 1000.0, ());
    TEST_LESS(m_session->GetRouteForTests()->GetCurrentDistanceFromBeginMeters(), ahead - 600.0, ());
    for (double lat : {0.0062, 0.0066, 0.0070, 0.0074})
    {
      info.m_latitude = lat;
      auto const state = m_session->OnLocationPositionChanged(info);
      TEST_NOT_EQUAL(state, SessionState::RouteNeedsRebuild, (lat));
      TEST_EQUAL(state, SessionState::OnRoute, (lat));
    }
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

namespace
{
// PiMaps (tunnels): a route along |routePoints| with no turns but the finish, built and in follow mode.
void BuildPiMapsTestRoute(AsyncGuiThreadTestWithRoutingSession & t, vector<m2::PointD> const & routePoints)
{
  TimedSignal routeBuiltSignal;
  size_t buildCounter = 0;
  GetPlatform().RunTask(Platform::Thread::Gui, [&]()
  {
    t.InitRoutingSession();
    Route masterRoute("dummy", routePoints.begin(), routePoints.end(), 77 /* route id */);
    vector<RouteSegment> routeSegments;
    vector<turns::TurnItem> turns;
    vector<double> times;
    for (size_t i = 1; i < routePoints.size(); ++i)
    {
      turns.emplace_back(static_cast<uint32_t>(i), i + 1 == routePoints.size()
                                                       ? turns::CarDirection::ReachedYourDestination
                                                       : turns::CarDirection::None);
      times.push_back(60.0 * i);
    }
    RouteSegmentsFrom({}, routePoints, turns, {}, routeSegments);
    FillSegmentInfo(times, routeSegments);
    masterRoute.SetRouteSegments(std::move(routeSegments));
    masterRoute.SetSubroteAttrs(vector<Route::SubrouteAttrs>{Route::SubrouteAttrs(
        geometry::PointWithAltitude(routePoints.front(), geometry::kDefaultAltitudeMeters),
        geometry::PointWithAltitude(routePoints.back(), geometry::kDefaultAltitudeMeters), 0,
        routePoints.size() - 1)});
    auto & session = t.m_session;
    session->SetRouter(make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, buildCounter), nullptr);
    session->SetRoutingCallbacks(
        [&routeBuiltSignal](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); },
        nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    session->BuildRoute(Checkpoints(routePoints.front(), routePoints.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
}

location::GpsInfo PiMapsFix(double lon, double lat)
{
  location::GpsInfo info;
  info.m_horizontalAccuracy = 5.0;
  info.m_verticalAccuracy = 5.0;
  info.m_longitude = lon;
  info.m_latitude = lat;
  info.m_speed = measurement_utils::KmphToMps(50);
  info.m_bearing = 0.0;
  return info;
}
}  // namespace

// The route goes north and comes back south 33 m beside itself. The first fix after the tunnel, a bit behind the
// estimate on the way back, is geometrically closer to the way out (1.4 km further back): the nearest match
// behind must win (dev-35 moved back 1810 m after a 446 m estimate).
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsTunnelExitNearestBehind)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0},    {0.0, 0.01},    {0.0, 0.02},
                                          {0.0003, 0.02}, {0.0003, 0.01}, {0.0003, 0.0}};
  BuildPiMapsTestRoute(*this, routePoints);

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    m_session->EnableFollowMode();
    for (double lat : {0.002, 0.006, 0.010, 0.014, 0.018, 0.0198})
      TEST_EQUAL(m_session->OnLocationPositionChanged(PiMapsFix(0.0, lat)), SessionState::OnRoute, (lat));
    for (double lat : {0.0198, 0.018, 0.017, 0.016})
      TEST_EQUAL(m_session->OnLocationPositionChanged(PiMapsFix(0.0003, lat)), SessionState::OnRoute, (lat));
    m_session->SetEstimatedPosition(true);
    for (double lat : {0.015, 0.014, 0.013, 0.012})
      m_session->OnLocationPositionChanged(PiMapsFix(0.0003, lat));
    m_session->SetEstimatedPosition(false);

    // About 280 m behind the estimate, 22 m from the way back and 11 m from the way out.
    double const back = m_session->OnTunnelExit(PiMapsFix(0.0001, 0.0145), 450.0 /* estimatedM */);
    TEST_GREATER(back, 150.0, ());
    TEST_LESS(back, 450.0, ());
    for (double lat : {0.0143, 0.0140, 0.0135})
      TEST_EQUAL(m_session->OnLocationPositionChanged(PiMapsFix(0.0003, lat)), SessionState::OnRoute, (lat));
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// dev-41: the map extrapolates positions between fixes (every 200 ms, up to 2 s, from the last two fixes) and they
// move the route position too. Tunnel steps counted from that position added the extrapolation of the step before
// at each tick: after a 600 m estimate the position was about 1200 m ahead and the exit fix moved it back 588 m.
// Steps count from where the last fix was matched, so the position follows the estimate.
namespace
{
double constexpr kMetresPerDegree = 111195.0;

struct PiMapsTunnelSim
{
  RoutingSession & m_session;
  location::GpsInfo m_prev;
  bool m_hasPrev = false;

  // A fix, then the positions the extrapolator makes from it until |nextAfterS| (same rules as upstream).
  SessionState Feed(location::GpsInfo const & fix, double nextAfterS)
  {
    m_session.SetLocationFixTimestamp(fix.m_timestamp);
    SessionState state = m_session.OnLocationPositionChanged(fix);
    if (m_hasPrev)
    {
      double const dt = fix.m_timestamp - m_prev.m_timestamp;
      double const distM =
          ms::DistanceOnEarth(m_prev.m_latitude, m_prev.m_longitude, fix.m_latitude, fix.m_longitude);
      if (dt > 0.0 && dt <= 2.1 && distM <= 100.0 && distM / dt <= 75.0)
      {
        for (double t = 0.2; t < std::min(nextAfterS, 2.0) - 1e-9; t += 0.2)
        {
          location::GpsInfo e = fix;
          e.m_timestamp = fix.m_timestamp + t;
          e.m_latitude = fix.m_latitude + (fix.m_latitude - m_prev.m_latitude) / dt * t;
          e.m_longitude = fix.m_longitude + (fix.m_longitude - m_prev.m_longitude) / dt * t;
          state = m_session.OnLocationPositionChanged(e);
        }
      }
    }
    m_prev = fix;
    m_hasPrev = true;
    return state;
  }

  location::GpsInfo FixAtM(double fromStartM, double timestamp, double speed, double accuracy) const
  {
    location::GpsInfo info;
    info.m_horizontalAccuracy = accuracy;
    info.m_verticalAccuracy = accuracy;
    info.m_longitude = 0.0;
    info.m_latitude = fromStartM / kMetresPerDegree;
    info.m_speed = speed;
    info.m_bearing = 0.0;
    info.m_timestamp = timestamp;
    return info;
  }

  // One tunnel tick: |stepM| ahead of the last fix, delivered as a fix.
  SessionState Tick(double stepM, double timestamp, double speed)
  {
    m2::PointD point;
    double bearing = 0.0;
    TEST(m_session.GetPointAheadOnRoute(stepM, point, bearing), ());
    auto const ll = mercator::ToLatLon(point);
    location::GpsInfo info = FixAtM(0.0, timestamp, speed, 10.0);
    info.m_latitude = ll.m_lat;
    info.m_longitude = ll.m_lon;
    info.m_bearing = bearing;
    return Feed(info, 1.0);
  }
};
}  // namespace

UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsTunnelEstimateWithExtrapolation)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0}, {0.0, 0.01}, {0.0, 0.02}, {0.0, 0.03}, {0.0, 0.04}};
  BuildPiMapsTestRoute(*this, routePoints);

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    m_session->EnableFollowMode();
    PiMapsTunnelSim sim{*m_session};
    double const v = 26.0;
    double t = 1000.0;
    // Real fixes up to the tunnel entry, 1000 m from the start.
    double const entryM = 1000.0;
    for (double m = 480.0; m <= entryM + 1.0; m += v, t += 1.0)
      TEST_EQUAL(sim.Feed(sim.FixAtM(m, t, v, 5.0), 1.0), SessionState::OnRoute, (m));
    double const lastFixM = entryM - std::fmod(entryM - 480.0, v);
    auto const position = [this]() { return m_session->GetCurrentDistanceFromBeginMeters(); };

    // 23 ticks of 1 s at 26 m/s: 598 m estimated.
    m_session->SetEstimatedPosition(true);
    double estimatedM = 0.0;
    for (int i = 0; i < 23; ++i, t += 1.0)
    {
      sim.Tick(v, t, v);
      estimatedM += v;
    }
    double const aheadM = position() - lastFixM;
    TEST_GREATER(aheadM, estimatedM - 30.0, (aheadM, estimatedM));
    TEST_LESS(aheadM, estimatedM + 30.0, (aheadM, estimatedM));
    m_session->SetEstimatedPosition(false);

    // The real fix 590 m after the last one before the tunnel.
    auto const exitFix = sim.FixAtM(lastFixM + 590.0, t, v, 7.0);
    double const back = m_session->OnTunnelExit(exitFix, estimatedM);
    TEST_GREATER_OR_EQUAL(back, 0.0, ());
    TEST_LESS_OR_EQUAL(back, 30.0, ());
    sim.m_hasPrev = false;
    for (int i = 0; i < 5; ++i, t += 1.0)
      TEST_EQUAL(sim.Feed(sim.FixAtM(lastFixM + 590.0 + v * i, t, v, 7.0), 1.0), SessionState::OnRoute, (i));
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// The same in a queue (dev-41, 07:09: 325 m estimated in 69 s, moved back 894 m): 13 s stopped, then 69 s at 16 to
// 42 km/h.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsTunnelEstimateInQueue)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0}, {0.0, 0.01}, {0.0, 0.02}, {0.0, 0.03}, {0.0, 0.04}};
  BuildPiMapsTestRoute(*this, routePoints);

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    m_session->EnableFollowMode();
    PiMapsTunnelSim sim{*m_session};
    double t = 1000.0;
    double m = 800.0;
    for (int i = 0; i < 20; ++i, t += 1.0, m += 8.0)
      TEST_EQUAL(sim.Feed(sim.FixAtM(m, t, 8.0, 5.0), i == 19 ? 13.0 : 1.0), SessionState::OnRoute, (i));
    double const lastFixM = m - 8.0;
    t += 12.0;  // 13 s stopped: no fix, the extrapolation stops after 2 s.

    m_session->SetEstimatedPosition(true);
    double estimatedM = 0.0;
    for (int i = 0; i < 69; ++i, t += 1.0)
    {
      double const speed = (16.0 + 26.0 * (0.5 + 0.5 * std::sin(i / 5.0))) / 3.6;
      sim.Tick(speed, t, speed);
      estimatedM += speed;
    }
    double const aheadM = m_session->GetCurrentDistanceFromBeginMeters() - lastFixM;
    TEST_LESS(std::abs(aheadM - estimatedM), 30.0, (aheadM, estimatedM));
    m_session->SetEstimatedPosition(false);

    auto const exitFix = sim.FixAtM(lastFixM + estimatedM - 10.0, t, 8.0, 7.0);
    double const back = m_session->OnTunnelExit(exitFix, estimatedM);
    TEST_GREATER_OR_EQUAL(back, 0.0, ());
    TEST_LESS_OR_EQUAL(back, 30.0, ());
    sim.m_hasPrev = false;
    for (int i = 0; i < 5; ++i, t += 1.0)
      TEST_EQUAL(sim.Feed(sim.FixAtM(lastFixM + estimatedM - 10.0 + 8.0 * i, t, 8.0, 7.0), 1.0), SessionState::OnRoute,
                 (i));
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// At the exit the rewind would go back far more than the estimate (or finds nothing): the nearest route point to the
// fix near the estimate is taken instead of a re-plan.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsTunnelExitRematch)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0}, {0.0, 0.01}, {0.0, 0.02}, {0.0, 0.03}, {0.0, 0.04}};
  BuildPiMapsTestRoute(*this, routePoints);

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    m_session->EnableFollowMode();
    PiMapsTunnelSim sim{*m_session};
    for (int i = 0; i < 5; ++i)
      TEST_EQUAL(sim.Feed(sim.FixAtM(1000.0 + 25.0 * i, 1000.0 + i, 25.0, 5.0), 0.2), SessionState::OnRoute, (i));
    m_session->SetEstimatedPosition(true);
    // The position runs far ahead (as dev-41 did): 1500 m.
    for (double m : {1500.0, 2000.0, 2600.0})
      m_session->OnLocationPositionChanged(sim.FixAtM(m, 2000.0 + m, 25.0, 10.0));
    m_session->SetEstimatedPosition(false);
    // Exit fix 45 m beside the route (outside the matching rect), 600 m after the estimate began.
    auto exitFix = sim.FixAtM(1700.0, 5000.0, 25.0, 7.0);
    exitFix.m_longitude = 45.0 / kMetresPerDegree;
    double const back = m_session->OnTunnelExit(exitFix, 300.0 /* estimatedM */);
    TEST_ALMOST_EQUAL_ABS(back, 900.0, 15.0, ());
    TEST_ALMOST_EQUAL_ABS(m_session->GetCurrentDistanceFromBeginMeters(), 1700.0, 15.0, ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// A re-plan gives a new route: the last fix (matched on the old one) must not be used on it, even if the new Route
// gets the old one's address. Before any fix on the new route, tunnel steps count from its current position.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsTunnelFixForgottenOnNewRoute)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0}, {0.0, 0.01}, {0.0, 0.02}, {0.0, 0.03}, {0.0, 0.04}};
  size_t buildCounter = 0;
  TimedSignal routeBuiltSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();
    Route masterRoute("dummy", routePoints.begin(), routePoints.end(), 78 /* route id */);
    vector<RouteSegment> routeSegments;
    vector<turns::TurnItem> const turns = {{1, turns::CarDirection::None},
                                           {2, turns::CarDirection::None},
                                           {3, turns::CarDirection::None},
                                           {4, turns::CarDirection::ReachedYourDestination}};
    RouteSegmentsFrom({}, routePoints, turns, {}, routeSegments);
    FillSegmentInfo({60.0, 120.0, 180.0, 240.0}, routeSegments);
    masterRoute.SetRouteSegments(std::move(routeSegments));
    masterRoute.SetSubroteAttrs(vector<Route::SubrouteAttrs>{Route::SubrouteAttrs(
        geometry::PointWithAltitude(routePoints.front(), geometry::kDefaultAltitudeMeters),
        geometry::PointWithAltitude(routePoints.back(), geometry::kDefaultAltitudeMeters), 0,
        routePoints.size() - 1)});
    m_session->SetRouter(make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, buildCounter), nullptr);
    m_session->SetRoutingCallbacks(
        [&routeBuiltSignal](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); },
        nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(routePoints.front(), routePoints.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  // Route A: a fix early on it (about 560 m from the start).
  TimedSignal fixSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    m_session->EnableFollowMode();
    auto fix = PiMapsFix(0.0, 0.005);
    fix.m_timestamp = 1000.0;
    m_session->SetLocationFixTimestamp(fix.m_timestamp);
    TEST_EQUAL(m_session->OnLocationPositionChanged(fix), SessionState::OnRoute, ());
    fixSignal.Signal();
  });
  TEST(fixSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Fix was not given."));

  // Re-plan: route B.
  TimedSignal rebuiltSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    m_session->RebuildRoute(routePoints.front(), [&rebuiltSignal](Route const &, RouterResultCode)
    { rebuiltSignal.Signal(); }, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */,
                            RouterDelegate::kNoTimeout, SessionState::RouteRebuilding, false /* adjustToPrevRoute */);
  });
  TEST(rebuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not rebuilt."));

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    // A position on B that is not a fix (extrapolated): about 3900 m from the start.
    auto position = PiMapsFix(0.0, 0.035);
    position.m_timestamp = 1001.5;
    TEST_EQUAL(m_session->OnLocationPositionChanged(position), SessionState::OnRoute, ());
    double const current = m_session->GetCurrentDistanceFromBeginMeters();
    TEST_GREATER(current, 3800.0, ());

    m2::PointD point;
    double bearing = 0.0;
    double pointM = 0.0;
    double fixM = 0.0;
    TEST(m_session->GetPointAheadOnRoute(100.0, point, bearing, &pointM, &fixM), ());
    TEST_ALMOST_EQUAL_ABS(fixM, current, 1.0, ("counted from B's current position, not from the fix on A"));
    TEST_ALMOST_EQUAL_ABS(pointM, current + 100.0, 1.0, ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// The car outran the estimate (dev-35: estimate at 17 km/h, car at 76 km/h): no rewind, the fix ahead is taken,
// and the first fixes off the route right after the tunnel do not start a rebuild.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsTunnelExitAheadAndGrace)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0}, {0.0, 0.01}, {0.0, 0.02}, {0.0, 0.03}, {0.0, 0.04}};
  BuildPiMapsTestRoute(*this, routePoints);

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    m_session->EnableFollowMode();
    for (double lat : {0.002, 0.004, 0.006})
      TEST_EQUAL(m_session->OnLocationPositionChanged(PiMapsFix(0.0, lat)), SessionState::OnRoute, (lat));
    m_session->SetEstimatedPosition(true);
    for (double lat : {0.007, 0.008, 0.009, 0.010})
      m_session->OnLocationPositionChanged(PiMapsFix(0.0, lat));
    m_session->SetEstimatedPosition(false);
    double const estimated = m_session->GetRouteForTests()->GetCurrentDistanceFromBeginMeters();

    // 1.3 km ahead of the estimate: nothing behind to move back to.
    TEST_LESS(m_session->OnTunnelExit(PiMapsFix(0.0, 0.0217), 450.0 /* estimatedM */), 0.0, ());
    TEST_ALMOST_EQUAL_ABS(m_session->GetRouteForTests()->GetCurrentDistanceFromBeginMeters(), estimated, 1.0, ());

    // GPS still settling: 200 m beside the route, five times. No rebuild.
    for (double lat : {0.0218, 0.0219, 0.0220, 0.0221, 0.0222})
      TEST_NOT_EQUAL(m_session->OnLocationPositionChanged(PiMapsFix(0.0018, lat)), SessionState::RouteNeedsRebuild,
                     (lat));
    // Then on the route, ahead of the estimate.
    TEST_EQUAL(m_session->OnLocationPositionChanged(PiMapsFix(0.0, 0.0223)), SessionState::OnRoute, ());
    TEST_GREATER(m_session->GetRouteForTests()->GetCurrentDistanceFromBeginMeters(), estimated + 1000.0, ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsUncertainClosure)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0}, {0.0, 0.01}, {0.0, 0.02}, {0.0, 0.03}, {0.0, 0.04}, {0.0, 0.05}};

  TimedSignal routeBuiltSignal;
  size_t buildCounter = 0;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();

    Route masterRoute("dummy", routePoints.begin(), routePoints.end(), 76 /* route id */);
    vector<RouteSegment> routeSegments;
    vector<turns::TurnItem> const turns = {{1, turns::CarDirection::None},
                                           {2, turns::CarDirection::None},
                                           {3, turns::CarDirection::None},
                                           {4, turns::CarDirection::None},
                                           {5, turns::CarDirection::ReachedYourDestination}};
    RouteSegmentsFrom({}, routePoints, turns, {}, routeSegments);
    FillSegmentInfo({60.0, 120.0, 180.0, 240.0, 300.0}, routeSegments);
    // The map traffic (TomTom) closes the third and fourth segments (routePoints[2] to [4]).
    routeSegments[2].SetTraffic(traffic::SpeedGroup::TempBlock);
    routeSegments[3].SetTraffic(traffic::SpeedGroup::TempBlock);
    masterRoute.SetRouteSegments(std::move(routeSegments));
    masterRoute.SetSubroteAttrs(vector<Route::SubrouteAttrs>{Route::SubrouteAttrs(
        geometry::PointWithAltitude(routePoints.front(), geometry::kDefaultAltitudeMeters),
        geometry::PointWithAltitude(routePoints.back(), geometry::kDefaultAltitudeMeters), 0,
        routePoints.size() - 1)});

    m_session->SetRouter(make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, buildCounter), nullptr);
    m_session->SetRoutingCallbacks(
        [&routeBuiltSignal](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); },
        nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(routePoints.front(), routePoints.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    // Without the primary source both closures stay certain.
    TEST(!m_session->GetUncertainClosureAhead(100000.0).has_value(), ());

    // Google: free flow on the third segment, slow traffic on the fourth.
    vector<RoutingSession::ExternalTrafficSpan> spans(2);
    spans[0].m_points = {routePoints[2], routePoints[3]};
    spans[0].m_group = traffic::SpeedGroup::G5;
    spans[1].m_points = {routePoints[3], routePoints[4]};
    spans[1].m_group = traffic::SpeedGroup::G1;
    m_session->SetExternalTraffic(std::move(spans), true /* primary */);

    auto const & segs = m_session->GetRouteForTests()->GetRouteSegments();
    TEST(segs[2].IsUncertainClosure(), ());
    TEST_EQUAL(segs[2].GetTraffic(), traffic::SpeedGroup::G5, ());
    TEST(!segs[3].IsUncertainClosure(), ());
    TEST_EQUAL(segs[3].GetTraffic(), traffic::SpeedGroup::TempBlock, ());
    TEST(!segs[1].IsUncertainClosure(), ());

    // The uncertain stretch starts one segment length (routePoints[1] to [2]) from the beginning.
    auto const closure = m_session->GetUncertainClosureAhead(100000.0);
    TEST(closure.has_value(), ());
    TEST_ALMOST_EQUAL_ABS(closure->m_distanceM, mercator::DistanceOnEarth(routePoints[1], routePoints[2]), 1.0, ());
    TEST(!m_session->GetUncertainClosureAhead(500.0).has_value(), ());

    // Google loses its data: the closure is certain again.
    m_session->SetExternalTraffic({}, true /* primary */);
    TEST(!segs[2].IsUncertainClosure(), ());
    TEST_EQUAL(segs[2].GetTraffic(), traffic::SpeedGroup::TempBlock, ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsKeepUncertainClosure)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0}, {0.0, 0.01}, {0.0, 0.02}, {0.0, 0.03}, {0.0, 0.04}, {0.0, 0.05}};

  TimedSignal routeBuiltSignal;
  size_t buildCounter = 0;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();

    Route masterRoute("dummy", routePoints.begin(), routePoints.end(), 77 /* route id */);
    vector<RouteSegment> routeSegments;
    vector<turns::TurnItem> const turns = {{1, turns::CarDirection::None},
                                           {2, turns::CarDirection::None},
                                           {3, turns::CarDirection::None},
                                           {4, turns::CarDirection::None},
                                           {5, turns::CarDirection::ReachedYourDestination}};
    // Distinct real segments, so keeping one closure does not touch the others.
    vector<Segment> const segments = {Segment(0, 1, 0, true), Segment(0, 2, 0, true), Segment(0, 3, 0, true),
                                      Segment(0, 4, 0, true), Segment(0, 5, 0, true)};
    RouteSegmentsFrom(segments, routePoints, turns, {}, routeSegments);
    FillSegmentInfo({60.0, 120.0, 180.0, 240.0, 300.0}, routeSegments);
    // The map traffic (TomTom) closes the third and fourth segments.
    routeSegments[2].SetTraffic(traffic::SpeedGroup::TempBlock);
    routeSegments[3].SetTraffic(traffic::SpeedGroup::TempBlock);
    masterRoute.SetRouteSegments(std::move(routeSegments));
    masterRoute.SetSubroteAttrs(vector<Route::SubrouteAttrs>{Route::SubrouteAttrs(
        geometry::PointWithAltitude(routePoints.front(), geometry::kDefaultAltitudeMeters),
        geometry::PointWithAltitude(routePoints.back(), geometry::kDefaultAltitudeMeters), 0,
        routePoints.size() - 1)});

    m_session->SetRouter(make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, buildCounter), nullptr);
    m_session->SetRoutingCallbacks(
        [&routeBuiltSignal](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); },
        nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(routePoints.front(), routePoints.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    // Google sees free flow on both closed segments: one uncertain stretch of two segments.
    vector<RoutingSession::ExternalTrafficSpan> spans(1);
    spans[0].m_points = {routePoints[2], routePoints[3], routePoints[4]};
    spans[0].m_group = traffic::SpeedGroup::G5;
    m_session->SetExternalTraffic(std::move(spans), true /* primary */);

    auto const & segs = m_session->GetRouteForTests()->GetRouteSegments();
    TEST(segs[2].IsUncertainClosure(), ());
    TEST(segs[3].IsUncertainClosure(), ());
    auto const closure = m_session->GetUncertainClosureAhead(100000.0);
    TEST(closure.has_value(), ());

    TEST(!m_session->KeepUncertainClosure(closure->m_id + 1), ("Unknown id"));
    TEST(m_session->KeepUncertainClosure(closure->m_id), ());
    for (size_t i : {size_t{2}, size_t{3}})
    {
      TEST(!segs[i].IsUncertainClosure(), (i));
      TEST_NOT_EQUAL(segs[i].GetTraffic(), traffic::SpeedGroup::TempBlock, (i));
    }
    TEST(!m_session->GetUncertainClosureAhead(100000.0).has_value(), ());

    // Kept for the trip: without Google the TomTom closure still does not come back.
    m_session->SetExternalTraffic({}, true /* primary */);
    TEST_NOT_EQUAL(segs[2].GetTraffic(), traffic::SpeedGroup::TempBlock, ());
    TEST_NOT_EQUAL(segs[3].GetTraffic(), traffic::SpeedGroup::TempBlock, ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsConfirmedKeptClosure)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0}, {0.0, 0.01}, {0.0, 0.02}, {0.0, 0.03}, {0.0, 0.04}, {0.0, 0.05}};

  TimedSignal routeBuiltSignal;
  size_t buildCounter = 0;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();

    Route masterRoute("dummy", routePoints.begin(), routePoints.end(), 78 /* route id */);
    vector<RouteSegment> routeSegments;
    vector<turns::TurnItem> const turns = {{1, turns::CarDirection::None},
                                           {2, turns::CarDirection::None},
                                           {3, turns::CarDirection::None},
                                           {4, turns::CarDirection::None},
                                           {5, turns::CarDirection::ReachedYourDestination}};
    // Distinct real segments, so keeping one closure does not touch the others.
    vector<Segment> const segments = {Segment(0, 1, 0, true), Segment(0, 2, 0, true), Segment(0, 3, 0, true),
                                      Segment(0, 4, 0, true), Segment(0, 5, 0, true)};
    RouteSegmentsFrom(segments, routePoints, turns, {}, routeSegments);
    FillSegmentInfo({60.0, 120.0, 180.0, 240.0, 300.0}, routeSegments);
    // The map traffic (TomTom) closes the third and fourth segments.
    routeSegments[2].SetTraffic(traffic::SpeedGroup::TempBlock);
    routeSegments[3].SetTraffic(traffic::SpeedGroup::TempBlock);
    masterRoute.SetRouteSegments(std::move(routeSegments));
    masterRoute.SetSubroteAttrs(vector<Route::SubrouteAttrs>{Route::SubrouteAttrs(
        geometry::PointWithAltitude(routePoints.front(), geometry::kDefaultAltitudeMeters),
        geometry::PointWithAltitude(routePoints.back(), geometry::kDefaultAltitudeMeters), 0,
        routePoints.size() - 1)});

    m_session->SetRouter(make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, buildCounter), nullptr);
    m_session->SetRoutingCallbacks(
        [&routeBuiltSignal](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); },
        nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(routePoints.front(), routePoints.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    // Google sees free flow on the TomTom closure: uncertain, then kept by the driver.
    vector<RoutingSession::ExternalTrafficSpan> spans(1);
    spans[0].m_points = {routePoints[2], routePoints[3], routePoints[4]};
    spans[0].m_group = traffic::SpeedGroup::G5;
    m_session->SetExternalTraffic(std::move(spans), true /* primary */);
    auto const closure = m_session->GetUncertainClosureAhead(100000.0);
    TEST(closure.has_value(), ());
    TEST(m_session->KeepUncertainClosure(closure->m_id), ());
    TEST(!m_session->GetConfirmedKeptClosureAhead(100000.0).has_value(), ("Not confirmed yet"));

    // Later Google sees traffic stopped there: the kept closure looks real, asked about once more.
    vector<RoutingSession::ExternalTrafficSpan> stopped(1);
    stopped[0].m_points = {routePoints[2], routePoints[3], routePoints[4]};
    stopped[0].m_group = traffic::SpeedGroup::G0;
    m_session->SetExternalTraffic(std::move(stopped), true /* primary */);
    auto const confirmed = m_session->GetConfirmedKeptClosureAhead(100000.0);
    TEST(confirmed.has_value(), ());
    TEST_EQUAL(confirmed->m_id, closure->m_id, ());
    TEST_ALMOST_EQUAL_ABS(confirmed->m_distanceM, closure->m_distanceM, 1.0, ());
    // Still kept until answered.
    auto const & segs = m_session->GetRouteForTests()->GetRouteSegments();
    TEST_NOT_EQUAL(segs[2].GetTraffic(), traffic::SpeedGroup::TempBlock, ());

    // "Keep route": stays kept and is never asked again on this trip.
    m_session->AnswerConfirmedKeptClosure(confirmed->m_id, false /* avoid */);
    TEST(!m_session->GetConfirmedKeptClosureAhead(100000.0).has_value(), ());
    TEST_NOT_EQUAL(segs[2].GetTraffic(), traffic::SpeedGroup::TempBlock, ());
    TEST_NOT_EQUAL(segs[3].GetTraffic(), traffic::SpeedGroup::TempBlock, ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// PiMaps (Google traffic): the session hands Google's groups of the route segments to the routers, and takes them
// back when Google stops or the trip ends.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsGoogleGroupsForRouter)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0}, {0.0, 0.01}, {0.0, 0.02}, {0.0, 0.03}, {0.0, 0.04}, {0.0, 0.05}};
  vector<Segment> const segments = {Segment(0, 1, 0, true), Segment(0, 2, 0, true), Segment(0, 3, 0, true),
                                    Segment(0, 4, 0, true), Segment(0, 5, 0, true)};

  TimedSignal routeBuiltSignal;
  size_t buildCounter = 0;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();

    Route masterRoute("dummy", routePoints.begin(), routePoints.end(), 79 /* route id */);
    vector<RouteSegment> routeSegments;
    vector<turns::TurnItem> const turns = {{1, turns::CarDirection::None},
                                           {2, turns::CarDirection::None},
                                           {3, turns::CarDirection::None},
                                           {4, turns::CarDirection::None},
                                           {5, turns::CarDirection::ReachedYourDestination}};
    RouteSegmentsFrom(segments, routePoints, turns, {}, routeSegments);
    FillSegmentInfo({60.0, 120.0, 180.0, 240.0, 300.0}, routeSegments);
    masterRoute.SetRouteSegments(std::move(routeSegments));
    masterRoute.SetSubroteAttrs(vector<Route::SubrouteAttrs>{Route::SubrouteAttrs(
        geometry::PointWithAltitude(routePoints.front(), geometry::kDefaultAltitudeMeters),
        geometry::PointWithAltitude(routePoints.back(), geometry::kDefaultAltitudeMeters), 0,
        routePoints.size() - 1)});

    m_session->SetRouter(make_unique<DummyRouter>(masterRoute, RouterResultCode::NoError, buildCounter), nullptr);
    m_session->SetRoutingCallbacks(
        [&routeBuiltSignal](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); },
        nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(routePoints.front(), routePoints.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  traffic::TrafficCache const emptyCache;
  auto stash = make_shared<TrafficStash>(emptyCache, make_shared<NumMwmIds>());

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    // Google sees a queue on the third and fourth segments that TomTom does not.
    vector<RoutingSession::ExternalTrafficSpan> spans(1);
    spans[0].m_points = {routePoints[2], routePoints[3], routePoints[4]};
    spans[0].m_group = traffic::SpeedGroup::G1;
    m_session->SetExternalTraffic(std::move(spans), true /* primary */);
    {
      TrafficStash::Guard guard(stash);
      TEST_EQUAL(stash->GetSpeedGroup(segments[2]), traffic::SpeedGroup::G1, ());
      TEST_EQUAL(stash->GetSpeedGroup(segments[3]), traffic::SpeedGroup::G1, ());
      TEST_EQUAL(stash->GetSpeedGroup(segments[0]), traffic::SpeedGroup::Unknown, ());
      // The route keeps TomTom's groups as the map traffic.
      TEST_EQUAL(stash->GetMapSpeedGroup(segments[2]), traffic::SpeedGroup::Unknown, ());
    }

    // Google switched off or suspended: gone for the routers.
    m_session->SetExternalTraffic({}, true /* primary */);
    {
      TrafficStash::Guard guard(stash);
      TEST_EQUAL(stash->GetSpeedGroup(segments[2]), traffic::SpeedGroup::Unknown, ());
    }

    // End of the trip.
    vector<RoutingSession::ExternalTrafficSpan> again(1);
    again[0].m_points = {routePoints[2], routePoints[3]};
    again[0].m_group = traffic::SpeedGroup::G0;
    m_session->SetExternalTraffic(std::move(again), true /* primary */);
    m_session->Reset();
    {
      TrafficStash::Guard guard(stash);
      TEST_EQUAL(stash->GetSpeedGroup(segments[2]), traffic::SpeedGroup::Unknown, ());
    }
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// PiMaps (alternative routes) -----------------------------------------------------------------------------------
namespace
{
// A route of 5 segments along |points| (6 points), with distinct real segments |firstFeature| ... and the times.
Route MakeTestRouteWithFeatures(vector<m2::PointD> const & points, vector<uint32_t> const & features,
                                vector<double> const & times, uint64_t id)
{
  Route route("dummy", points.begin(), points.end(), id);
  vector<RouteSegment> routeSegments;
  vector<turns::TurnItem> const turns = {{1, turns::CarDirection::None},
                                         {2, turns::CarDirection::None},
                                         {3, turns::CarDirection::None},
                                         {4, turns::CarDirection::None},
                                         {5, turns::CarDirection::ReachedYourDestination}};
  vector<Segment> segments;
  for (uint32_t const feature : features)
    segments.emplace_back(0, feature, 0, true);
  RouteSegmentsFrom(segments, points, turns, {}, routeSegments);
  FillSegmentInfo(times, routeSegments);
  route.SetRouteSegments(std::move(routeSegments));
  route.SetSubroteAttrs(vector<Route::SubrouteAttrs>{
      Route::SubrouteAttrs(geometry::PointWithAltitude(points.front(), geometry::kDefaultAltitudeMeters),
                           geometry::PointWithAltitude(points.back(), geometry::kDefaultAltitudeMeters), 0,
                           points.size() - 1)});
  return route;
}

Route MakeTestRoute(vector<m2::PointD> const & points, uint32_t firstFeature, vector<double> const & times,
                    uint64_t id)
{
  return MakeTestRouteWithFeatures(points,
                                   {firstFeature, firstFeature + 1, firstFeature + 2, firstFeature + 3,
                                    firstFeature + 4},
                                   times, id);
}

// Penalty factor of each call with penalties, in order (guarded by the test's mutex).
vector<double> g_penaltyFactors;

// Gives |best| to a normal call, and the next of |alternatives| to a call with penalties (remembering them).
class AlternativesRouter : public IRouter
{
public:
  AlternativesRouter(Route const & best, vector<Route> const & alternatives, std::mutex & mutex,
                     vector<size_t> & penalisedSizes, int alternativeDelayMs = 0)
    : m_best(best)
    , m_alternatives(alternatives)
    , m_mutex(mutex)
    , m_penalisedSizes(penalisedSizes)
    , m_alternativeDelayMs(alternativeDelayMs)
  {
    std::lock_guard lock(m_mutex);
    g_penaltyFactors.clear();
  }

  string GetName() const override { return "dummy"; }
  void ClearState() override {}
  void SetGuides(GuidesTracks && /* guides */) override {}

  RouterResultCode CalculateRoute(Checkpoints const &, m2::PointD const &, bool, RouterDelegate const & delegate,
                                  Route & route) override
  {
    if (!delegate.GetPenalisedSegments())
    {
      route = m_best;
      return RouterResultCode::NoError;
    }
    if (m_alternativeDelayMs > 0)
      std::this_thread::sleep_for(std::chrono::milliseconds(m_alternativeDelayMs));
    std::lock_guard lock(m_mutex);
    m_penalisedSizes.push_back(delegate.GetPenalisedSegments()->size());
    g_penaltyFactors.push_back(delegate.GetPenaltyFactor());
    if (m_next >= m_alternatives.size())
      return RouterResultCode::RouteNotFound;
    route = m_alternatives[m_next++];
    return RouterResultCode::NoError;
  }

  bool FindClosestProjectionToRoad(m2::PointD const &, m2::PointD const &, double, EdgeProj &) override
  {
    return false;
  }

private:
  Route m_best;
  vector<Route> m_alternatives;
  size_t m_next = 0;
  std::mutex & m_mutex;
  vector<size_t> & m_penalisedSizes;
  int m_alternativeDelayMs = 0;
};

// Waits (off the gui thread) until the router got |count| calls with penalties.
void WaitForPenalisedCalls(std::mutex & mutex, vector<size_t> const & sizes, size_t count)
{
  for (int i = 0; i < 100; ++i)
  {
    {
      std::lock_guard lock(mutex);
      if (sizes.size() >= count)
        return;
    }
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
  }
}

vector<m2::PointD> const kAltA = {{0.0, 0.0}, {0.0, 0.01}, {0.0, 0.02}, {0.0, 0.03}, {0.0, 0.04}, {0.0, 0.05}};
// Parallel to A, 0.005 to the east, same start and end.
vector<m2::PointD> const kAltB = {{0.0, 0.0}, {0.005, 0.01}, {0.005, 0.02}, {0.005, 0.03}, {0.005, 0.04},
                                  {0.0, 0.05}};
vector<double> const kAltTimesA = {60.0, 120.0, 180.0, 240.0, 300.0};
}  // namespace

// Two parallel roads: B is found; C is too similar to A (same segments) and is dropped. The second try avoids the
// segments of A and B; a third try (second half of A only) finds nothing more.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsAlternativeFoundAndSimilarDropped)
{
  std::mutex mutex;
  vector<size_t> penalisedSizes;
  Route const best = MakeTestRoute(kAltA, 1, kAltTimesA, 90);
  vector<Route> const alternatives = {MakeTestRoute(kAltB, 11, {70.0, 140.0, 210.0, 280.0, 350.0}, 91),
                                      MakeTestRoute(kAltA, 1, kAltTimesA, 92)};

  TimedSignal routeBuiltSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();
    m_session->SetAlternativesEnabled(true);
    m_session->SetRouter(make_unique<AlternativesRouter>(best, alternatives, mutex, penalisedSizes), nullptr);
    m_session->SetRoutingCallbacks([&](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); }, nullptr,
                                   nullptr, nullptr);
    m_session->BuildRoute(Checkpoints(kAltA.front(), kAltA.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  // Wait for the three tries.
  WaitForPenalisedCalls(mutex, penalisedSizes, 3);
  std::this_thread::sleep_for(std::chrono::milliseconds(200));
  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    {
      std::lock_guard lock(mutex);
      TEST_EQUAL(penalisedSizes.size(), 3, ());
      TEST_EQUAL(penalisedSizes[0], 5, ("B avoids A's segments"));
      TEST_EQUAL(penalisedSizes[1], 10, ("C avoids A's and B's segments"));
      // The third try avoids only the second half of A: some of A's 5 segments, not all.
      TEST_GREATER(penalisedSizes[2], 0, ());
      TEST_LESS(penalisedSizes[2], 5, ());
      // No queue on A: no try around it; then the whole route at 1.4 and 2.1, then the second half at 3.
      TEST_EQUAL(g_penaltyFactors, vector<double>({1.4, 2.1, 3.0}), ());
    }
    auto const & options = m_session->GetRouteOptions();
    TEST_EQUAL(options.size(), 2, ());
    TEST_EQUAL(options[0].m_route->GetRouteId(), 90, ());
    TEST_EQUAL(options[1].m_route->GetRouteId(), 91, ());
    TEST((options[0].m_labels & RoutingSession::RouteOption::kFastest) != 0, ());
    TEST_EQUAL(options[1].m_labels, 0, ());
    TEST_ALMOST_EQUAL_ABS(options[1].m_timeSec, 350.0, 1e-6, ());

    // Picking B makes it the route, without a new calculation.
    TEST(m_session->SelectRouteOption(1), ());
    TEST_EQUAL(m_session->GetRouteForTests()->GetRouteId(), 91, ());
    TEST_EQUAL(m_session->GetSelectedRouteOption(), 1, ());

    // Starting drops the alternatives.
    m_session->EnableFollowMode();
    TEST(m_session->GetRouteOptions().empty(), ());
    TEST_EQUAL(m_session->GetRouteForTests()->GetRouteId(), 91, ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// An alternative more than 30% slower is dropped; with the setting off nothing is looked for.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsAlternativeTooSlowAndOff)
{
  std::mutex mutex;
  vector<size_t> penalisedSizes;
  Route const best = MakeTestRoute(kAltA, 1, kAltTimesA, 95);
  vector<Route> const alternatives = {MakeTestRoute(kAltB, 11, {80.0, 160.0, 240.0, 320.0, 400.0}, 96)};

  TimedSignal routeBuiltSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();
    m_session->SetAlternativesEnabled(true);
    m_session->SetRouter(make_unique<AlternativesRouter>(best, alternatives, mutex, penalisedSizes), nullptr);
    m_session->SetRoutingCallbacks([&](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); }, nullptr,
                                   nullptr, nullptr);
    m_session->BuildRoute(Checkpoints(kAltA.front(), kAltA.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  for (int i = 0; i < 100; ++i)
  {
    {
      std::lock_guard lock(mutex);
      if (penalisedSizes.size() == 2)
        break;
    }
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
  }

  TimedSignal offBuiltSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    TEST_EQUAL(m_session->GetRouteOptions().size(), 1, ("400 s against 300 s: dropped"));
    // Off: a new trip has no options and asks the router nothing more.
    m_session->SetAlternativesEnabled(false);
    m_session->SetRoutingCallbacks([&](Route const &, RouterResultCode) { offBuiltSignal.Signal(); }, nullptr,
                                   nullptr, nullptr);
    m_session->BuildRoute(Checkpoints(kAltA.front(), kAltA.back()), RouterDelegate::kNoTimeout);
  });
  TEST(offBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  std::this_thread::sleep_for(std::chrono::milliseconds(300));
  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    TEST(m_session->GetRouteOptions().empty(), ());
    std::lock_guard lock(mutex);
    TEST_EQUAL(penalisedSizes.size(), 2, ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// 80% shared, but the other 20% is 2.2 km of a different road: a real choice (dev-35: 82% of 22 km dropped).
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsAlternativeLongDifferenceKept)
{
  vector<m2::PointD> const longA = {{0.0, 0.0}, {0.0, 0.02}, {0.0, 0.04}, {0.0, 0.06}, {0.0, 0.08}, {0.0, 0.10}};
  std::mutex mutex;
  vector<size_t> penalisedSizes;
  Route const best = MakeTestRoute(longA, 1, kAltTimesA, 101);
  vector<Route> const alternatives = {
      MakeTestRouteWithFeatures(longA, {1, 2, 33, 4, 5}, {70.0, 140.0, 210.0, 280.0, 350.0}, 102)};

  TimedSignal routeBuiltSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();
    m_session->SetAlternativesEnabled(true);
    m_session->SetRouter(make_unique<AlternativesRouter>(best, alternatives, mutex, penalisedSizes), nullptr);
    m_session->SetRoutingCallbacks([&](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); }, nullptr,
                                   nullptr, nullptr);
    m_session->BuildRoute(Checkpoints(longA.front(), longA.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  WaitForPenalisedCalls(mutex, penalisedSizes, 2);
  std::this_thread::sleep_for(std::chrono::milliseconds(200));

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    auto const & options = m_session->GetRouteOptions();
    TEST_EQUAL(options.size(), 2, ());
    TEST_EQUAL(options[1].m_route->GetRouteId(), 102, ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// Google's answers are remembered segment by segment for every later calculation: B's queue stays known after
// A's answer comes in, a "not slow" answer for A takes A's queue away, and Google off forgets everything.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsGoogleTrafficMemory)
{
  std::mutex mutex;
  vector<size_t> penalisedSizes;
  Route const best = MakeTestRoute(kAltA, 1, kAltTimesA, 103);
  vector<Route> const alternatives = {MakeTestRoute(kAltB, 11, {70.0, 140.0, 210.0, 280.0, 350.0}, 104)};

  TimedSignal routeBuiltSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();
    m_session->SetAlternativesEnabled(true);
    m_session->SetRouter(make_unique<AlternativesRouter>(best, alternatives, mutex, penalisedSizes), nullptr);
    m_session->SetRoutingCallbacks([&](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); }, nullptr,
                                   nullptr, nullptr);
    m_session->BuildRoute(Checkpoints(kAltA.front(), kAltA.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  WaitForPenalisedCalls(mutex, penalisedSizes, 2);
  std::this_thread::sleep_for(std::chrono::milliseconds(200));

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    TEST_EQUAL(m_session->GetRouteOptions().size(), 2, ());
    auto const countFeatures = [](uint32_t from, uint32_t to, traffic::SpeedGroup group)
    {
      size_t n = 0;
      for (auto const & [segment, g] : TrafficStash::GetExternalGroupsForTests())
        if (segment.GetFeatureId() >= from && segment.GetFeatureId() <= to && g == group)
          ++n;
      return n;
    };

    // Google for B (not selected): a queue on all of B.
    vector<RoutingSession::ExternalTrafficSpan> spansB(1);
    spansB[0].m_points = kAltB;
    spansB[0].m_group = traffic::SpeedGroup::G1;
    m_session->SetRouteOptionTraffic(1, std::move(spansB));
    TEST_EQUAL(countFeatures(11, 15, traffic::SpeedGroup::G1), 5, ());
    TEST(TrafficStash::IsExternalPrimaryForTests(), ());

    // Google for A: slow too. B's queue is still known.
    vector<RoutingSession::ExternalTrafficSpan> spansA(1);
    spansA[0].m_points = kAltA;
    spansA[0].m_group = traffic::SpeedGroup::G2;
    m_session->SetExternalTraffic(std::move(spansA), true /* primary */);
    TEST_EQUAL(countFeatures(1, 5, traffic::SpeedGroup::G2), 5, ());
    TEST_EQUAL(countFeatures(11, 15, traffic::SpeedGroup::G1), 5, ());

    // A new answer for A with nothing slow: A's queue goes, B's stays.
    m_session->SetExternalTraffic({}, true /* primary */);
    TEST_EQUAL(countFeatures(1, 5, traffic::SpeedGroup::G2), 0, ());
    TEST_EQUAL(countFeatures(11, 15, traffic::SpeedGroup::G1), 5, ());

    // Google off (or stale): nothing is left.
    m_session->SetExternalTraffic({}, false /* primary */);
    TEST(TrafficStash::GetExternalGroupsForTests().empty(), ());
    TEST(!TrafficStash::IsExternalPrimaryForTests(), ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// A queue on A (segments 2 and 3): the first try makes only that stretch, plus 1 km each side, heavier, and a
// way around it that is 2 min faster is kept although it differs by one segment only.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsAlternativeAroundQueue)
{
  std::mutex mutex;
  vector<size_t> penalisedSizes;
  Route best = MakeTestRoute(kAltA, 1, {60.0, 120.0, 480.0, 540.0, 600.0}, 105);
  best.GetRouteSegments()[2].SetTraffic(traffic::SpeedGroup::G1);
  vector<Route> const alternatives = {
      MakeTestRouteWithFeatures(kAltA, {1, 2, 43, 4, 5}, {60.0, 120.0, 360.0, 420.0, 480.0}, 106)};

  TimedSignal routeBuiltSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();
    m_session->SetAlternativesEnabled(true);
    m_session->SetRouter(make_unique<AlternativesRouter>(best, alternatives, mutex, penalisedSizes), nullptr);
    m_session->SetRoutingCallbacks([&](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); }, nullptr,
                                   nullptr, nullptr);
    m_session->BuildRoute(Checkpoints(kAltA.front(), kAltA.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  WaitForPenalisedCalls(mutex, penalisedSizes, 2);
  std::this_thread::sleep_for(std::chrono::milliseconds(200));

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    {
      std::lock_guard lock(mutex);
      TEST_GREATER_OR_EQUAL(g_penaltyFactors.size(), 1, ());
      TEST_ALMOST_EQUAL_ABS(g_penaltyFactors[0], 4.0, 1e-9, ("the first try goes around the queue"));
      // Segment 2 is the queue (2.2-3.3 km); 1 km each side reaches segments 1 and 3.
      TEST_EQUAL(penalisedSizes[0], 3, ());
    }
    auto const & options = m_session->GetRouteOptions();
    TEST_EQUAL(options.size(), 2, ());
    TEST_EQUAL(options[1].m_route->GetRouteId(), 106, ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// B arrives 2 min faster than A: it becomes the selected route by itself, so "Start" right away goes with it.
// The cards keep their order (A stays first).
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsFastestSelectedByItself)
{
  std::mutex mutex;
  vector<size_t> penalisedSizes;
  Route const best = MakeTestRoute(kAltA, 1, kAltTimesA, 107);
  vector<Route> const alternatives = {MakeTestRoute(kAltB, 11, {36.0, 72.0, 108.0, 144.0, 180.0}, 108)};

  TimedSignal routeBuiltSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();
    m_session->SetAlternativesEnabled(true);
    m_session->SetRouter(make_unique<AlternativesRouter>(best, alternatives, mutex, penalisedSizes), nullptr);
    m_session->SetRoutingCallbacks([&](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); }, nullptr,
                                   nullptr, nullptr);
    m_session->BuildRoute(Checkpoints(kAltA.front(), kAltA.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  WaitForPenalisedCalls(mutex, penalisedSizes, 2);
  std::this_thread::sleep_for(std::chrono::milliseconds(200));

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    auto const & options = m_session->GetRouteOptions();
    TEST_EQUAL(options.size(), 2, ());
    TEST_EQUAL(options[0].m_route->GetRouteId(), 107, ("the cards keep their order"));
    TEST_EQUAL(m_session->GetSelectedRouteOption(), 1, ());
    TEST_EQUAL(m_session->GetRouteForTests()->GetRouteId(), 108, ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// The user tapped A before B arrived: B, although faster, does not take the selection away.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsUserChoiceKept)
{
  std::mutex mutex;
  vector<size_t> penalisedSizes;
  Route const best = MakeTestRoute(kAltA, 1, kAltTimesA, 109);
  vector<Route> const alternatives = {MakeTestRoute(kAltB, 11, {36.0, 72.0, 108.0, 144.0, 180.0}, 110)};

  TimedSignal routeBuiltSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();
    m_session->SetAlternativesEnabled(true);
    m_session->SetRouter(make_unique<AlternativesRouter>(best, alternatives, mutex, penalisedSizes,
                                                         300 /* alternativeDelayMs */),
                         nullptr);
    m_session->SetRoutingCallbacks([&](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); }, nullptr,
                                   nullptr, nullptr);
    m_session->BuildRoute(Checkpoints(kAltA.front(), kAltA.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  TimedSignal pickedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    TEST(m_session->SelectRouteOption(0), ("a tap on A"));
    pickedSignal.Signal();
  });
  TEST(pickedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Not picked."));
  WaitForPenalisedCalls(mutex, penalisedSizes, 2);
  std::this_thread::sleep_for(std::chrono::milliseconds(400));

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    TEST_EQUAL(m_session->GetRouteOptions().size(), 2, ());
    TEST((m_session->GetRouteOptions()[1].m_labels & RoutingSession::RouteOption::kFastest) != 0, ());
    TEST_EQUAL(m_session->GetSelectedRouteOption(), 0, ("the user's choice stays"));
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// PiMaps (A4): when a faster route found while driving is worth a question.
UNIT_TEST(PiMapsFasterRouteDecider)
{
  using Clock = FasterRouteDecider::Clock;
  auto const way = [](uint32_t firstFeature, double gainSec)
  {
    FasterRouteDecider::Candidate c;
    c.m_gainSec = gainSec;
    c.m_remainingSec = 20 * 60;
    c.m_differentM = 2000;
    for (uint32_t f = firstFeature; f < firstFeature + 10; ++f)
      c.m_segments.emplace_back(Segment(0, f, 0, true), 500.0);
    return c;
  };
  FasterRouteDecider d;
  Clock::time_point const t0 = Clock::now();

  TEST(!d.ShouldOffer(way(1, 2 * 60), t0), ("2 min on 20: not worth it"));
  TEST(d.ShouldOffer(way(1, 4 * 60), t0), ("4 min on 20: asked"));
  // 8% of a long trip is more than 3 min: 4 min on 60 is not enough, 5 min is.
  auto longTrip = way(1, 4 * 60);
  longTrip.m_remainingSec = 60 * 60;
  TEST(!d.ShouldOffer(longTrip, t0), ());
  longTrip.m_gainSec = 5 * 60;
  TEST(d.ShouldOffer(longTrip, t0), ());
  // Less than 500 m of different road: the same way, not a choice.
  auto same = way(1, 6 * 60);
  same.m_differentM = 300;
  TEST(!d.ShouldOffer(same, t0), ());

  // Declined: the same way is not asked again for 10 min...
  d.Declined(way(1, 4 * 60), t0);
  TEST(!d.ShouldOffer(way(1, 4 * 60), t0 + std::chrono::minutes(5)), ());
  TEST(!d.ShouldOffer(way(1, 6 * 60), t0 + std::chrono::minutes(5)), ("2 min more is not enough"));
  // ...unless its gain grew by 3 min more...
  TEST(d.ShouldOffer(way(1, 7 * 60), t0 + std::chrono::minutes(5)), ());
  // ...and another way is asked about at once.
  TEST(d.ShouldOffer(way(100, 4 * 60), t0 + std::chrono::minutes(5)), ());
  // After 10 min the same way can be asked again.
  TEST(d.ShouldOffer(way(1, 4 * 60), t0 + std::chrono::minutes(11)), ());
  d.Reset();
  TEST(d.ShouldOffer(way(1, 4 * 60), t0), ());
}

// PiMaps: in a car, coarse fixes (more than 40 m) never count as leaving the route: in a tunnel queue (dev-40)
// 400-500 m phone fixes started two false re-plans. Precise fixes as far off still do.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsCoarseFixesDoNotLeaveRoute)
{
  vector<m2::PointD> const routePoints = {{0.0, 0.0}, {0.0, 0.01}, {0.0, 0.02}, {0.0, 0.03}, {0.0, 0.04}};
  BuildPiMapsTestRoute(*this, routePoints);

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    m_session->SetRoutingSettings(GetRoutingSettings(VehicleType::Car));
    m_session->EnableFollowMode();
    for (double lat : {0.002, 0.004, 0.006})
      TEST_EQUAL(m_session->OnLocationPositionChanged(PiMapsFix(0.0, lat)), SessionState::OnRoute, (lat));

    // 20 fixes 300 m beside the route, accuracy 60 m, moving away: no rebuild.
    for (int i = 0; i < 20; ++i)
    {
      auto fix = PiMapsFix(0.0027 + 0.0002 * i, 0.007 + 0.0002 * i);
      fix.m_horizontalAccuracy = 60.0;
      TEST_NOT_EQUAL(m_session->OnLocationPositionChanged(fix), SessionState::RouteNeedsRebuild, (i));
    }
    // The same with accuracy 5 m: the route is left.
    bool rebuild = false;
    for (int i = 0; i < 20 && !rebuild; ++i)
      rebuild = m_session->OnLocationPositionChanged(PiMapsFix(0.0027 + 0.0003 * i, 0.012 + 0.0003 * i)) ==
                SessionState::RouteNeedsRebuild;
    TEST(rebuild, ("precise fixes off the route still start a rebuild"));
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// A roundabout of 25 m radius entered from the south; the route takes the 1st exit (east). A closure on the 2nd exit
// (30 degrees further round) starts 13 m from the route but leaves it at once: not on the route. A closure on the
// 1st exit runs along the route: on the route.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsIncidentLineOnRoundabout)
{
  auto const m = [](double x, double y) { return m2::PointD(x / 111320.0, y / 111320.0); };
  double const r = 25.0;
  vector<m2::PointD> routePoints = {m(0, -300), m(0, -r)};
  for (double deg : {-60.0, -30.0, 0.0})
    routePoints.push_back(m(r * cos(deg * math::pi / 180.0), r * sin(deg * math::pi / 180.0)));
  routePoints.push_back(m(80, 0));
  routePoints.push_back(m(400, 0));
  BuildPiMapsTestRoute(*this, routePoints);

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    using P = RoutingSession::IncidentLinePoint;
    // 2nd exit: from the ring at 30 degrees, outwards (bearing 60 degrees from north).
    double const ox = r * cos(math::pi / 6.0), oy = r * sin(math::pi / 6.0);
    double const ux = sin(math::pi / 3.0), uy = cos(math::pi / 3.0);
    vector<P> secondExit;
    for (double in : {0.0, 30.0, 60.0, 100.0})
      secondExit.push_back({m(ox + ux * in, oy + uy * in), 60.0, in});
    size_t matched = 0;
    TEST_EQUAL(m_session->GetIncidentLineAheadOnRoute(secondExit, 5000.0, matched), -1.0, ());
    TEST_EQUAL(matched, 1, ("only the start of the 2nd exit is next to the route"));

    // 1st exit: along the route eastwards.
    vector<P> firstExit;
    for (double in : {0.0, 30.0, 60.0, 100.0})
      firstExit.push_back({m(r + in, 0), 90.0, in});
    TEST_GREATER_OR_EQUAL(m_session->GetIncidentLineAheadOnRoute(firstExit, 5000.0, matched), 0.0, ());
    TEST_EQUAL(matched, 4, ());

    // The same line the other way (opposite carriageway): not on the route.
    vector<P> opposite;
    for (double in : {0.0, 30.0, 60.0, 100.0})
      opposite.push_back({m(r + 100 - in, 0), 270.0, in});
    TEST_EQUAL(m_session->GetIncidentLineAheadOnRoute(opposite, 5000.0, matched), -1.0, ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// The same route asked twice in a row (Android Auto did): the alternatives of the second still arrive.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsAlternativeAfterDoubleBuild)
{
  std::mutex mutex;
  vector<size_t> penalisedSizes;
  Route const best = MakeTestRoute(kAltA, 1, kAltTimesA, 97);
  vector<Route> const alternatives = {MakeTestRoute(kAltB, 11, {70.0, 140.0, 210.0, 280.0, 350.0}, 98)};

  TimedSignal routeBuiltSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();
    m_session->SetAlternativesEnabled(true);
    m_session->SetRouter(make_unique<AlternativesRouter>(best, alternatives, mutex, penalisedSizes), nullptr);
    m_session->SetRoutingCallbacks([&](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); }, nullptr,
                                   nullptr, nullptr);
    m_session->BuildRoute(Checkpoints(kAltA.front(), kAltA.back()), RouterDelegate::kNoTimeout);
    m_session->BuildRoute(Checkpoints(kAltA.front(), kAltA.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  WaitForPenalisedCalls(mutex, penalisedSizes, 2);

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    auto const & options = m_session->GetRouteOptions();
    TEST_EQUAL(options.size(), 2, ());
    TEST_EQUAL(options[1].m_route->GetRouteId(), 98, ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}

// A position on the route during the preview sets the state to OnRoute (not following): the alternative is still
// kept and can be selected. This is what dropped every alternative on the road.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, PiMapsAlternativeWithPositionInPreview)
{
  std::mutex mutex;
  vector<size_t> penalisedSizes;
  Route const best = MakeTestRoute(kAltA, 1, kAltTimesA, 99);
  vector<Route> const alternatives = {MakeTestRoute(kAltB, 11, {70.0, 140.0, 210.0, 280.0, 350.0}, 100)};

  TimedSignal routeBuiltSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    InitRoutingSession();
    m_session->SetAlternativesEnabled(true);
    m_session->SetRouter(make_unique<AlternativesRouter>(best, alternatives, mutex, penalisedSizes,
                                                         300 /* alternativeDelayMs */),
                         nullptr);
    m_session->SetRoutingCallbacks([&](Route const &, RouterResultCode) { routeBuiltSignal.Signal(); }, nullptr,
                                   nullptr, nullptr);
    m_session->BuildRoute(Checkpoints(kAltA.front(), kAltA.back()), RouterDelegate::kNoTimeout);
  });
  TEST(routeBuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  TimedSignal movedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    location::GpsInfo info;
    info.m_horizontalAccuracy = 5.0;
    info.m_verticalAccuracy = 5.0;
    info.m_longitude = 0.0;
    info.m_latitude = 0.001;
    info.m_speed = measurement_utils::KmphToMps(30);
    TEST_EQUAL(m_session->OnLocationPositionChanged(info), SessionState::OnRoute, ());
    TEST(!m_session->IsFollowing(), ());
    movedSignal.Signal();
  });
  TEST(movedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Position was not set."));
  WaitForPenalisedCalls(mutex, penalisedSizes, 2);

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&, this]()
  {
    TEST_EQUAL(m_session->GetRouteOptions().size(), 2, ());
    TEST(m_session->SelectRouteOption(1), ());
    TEST_EQUAL(m_session->GetRouteForTests()->GetRouteId(), 100, ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Checks were not run."));
}
}  // namespace routing_session_test
