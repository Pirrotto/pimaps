#include "testing/testing.hpp"

#include "generator/generator_tests_support/routing_helpers.hpp"

#include "routing/routing_tests/index_graph_tools.hpp"

#include "routing/fake_ending.hpp"
#include "routing/geometry.hpp"
#include "routing/index_graph.hpp"
#include "routing/index_graph_starter.hpp"
#include "routing/routing_session.hpp"
#include "routing/traffic_stash.hpp"

#include "geometry/mercator.hpp"

#include "routing_common/car_model.hpp"

#include "indexer/classificator_loader.hpp"

#include "geometry/point2d.hpp"

#include "routing/base/astar_algorithm.hpp"

#include <memory>
#include <unordered_set>
#include <vector>

namespace applying_traffic_test
{
using namespace routing;
using namespace routing_test;
using namespace std;
using namespace traffic;

// @TODO(bykoianko) When PR with applying restricions is merged BuildXXGraph()
// should be moved to "routing/routing_tests/index_graph_tools.hpp" and it should
// be used by applying_traffic_test.cpp and cumulative_restriction_test.cpp.

//                        Finish
//  3        *              *
//             ↖          ↗
//              F5     F6
//                ↖   ↗
// 2 *              *
//    ↖          ↗   ↖
//      F2      F3      F4
//        ↖  ↗           ↖
// 1        *               *
//        ↗  ↖             ^
//      F0      F1          F8
//    ↗          ↖         |
// 0 *              *--F7--->*
//                  ^
//                  F9
//                  |
//-1                *
//   0       1      2       3
//                Start
//
// Note. This graph consists of 10 one segment directed features.
unique_ptr<WorldGraph> BuildXXGraph(shared_ptr<EdgeEstimator> estimator)
{
  unique_ptr<TestGeometryLoader> loader = make_unique<TestGeometryLoader>();
  loader->AddRoad(0 /* featureId */, true /* oneWay */, 1.0 /* speed */,
                  RoadGeometry::Points({{0.0, 0.0}, {1.0, 1.0}}));
  loader->AddRoad(1 /* featureId */, true /* oneWay */, 1.0 /* speed */,
                  RoadGeometry::Points({{2.0, 0.0}, {1.0, 1.0}}));
  loader->AddRoad(2 /* featureId */, true /* oneWay */, 1.0 /* speed */,
                  RoadGeometry::Points({{1.0, 1.0}, {0.0, 2.0}}));
  loader->AddRoad(3 /* featureId */, true /* oneWay */, 1.0 /* speed */,
                  RoadGeometry::Points({{1.0, 1.0}, {2.0, 2.0}}));
  loader->AddRoad(4 /* featureId */, true /* oneWay */, 1.0 /* speed */,
                  RoadGeometry::Points({{3.0, 1.0}, {2.0, 2.0}}));
  loader->AddRoad(5 /* featureId */, true /* oneWay */, 1.0 /* speed */,
                  RoadGeometry::Points({{2.0, 2.0}, {1.0, 3.0}}));
  loader->AddRoad(6 /* featureId */, true /* oneWay */, 1.0 /* speed */,
                  RoadGeometry::Points({{2.0, 2.0}, {3.0, 3.0}}));
  loader->AddRoad(7 /* featureId */, true /* oneWay */, 1.0 /* speed */,
                  RoadGeometry::Points({{2.0, 0.0}, {3.0, 0.0}}));
  loader->AddRoad(8 /* featureId */, true /* oneWay */, 1.0 /* speed */,
                  RoadGeometry::Points({{3.0, 0.0}, {3.0, 1.0}}));
  loader->AddRoad(9 /* featureId */, true /* oneWay */, 1.0 /* speed */,
                  RoadGeometry::Points({{2.0, -1.0}, {2.0, 0.0}}));

  vector<Joint> const joints = {
      MakeJoint({{0 /* feature id */, 0 /* point id */}}), /* joint at point (0, 0) */
      MakeJoint({{1, 0}, {7, 0}, {9, 1}}),                 /* joint at point (2, 0) */
      MakeJoint({{0, 1}, {1, 1}, {2, 0}, {3, 0}}),         /* joint at point (1, 1) */
      MakeJoint({{2, 1}}),                                 /* joint at point (0, 2) */
      MakeJoint({{3, 1}, {4, 1}, {5, 0}, {6, 0}}),         /* joint at point (2, 2) */
      MakeJoint({{4, 0}, {8, 1}}),                         /* joint at point (3, 1) */
      MakeJoint({{5, 1}}),                                 /* joint at point (1, 3) */
      MakeJoint({{6, 1}}),                                 /* joint at point (3, 3) */
      MakeJoint({{7, 1}, {8, 0}}),                         /* joint at point (3, 0) */
  };

  return BuildWorldGraph(std::move(loader), estimator, joints);
}

class ApplyingTrafficTest
{
public:
  ApplyingTrafficTest()
  {
    classificator::Load();
    auto numMwmIds = make_shared<NumMwmIds>();
    m_trafficStash = make_shared<TrafficStash>(m_trafficCache, numMwmIds);
    m_estimator = CreateEstimatorForCar(m_trafficStash);
  }

  void SetTrafficColoring(shared_ptr<TrafficInfo::Coloring const> coloring)
  {
    m_trafficStash->SetColoring(kTestNumMwmId, coloring);
  }

  shared_ptr<EdgeEstimator> GetEstimator() const { return m_estimator; }

  shared_ptr<TrafficStash> GetTrafficStash() const { return m_trafficStash; }

private:
  TrafficCache m_trafficCache;
  shared_ptr<EdgeEstimator> m_estimator;
  shared_ptr<TrafficStash> m_trafficStash;
};

using Algorithm = AStarAlgorithm<Segment, SegmentEdge, RouteWeight>;

// Route through XX graph without any traffic info.
UNIT_CLASS_TEST(ApplyingTrafficTest, XXGraph_EmptyTrafficColoring)
{
  TEST(!GetTrafficStash()->Has(kTestNumMwmId), ());

  unique_ptr<WorldGraph> graph = BuildXXGraph(GetEstimator());
  auto const start = MakeFakeEnding(9 /* featureId */, 0 /* segmentIdx */, m2::PointD(2.0, -1.0), *graph);
  auto const finish = MakeFakeEnding(6, 0, m2::PointD(3.0, 3.0), *graph);
  auto starter = MakeStarter(start, finish, *graph);
  vector<m2::PointD> const expectedGeom = {{2 /* x */, -1 /* y */}, {2, 0}, {1, 1}, {2, 2}, {3, 3}};
  TestRouteGeometry(*starter, Algorithm::Result::OK, expectedGeom);
}

// Route through XX graph with SpeedGroup::G0 on F3.
UNIT_CLASS_TEST(ApplyingTrafficTest, XXGraph_G0onF3)
{
  TrafficInfo::Coloring const coloring = {
      {{3 /* feature id */, 0 /* segment id */, TrafficInfo::RoadSegmentId::kForwardDirection}, SpeedGroup::G0}};
  SetTrafficColoring(make_shared<TrafficInfo::Coloring const>(coloring));

  unique_ptr<WorldGraph> graph = BuildXXGraph(GetEstimator());
  auto const start = MakeFakeEnding(9 /* featureId */, 0 /* segmentIdx */, m2::PointD(2.0, -1.0), *graph);
  auto const finish = MakeFakeEnding(6, 0, m2::PointD(3.0, 3.0), *graph);
  auto starter = MakeStarter(start, finish, *graph);
  vector<m2::PointD> const expectedGeom = {{2 /* x */, -1 /* y */}, {2, 0}, {3, 0}, {3, 1}, {2, 2}, {3, 3}};
  TestRouteGeometry(*starter, Algorithm::Result::OK, expectedGeom);
}

// Route through XX graph with SpeedGroup::TempBlock on F3.
UNIT_CLASS_TEST(ApplyingTrafficTest, XXGraph_TempBlockonF3)
{
  TrafficInfo::Coloring const coloring = {
      {{3 /* feature id */, 0 /* segment id */, TrafficInfo::RoadSegmentId::kForwardDirection}, SpeedGroup::TempBlock}};
  SetTrafficColoring(make_shared<TrafficInfo::Coloring const>(coloring));

  unique_ptr<WorldGraph> graph = BuildXXGraph(GetEstimator());
  auto const start = MakeFakeEnding(9 /* featureId */, 0 /* segmentIdx */, m2::PointD(2.0, -1.0), *graph);
  auto const finish = MakeFakeEnding(6, 0, m2::PointD(3.0, 3.0), *graph);
  auto starter = MakeStarter(start, finish, *graph);
  vector<m2::PointD> const expectedGeom = {{2 /* x */, -1 /* y */}, {2, 0}, {3, 0}, {3, 1}, {2, 2}, {3, 3}};
  TestRouteGeometry(*starter, Algorithm::Result::OK, expectedGeom);
}

// Route through XX graph with SpeedGroup::G0 in reverse direction on F3.
UNIT_CLASS_TEST(ApplyingTrafficTest, XXGraph_G0onF3ReverseDir)
{
  TrafficInfo::Coloring const coloring = {
      {{3 /* feature id */, 0 /* segment id */, TrafficInfo::RoadSegmentId::kReverseDirection}, SpeedGroup::G0}};
  SetTrafficColoring(make_shared<TrafficInfo::Coloring const>(coloring));

  unique_ptr<WorldGraph> graph = BuildXXGraph(GetEstimator());
  auto const start = MakeFakeEnding(9 /* featureId */, 0 /* segmentIdx */, m2::PointD(2.0, -1.0), *graph);
  auto const finish = MakeFakeEnding(6, 0, m2::PointD(3.0, 3.0), *graph);
  auto starter = MakeStarter(start, finish, *graph);
  vector<m2::PointD> const expectedGeom = {{2 /* x */, -1 /* y */}, {2, 0}, {1, 1}, {2, 2}, {3, 3}};
  TestRouteGeometry(*starter, Algorithm::Result::OK, expectedGeom);
}

// Route through XX graph SpeedGroup::G1 on F3 and F6, SpeedGroup::G4 on F8 and F4.
UNIT_CLASS_TEST(ApplyingTrafficTest, XXGraph_G0onF3andF6andG4onF8andF4)
{
  TrafficInfo::Coloring const coloring = {
      {{3 /* feature id */, 0 /* segment id */, TrafficInfo::RoadSegmentId::kForwardDirection}, SpeedGroup::G0},
      {{6 /* feature id */, 0 /* segment id */, TrafficInfo::RoadSegmentId::kForwardDirection}, SpeedGroup::G0},
      {{8 /* feature id */, 0 /* segment id */, TrafficInfo::RoadSegmentId::kForwardDirection}, SpeedGroup::G4},
      {{7 /* feature id */, 0 /* segment id */, TrafficInfo::RoadSegmentId::kForwardDirection}, SpeedGroup::G4}};
  SetTrafficColoring(make_shared<TrafficInfo::Coloring const>(coloring));

  unique_ptr<WorldGraph> graph = BuildXXGraph(GetEstimator());
  auto const start = MakeFakeEnding(9 /* featureId */, 0 /* segmentIdx */, m2::PointD(2.0, -1.0), *graph);
  auto const finish = MakeFakeEnding(6, 0, m2::PointD(3.0, 3.0), *graph);
  auto starter = MakeStarter(start, finish, *graph);
  vector<m2::PointD> const expectedGeom = {{2 /* x */, -1 /* y */}, {2, 0}, {3, 0}, {3, 1}, {2, 2}, {3, 3}};
  TestRouteGeometry(*starter, Algorithm::Result::OK, expectedGeom);
}

// Route through XX graph with changing traffic.
UNIT_CLASS_TEST(ApplyingTrafficTest, XXGraph_ChangingTraffic)
{
  // No trafic at all.
  TEST(!GetTrafficStash()->Has(kTestNumMwmId), ());

  unique_ptr<WorldGraph> graph = BuildXXGraph(GetEstimator());
  auto const start = MakeFakeEnding(9 /* featureId */, 0 /* segmentIdx */, m2::PointD(2.0, -1.0), *graph);
  auto const finish = MakeFakeEnding(6, 0, m2::PointD(3.0, 3.0), *graph);
  auto starter = MakeStarter(start, finish, *graph);
  vector<m2::PointD> const noTrafficGeom = {{2 /* x */, -1 /* y */}, {2, 0}, {1, 1}, {2, 2}, {3, 3}};
  {
    TestRouteGeometry(*starter, Algorithm::Result::OK, noTrafficGeom);
  }

  // Heavy traffic (SpeedGroup::G0) on F3.
  TrafficInfo::Coloring const coloringHeavyF3 = {
      {{3 /* feature id */, 0 /* segment id */, TrafficInfo::RoadSegmentId::kForwardDirection}, SpeedGroup::G0}};
  SetTrafficColoring(make_shared<TrafficInfo::Coloring const>(coloringHeavyF3));
  {
    vector<m2::PointD> const heavyF3Geom = {{2 /* x */, -1 /* y */}, {2, 0}, {3, 0}, {3, 1}, {2, 2}, {3, 3}};
    TestRouteGeometry(*starter, Algorithm::Result::OK, heavyF3Geom);
  }

  // Overloading traffic jam on F3. Middle traffic (SpeedGroup::G3) on F1, F3, F4, F7 and F8.
  TrafficInfo::Coloring const coloringMiddleF1F3F4F7F8 = {
      {{1 /* feature id */, 0 /* segment id */, TrafficInfo::RoadSegmentId::kForwardDirection}, SpeedGroup::G3},
      {{3 /* feature id */, 0 /* segment id */, TrafficInfo::RoadSegmentId::kForwardDirection}, SpeedGroup::G3},
      {{4 /* feature id */, 0 /* segment id */, TrafficInfo::RoadSegmentId::kForwardDirection}, SpeedGroup::G3},
      {{7 /* feature id */, 0 /* segment id */, TrafficInfo::RoadSegmentId::kForwardDirection}, SpeedGroup::G3},
      {{8 /* feature id */, 0 /* segment id */, TrafficInfo::RoadSegmentId::kForwardDirection}, SpeedGroup::G3}};
  SetTrafficColoring(make_shared<TrafficInfo::Coloring const>(coloringMiddleF1F3F4F7F8));
  {
    TestRouteGeometry(*starter, Algorithm::Result::OK, noTrafficGeom);
  }
}

// PiMaps (Google traffic): the outside source in the router's weights. These do not build a graph (the car model
// needs the classificator data, which the CI test run lacks): they check the stash and the car estimator directly.
namespace
{
Segment const kSeg(kTestNumMwmId, 3 /* featureId */, 0 /* segmentIdx */, true /* forward */);

shared_ptr<TrafficStash> MakeStash(TrafficCache const & cache)
{
  return make_shared<TrafficStash>(cache, make_shared<NumMwmIds>());
}

// Router weight of |kSeg| on a 60 km/h road of about 1 km, with whatever the stash holds.
double WeightOf(shared_ptr<TrafficStash> const & stash)
{
  auto const estimator = EdgeEstimator::Create(VehicleType::Car, 90.0 /* maxWeighSpeedKMpH */,
                                               SpeedKMpH(10.0 /* weight */, 10.0 /* eta */), stash,
                                               nullptr /* dataSource */, nullptr /* numMwmIds */);
  RoadGeometry const road(true /* oneWay */, 60.0, 60.0, RoadGeometry::Points({{0.0, 0.0}, {0.0, 0.009}}));
  TrafficStash::Guard guard(stash);
  return estimator->CalcSegmentWeight(kSeg, road, EdgeEstimator::Purpose::Weight);
}
}  // namespace

// A queue only Google sees (TomTom has nothing): the router's weight goes up.
UNIT_TEST(PiMapsGoogleOnlyQueueRaisesWeight)
{
  TrafficCache const cache;
  auto const stash = MakeStash(cache);
  TrafficStash::SetExternalGroups({}, false /* primary */);
  double const free = WeightOf(stash);

  TrafficStash::SetExternalGroups({{kSeg, SpeedGroup::G0}}, true /* primary */);
  {
    TrafficStash::Guard guard(stash);
    TEST_EQUAL(stash->GetMapSpeedGroup(kSeg), SpeedGroup::Unknown, ());
    TEST_EQUAL(stash->GetSpeedGroup(kSeg), SpeedGroup::G0, ());
  }
  TEST_GREATER(WeightOf(stash), 3.0 * free, ());

  // Google switched off: no effect.
  TrafficStash::SetExternalGroups({}, true /* primary */);
  TEST_ALMOST_EQUAL_ULPS(WeightOf(stash), free, ());
}

// A TomTom closure stays a closure even if Google sees free flow there.
UNIT_TEST(PiMapsTomTomClosureBeatsGoogle)
{
  TrafficCache const cache;
  auto const stash = MakeStash(cache);
  TrafficInfo::Coloring const coloring = {
      {{3 /* feature id */, 0 /* segment id */, TrafficInfo::RoadSegmentId::kForwardDirection}, SpeedGroup::TempBlock}};
  TrafficStash::SetExternalGroups({{kSeg, SpeedGroup::G5}}, true /* primary */);
  {
    TrafficStash::Guard guard(stash);
    stash->SetColoring(kTestNumMwmId, make_shared<TrafficInfo::Coloring const>(coloring));
    TEST_EQUAL(stash->GetSpeedGroup(kSeg), SpeedGroup::TempBlock, ());
  }
  TrafficStash::SetExternalGroups({}, false /* primary */);
}

// Google as the main source replaces TomTom; as a secondary source the worse of the two counts.
UNIT_TEST(PiMapsGooglePrimaryOrWorse)
{
  TrafficCache const cache;
  auto const stash = MakeStash(cache);
  TrafficInfo::Coloring const coloring = {
      {{3 /* feature id */, 0 /* segment id */, TrafficInfo::RoadSegmentId::kForwardDirection}, SpeedGroup::G1}};
  auto const shared = make_shared<TrafficInfo::Coloring const>(coloring);
  auto const check = [&](SpeedGroup google, bool primary, SpeedGroup expected)
  {
    TrafficStash::SetExternalGroups({{kSeg, google}}, primary);
    TrafficStash::Guard guard(stash);
    stash->SetColoring(kTestNumMwmId, shared);
    TEST_EQUAL(stash->GetMapSpeedGroup(kSeg), SpeedGroup::G1, ());
    TEST_EQUAL(stash->GetSpeedGroup(kSeg), expected, (google, primary));
  };
  check(SpeedGroup::G5, true /* primary */, SpeedGroup::G5);
  check(SpeedGroup::G5, false /* primary */, SpeedGroup::G1);
  check(SpeedGroup::G0, false /* primary */, SpeedGroup::G0);
  TrafficStash::SetExternalGroups({}, false /* primary */);
}

// PiMaps (alternative routes): the penalty changes the route choice, never the time.
UNIT_TEST(PiMapsPenaltyWeightNotEta)
{
  TrafficCache const cache;
  auto const stash = MakeStash(cache);
  auto const estimator = EdgeEstimator::Create(VehicleType::Car, 90.0 /* maxWeighSpeedKMpH */,
                                               SpeedKMpH(10.0 /* weight */, 10.0 /* eta */), stash,
                                               nullptr /* dataSource */, nullptr /* numMwmIds */);
  RoadGeometry const road(true /* oneWay */, 60.0, 60.0, RoadGeometry::Points({{0.0, 0.0}, {0.0, 0.009}}));
  TrafficStash::Guard guard(stash);
  double const weight = estimator->CalcSegmentWeight(kSeg, road, EdgeEstimator::Purpose::Weight);
  double const eta = estimator->CalcSegmentWeight(kSeg, road, EdgeEstimator::Purpose::ETA);

  auto penalised = make_shared<std::unordered_set<Segment>>();
  penalised->insert(kSeg);
  estimator->SetPenalties(penalised, 1.4);
  TEST_ALMOST_EQUAL_ABS(estimator->CalcSegmentWeight(kSeg, road, EdgeEstimator::Purpose::Weight), 1.4 * weight,
                        1e-9, ());
  TEST_ALMOST_EQUAL_ABS(estimator->CalcSegmentWeight(kSeg, road, EdgeEstimator::Purpose::ETA), eta, 1e-9, ());
  // Another segment is not touched.
  Segment const other(kTestNumMwmId, 4, 0, true);
  TEST_ALMOST_EQUAL_ABS(estimator->CalcSegmentWeight(other, road, EdgeEstimator::Purpose::Weight), weight, 1e-9, ());
  estimator->SetPenalties(nullptr, 1.0);
  TEST_ALMOST_EQUAL_ABS(estimator->CalcSegmentWeight(kSeg, road, EdgeEstimator::Purpose::Weight), weight, 1e-9, ());
}

// PiMaps (A2): two parallel roads, same length and speed. One has traffic data ("free"), the other none. With
// traffic on, the router prefers the one with data (the other weighs 1.2 times, normal for the hour); the time
// shown is the same. With traffic off both weigh the same.
UNIT_TEST(PiMapsUnknownRoadNotFreeWithTrafficOn)
{
  Segment const withData(kTestNumMwmId, 3 /* featureId */, 0, true);
  Segment const noData(kTestNumMwmId, 4 /* featureId */, 0, true);
  RoadGeometry const road(true /* oneWay */, 60.0, 60.0, RoadGeometry::Points({{0.0, 0.0}, {0.0, 0.009}}));
  TrafficCache const cache;
  auto const stash = MakeStash(cache);
  auto const estimator = EdgeEstimator::Create(VehicleType::Car, 90.0 /* maxWeighSpeedKMpH */,
                                               SpeedKMpH(10.0 /* weight */, 10.0 /* eta */), stash,
                                               nullptr /* dataSource */, nullptr /* numMwmIds */);
  TrafficStash::SetExternalGroups({}, false /* primary */);
  {
    // Traffic off.
    TrafficStash::Guard guard(stash);
    TEST(!stash->HasTraffic(), ());
    TEST_ALMOST_EQUAL_ABS(estimator->CalcSegmentWeight(withData, road, EdgeEstimator::Purpose::Weight),
                          estimator->CalcSegmentWeight(noData, road, EdgeEstimator::Purpose::Weight), 1e-9, ());
  }
  {
    // Traffic on: TomTom says the first road flows freely.
    TrafficStash::Guard guard(stash);
    TrafficInfo::Coloring const coloring = {
        {{3 /* feature id */, 0 /* segment id */, TrafficInfo::RoadSegmentId::kForwardDirection}, SpeedGroup::G5}};
    stash->SetColoring(kTestNumMwmId, make_shared<TrafficInfo::Coloring const>(coloring));
    TEST(stash->HasTraffic(), ());
    double const known = estimator->CalcSegmentWeight(withData, road, EdgeEstimator::Purpose::Weight);
    double const unknown = estimator->CalcSegmentWeight(noData, road, EdgeEstimator::Purpose::Weight);
    TEST_LESS(known, unknown, ("the road with data wins"));
    TEST_ALMOST_EQUAL_ABS(unknown, 1.2 * known, 1e-6, ("no road class known: x1.2"));
    TEST_ALMOST_EQUAL_ABS(estimator->CalcSegmentWeight(withData, road, EdgeEstimator::Purpose::ETA),
                          estimator->CalcSegmentWeight(noData, road, EdgeEstimator::Purpose::ETA), 1e-9,
                          ("the time shown is not changed"));
  }
}

// PiMaps (A3): the same queue 5 km and 50 km from the start of the request. Near, it weighs in full; far, about
// 30% of the increase. The time shown counts the near one in full and the far one (beyond 45 min) not at all.
UNIT_TEST(PiMapsQueueWeightFallsWithDistance)
{
  TrafficCache const cache;
  auto const stash = MakeStash(cache);
  auto const estimator = EdgeEstimator::Create(VehicleType::Car, 90.0 /* maxWeighSpeedKMpH */,
                                               SpeedKMpH(10.0 /* weight */, 10.0 /* eta */), stash,
                                               nullptr /* dataSource */, nullptr /* numMwmIds */);
  // ~1 km of road starting 5 km and 50 km north of the start (0, 0).
  RoadGeometry const near(true /* oneWay */, 60.0, 60.0, RoadGeometry::Points({{0.045, 0.0}, {0.054, 0.0}}));
  RoadGeometry const far(true /* oneWay */, 60.0, 60.0, RoadGeometry::Points({{0.45, 0.0}, {0.459, 0.0}}));
  auto const weights = [&](RoadGeometry const & road, EdgeEstimator::Purpose purpose)
  {
    TrafficStash::Guard guard(stash);
    stash->SetRequestStart(mercator::FromLatLon(0.0, 0.0));
    return estimator->CalcSegmentWeight(kSeg, road, purpose);
  };

  TrafficStash::SetExternalGroups({}, false /* primary */);
  double const freeNear = weights(near, EdgeEstimator::Purpose::Weight);
  double const freeFar = weights(far, EdgeEstimator::Purpose::Weight);
  double const etaFreeNear = weights(near, EdgeEstimator::Purpose::ETA);
  double const etaFreeFar = weights(far, EdgeEstimator::Purpose::ETA);

  TrafficStash::SetExternalGroups({{kSeg, SpeedGroup::G0}}, true /* primary */);
  double const riseNear = weights(near, EdgeEstimator::Purpose::Weight) - freeNear;
  double const riseFar = weights(far, EdgeEstimator::Purpose::Weight) - freeFar;
  TEST_GREATER(riseNear, 0.0, ());
  TEST_ALMOST_EQUAL_ABS(riseFar / riseNear, 0.3, 0.02, ());
  TEST_GREATER(weights(near, EdgeEstimator::Purpose::ETA), 2.0 * etaFreeNear, ("near: full traffic in the time"));
  TEST_ALMOST_EQUAL_ABS(weights(far, EdgeEstimator::Purpose::ETA), etaFreeFar, 1e-9, ("far: none in the time"));

  // The weight rule itself.
  TEST_ALMOST_EQUAL_ABS(TrafficAheadWeight(10.0), 1.0, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(TrafficAheadWeight(30.0), 0.5, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(TrafficAheadWeight(45.0), 0.3, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(TrafficAheadWeight(90.0), 0.3, 1e-9, ());
  TrafficStash::SetExternalGroups({}, false /* primary */);
}

// PiMaps (A6): a long queue (5 km of G0) 60 km away keeps its full weight and time; a short slow stretch (1 km of
// G2) 60 km away weighs 30% of its increase, as in A3.
UNIT_TEST(PiMapsPersistentQueueKeepsFullWeight)
{
  // The 3 km rule on pieces that follow each other.
  auto const marks = PersistentRuns({{SpeedGroup::G0, 1000.0}, {SpeedGroup::G1, 1000.0}, {SpeedGroup::G0, 1000.0},
                                     {SpeedGroup::G0, 1000.0}, {SpeedGroup::G0, 1000.0}, {SpeedGroup::G5, 500.0},
                                     {SpeedGroup::G2, 1000.0}, {SpeedGroup::G0, 2000.0}});
  TEST_EQUAL(marks, vector<bool>({true, true, true, true, true, false, false, false}), ());

  TrafficCache const cache;
  auto const stash = MakeStash(cache);
  auto const estimator = EdgeEstimator::Create(VehicleType::Car, 90.0 /* maxWeighSpeedKMpH */,
                                               SpeedKMpH(10.0 /* weight */, 10.0 /* eta */), stash,
                                               nullptr /* dataSource */, nullptr /* numMwmIds */);
  RoadGeometry const far(true /* oneWay */, 60.0, 60.0, RoadGeometry::Points({{0.54, 0.0}, {0.549, 0.0}}));
  Segment const longQueue(kTestNumMwmId, 3 /* featureId */, 0, true);
  Segment const shortSlow(kTestNumMwmId, 4 /* featureId */, 0, true);
  auto const weight = [&](Segment const & segment, EdgeEstimator::Purpose purpose)
  {
    TrafficStash::Guard guard(stash);
    stash->SetRequestStart(mercator::FromLatLon(0.0, 0.0));
    return estimator->CalcSegmentWeight(segment, far, purpose);
  };

  TrafficStash::SetExternalGroups({}, false /* primary */);
  TrafficStash::SetPersistentExternal({});
  double const free = weight(longQueue, EdgeEstimator::Purpose::Weight);
  double const etaFree = weight(longQueue, EdgeEstimator::Purpose::ETA);

  TrafficStash::SetExternalGroups({{longQueue, SpeedGroup::G0}, {shortSlow, SpeedGroup::G2}}, true /* primary */);
  TrafficStash::SetPersistentExternal({longQueue});
  double const fullG0 = free * 100.0 / traffic::kSpeedGroupThresholdPercentage[static_cast<size_t>(SpeedGroup::G0)];
  double const fullG2 = free * 100.0 / traffic::kSpeedGroupThresholdPercentage[static_cast<size_t>(SpeedGroup::G2)];
  TEST_ALMOST_EQUAL_ABS(weight(longQueue, EdgeEstimator::Purpose::Weight), fullG0, 1e-6, ("long queue: full weight"));
  TEST_GREATER(weight(longQueue, EdgeEstimator::Purpose::ETA), 2.0 * etaFree, ("and full time beyond 45 min"));
  double const riseShort = weight(shortSlow, EdgeEstimator::Purpose::Weight) - free;
  TEST_ALMOST_EQUAL_ABS(riseShort / (fullG2 - free), 0.3, 0.01, ("short slow stretch: 30% as in A3"));

  TrafficStash::SetExternalGroups({}, false /* primary */);
  TrafficStash::SetPersistentExternal({});
}

// PiMaps (A6): slow TomTom lines join into one queue only along one road in one direction.
UNIT_TEST(PiMapsQueuesAlongRoads)
{
  // About 1 m in degrees of latitude / longitude near the equator.
  double constexpr kDeg = 1.0 / 111320.0;
  auto const pt = [](double eastM, double northM) { return mercator::FromLatLon(northM * kDeg, eastM * kDeg); };

  // 1) Six slow lines of 600 m in a row, same direction: a 3.6 km queue.
  {
    vector<QueueLine> lines;
    for (int i = 0; i < 6; ++i)
      lines.push_back({{pt(600.0 * i, 0.0), pt(600.0 * (i + 1), 0.0)}, false});
    size_t queues = 0;
    auto const marks = QueuesAlongRoads(lines, &queues);
    TEST_EQUAL(marks, vector<bool>(6, true), ());
    TEST_EQUAL(queues, 1, ());
  }
  // 2) A grid of 12 slow lines of 300 m crossing at right angles (3 streets each way, 2 lines each): 3.6 km in
  // all, but no street is longer than 600 m, so no queue.
  {
    vector<QueueLine> lines;
    for (int k = 0; k < 3; ++k)
    {
      for (int i = 0; i < 2; ++i)
      {
        lines.push_back({{pt(300.0 * i, 300.0 * k), pt(300.0 * (i + 1), 300.0 * k)}, false});  // eastwards
        lines.push_back({{pt(300.0 * k, 300.0 * i), pt(300.0 * k, 300.0 * (i + 1))}, false});  // northwards
      }
    }
    TEST_EQUAL(lines.size(), 12, ());
    auto const marks = QueuesAlongRoads(lines);
    TEST_EQUAL(marks, vector<bool>(12, false), ());
  }
  // 3) Two lines in a row with a U-turn (180 degrees): not joined, even if long. And a both-directions line that
  // runs the other way joins in its reversed sense.
  {
    vector<QueueLine> lines = {{{pt(0.0, 0.0), pt(2000.0, 0.0)}, false}, {{pt(2000.0, 0.0), pt(0.0, 0.0)}, false}};
    TEST_EQUAL(QueuesAlongRoads(lines), vector<bool>({false, false}), ());
    lines = {{{pt(0.0, 0.0), pt(2000.0, 0.0)}, false}, {{pt(3500.0, 0.0), pt(2000.0, 0.0)}, true}};
    TEST_EQUAL(QueuesAlongRoads(lines), vector<bool>({true, true}), ("3.5 km once reversed"));
  }
}

// PiMaps (alternative routes): with the best route's segments (F1, F3) 1.4 times heavier, the router takes the
// parallel way (F7, F8, F4). No car model: the estimator is built from speeds only.
UNIT_TEST(PiMapsPenaltyFindsParallelRoad)
{
  TrafficCache const cache;
  auto const stash = MakeStash(cache);
  auto const estimator = EdgeEstimator::Create(VehicleType::Car, 90.0 /* maxWeighSpeedKMpH */,
                                               SpeedKMpH(10.0 /* weight */, 10.0 /* eta */), stash,
                                               nullptr /* dataSource */, nullptr /* numMwmIds */);
  unique_ptr<WorldGraph> graph = BuildXXGraph(estimator);
  auto const start = MakeFakeEnding(9 /* featureId */, 0 /* segmentIdx */, m2::PointD(2.0, -1.0), *graph);
  auto const finish = MakeFakeEnding(6, 0, m2::PointD(3.0, 3.0), *graph);
  auto starter = MakeStarter(start, finish, *graph);
  TestRouteGeometry(*starter, Algorithm::Result::OK, {{2, -1}, {2, 0}, {1, 1}, {2, 2}, {3, 3}});

  auto penalised = make_shared<std::unordered_set<Segment>>();
  penalised->insert(Segment(kTestNumMwmId, 1, 0, true));
  penalised->insert(Segment(kTestNumMwmId, 3, 0, true));
  estimator->SetPenalties(penalised, 1.4);
  TestRouteGeometry(*starter, Algorithm::Result::OK, {{2, -1}, {2, 0}, {3, 0}, {3, 1}, {2, 2}, {3, 3}});
  estimator->SetPenalties(nullptr, 1.0);
}

// PiMaps (A6): queues next to incidents. Minor roadworks do not make anything last; next to serious ones only G0/G1
// lines count, a G3 stretch is slow traffic (dev-40: 13 km "persistent" next to roadworks).
UNIT_TEST(PiMapsQueuesNearIncidents)
{
  using traffic::SpeedGroup;
  TEST(!IsLastingIncident(true /* roadworks */, 1), ("minor roadworks"));
  TEST(!IsLastingIncident(true, 0), ("roadworks of unknown delay"));
  TEST(!IsLastingIncident(true, -1), ("own roadworks report"));
  TEST(IsLastingIncident(true, 2), ("moderate roadworks"));
  TEST(IsLastingIncident(false /* closure, accident */, 0), ());

  double constexpr kDeg = 1.0 / 111320.0;
  auto const pt = [](double eastM, double northM) { return mercator::FromLatLon(northM * kDeg, eastM * kDeg); };
  vector<m2::PointD> const roadworks = {pt(0.0, 0.0)};
  vector<pair<SpeedGroup, vector<m2::PointD>>> const lines = {
      {SpeedGroup::G3, {pt(-800.0, 20.0), pt(-100.0, 20.0)}},  // G3 next to the roadworks: not a queue
      {SpeedGroup::G3, {pt(100.0, 20.0), pt(900.0, 20.0)}},
      {SpeedGroup::G1, {pt(-300.0, -20.0), pt(-50.0, -20.0)}},  // G1 next to them: lasting
      {SpeedGroup::G0, {pt(2000.0, 0.0), pt(2500.0, 0.0)}},     // G0 1.5 km away: not near
  };
  auto const near = QueuesNearIncidents(lines, roadworks);
  TEST_EQUAL(near.size(), 4, ());
  TEST(!near[0] && !near[1], ("G3 stretches near roadworks are not persistent"));
  TEST(near[2], ("G1 next to the roadworks is"));
  TEST(!near[3], ("too far"));
  TEST(QueuesNearIncidents(lines, {}) == vector<bool>(4, false), ("no incidents"));
}
}  // namespace applying_traffic_test
