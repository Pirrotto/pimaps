#pragma once

#include "traffic/speed_groups.hpp"
#include "traffic/traffic_info.hpp"

#include "routing/segment.hpp"

#include "routing_common/num_mwm_id.hpp"

#include "geometry/latlon.hpp"
#include "geometry/point2d.hpp"

#include <map>
#include <memory>
#include <optional>
#include <set>
#include <string>
#include <unordered_set>
#include <utility>
#include <vector>

#include "3party/ankerl/unordered_dense.h"

namespace traffic
{
class TrafficCache;
}  // namespace traffic

namespace routing
{
/// PiMaps (A3): a queue far ahead will most likely look different when the car gets there. Its weight in the
/// router falls with the minutes needed to reach it: full up to 15 min, then down to 50% at 30 min and 30% at 45
/// min, 30% beyond. Minutes are the straight-line distance from the start of the request at 60 km/h (the router
/// does not know the time to each segment while it searches).
double TrafficAheadWeight(double minutesAhead);
/// PiMaps (A3): the time shown counts traffic in full, but only this far ahead: beyond it a queue says little
/// about the moment the car arrives, and the full delay of a queue that will be gone made the ETA too late.
double constexpr kTrafficFullEtaMinutes = 45.0;
/// Minutes per km at the 60 km/h used for the estimate above.
double constexpr kTrafficMinutesPerKm = 1.0;

/// PiMaps (A6): a queue that does not melt in 45 min keeps its full weight and its full time whatever the distance
/// (no A3 fall): a run of G0/G1 at least this long, or a slow stretch within kPersistentIncidentM of roadworks, an
/// accident or a closure (TomTom incidents). Gotthard on weekends, roadworks and bad accidents last for hours.
double constexpr kPersistentQueueMinM = 3000.0;
double constexpr kPersistentIncidentM = 500.0;
/// Marks the pieces of the runs of G0/G1 at least kPersistentQueueMinM long, in (group, length m) pieces that follow
/// each other on the road.
std::vector<bool> PersistentRuns(std::vector<std::pair<traffic::SpeedGroup, double>> const & pieces);
/// PiMaps (A6): a slow (G0/G1) TomTom line, in mercator, for QueuesAlongRoads().
struct QueueLine
{
  std::vector<m2::PointD> m_points;
  /// The line holds for both directions and its points may run either way.
  bool m_bothDirections = false;
};
/// PiMaps (A6): which lines belong to a queue of at least kPersistentQueueMinM along one road in one direction.
/// A line continues into another only when its end touches the other's start (about 20 m) and the two directions
/// differ by 45 degrees at most; each line keeps one successor (the straightest), and a line's queue is the longest
/// chain through it (its successors and predecessors), so streets crossing in a city centre do not add up.
/// |queues|, if given, gets the number of queues (chains) found.
std::vector<bool> QueuesAlongRoads(std::vector<QueueLine> const & lines, size_t * queues = nullptr);
/// PiMaps (A6): TomTom's magnitudeOfDelay from which roadworks make the queue next to them last (2 = moderate).
/// Closures and accidents always do; minor roadworks do not (dev-40: 13 km of persistent queues from them).
int constexpr kPersistentRoadworksMinMagnitude = 2;
/// |magnitudeOfDelay| < 0: unknown (own reports).
bool IsLastingIncident(bool roadworks, int magnitudeOfDelay);
/// PiMaps (A6): which lines are a queue next to a lasting incident: G0/G1 only (a G3 stretch near roadworks is
/// slow traffic, not a queue), within kPersistentIncidentM of one of |incidents| (mercator).
std::vector<bool> QueuesNearIncidents(std::vector<std::pair<traffic::SpeedGroup, std::vector<m2::PointD>>> const & lines,
                                      std::vector<m2::PointD> const & incidents);

class TrafficStash final
{
public:
  class Guard final
  {
  public:
    explicit Guard(std::shared_ptr<TrafficStash> stash) : m_stash(std::move(stash))
    {
      if (m_stash)
        m_stash->CopyTraffic();
    }

    ~Guard()
    {
      if (m_stash)
        m_stash->Clear();
    }

  private:
    std::shared_ptr<TrafficStash> m_stash;
  };

  TrafficStash(traffic::TrafficCache const & source, std::shared_ptr<NumMwmIds> numMwmIds);

  /// Speed group the router weighs |segment| with: the map traffic (TomTom) merged with the outside source
  /// (Google, SetExternalGroups). A TomTom closure always stays closed; otherwise Google wins when it is the
  /// primary source, else the worse of the two counts. Ignored closures keep the map traffic only.
  traffic::SpeedGroup GetSpeedGroup(Segment const & segment) const;
  /// PiMaps: the map traffic (TomTom) alone. Route segments keep this one, so the session can tell the two sources
  /// apart (colours, uncertain closures).
  traffic::SpeedGroup GetMapSpeedGroup(Segment const & segment) const;
  void SetColoring(NumMwmId numMwmId, std::shared_ptr<traffic::TrafficInfo::Coloring const> coloring);
  bool Has(NumMwmId numMwmId) const;
  /// PiMaps: some traffic is known (TomTom tiles or Google), i.e. traffic is on. Without it, roads without data
  /// get no "normal for the hour" factor (EdgeEstimator), so traffic off costs nothing.
  bool HasTraffic() const { return !m_mwmToTraffic.empty() || !m_externalGroups.empty(); }
  /// PiMaps (A6): a persistent queue segment (TomTom or Google): no fall with the distance.
  bool IsPersistent(Segment const & segment) const;
  /// PiMaps (A3): start point (mercator) of the current routing request; set after the Guard, cleared with it.
  void SetRequestStart(m2::PointD const & mercator);
  /// Estimated minutes from the request start to |point|; nothing when no start is set.
  std::optional<double> MinutesFromRequestStart(ms::LatLon const & point) const;

  /// PiMaps (closures): segments the driver went through although they were marked closed. Every router then
  /// treats them as open until the list changes; an empty list (new trip) forgets them. Any thread.
  static void SetIgnoredClosures(std::vector<Segment> const & segments);

  /// PiMaps (Google traffic): speed groups of the outside source per segment, |primary| when it is the main
  /// source. Known limit: Google only answers for the route it was asked about, so these cover the segments of
  /// the current route (and of the alternatives), not the whole road network; elsewhere the router sees TomTom
  /// only. An empty list switches the source off. Any thread.
  static void SetExternalGroups(std::vector<std::pair<Segment, traffic::SpeedGroup>> const & groups, bool primary);
  /// PiMaps (A6): persistent TomTom segments by country file name (TrafficManager). Any thread.
  static void SetPersistentMap(std::map<std::string, std::set<traffic::TrafficInfo::RoadSegmentId>> byCountry);
  /// PiMaps (A6): metres of those queues from chains of G0/G1 and next to incidents, for the session's log line.
  static void SetPersistentSummary(double chainsM, double nearIncidentsM);
  static std::pair<double, double> GetPersistentSummary();
  /// PiMaps (A6): persistent segments from Google (the session, along the routes it knows). Any thread.
  static void SetPersistentExternal(std::vector<Segment> const & segments);
  /// PiMaps (A6): the same check for the session (gui thread), without a stash.
  static bool IsPersistentNow(NumMwmIds const & numMwmIds, Segment const & segment);
  /// PiMaps: what SetExternalGroups() got last, for tests.
  static std::vector<std::pair<Segment, traffic::SpeedGroup>> GetExternalGroupsForTests();
  static bool IsExternalPrimaryForTests();

private:
  void CopyTraffic();

  void Clear()
  {
    m_mwmToTraffic.clear();
    m_ignoredClosures.clear();
    m_externalGroups.clear();
    m_externalPrimary = false;
    m_requestStart.reset();
    m_persistentMap.clear();
    m_persistentExternal.clear();
  }

  traffic::TrafficCache const & m_source;
  std::shared_ptr<NumMwmIds> m_numMwmIds;
  ankerl::unordered_dense::map<NumMwmId, std::shared_ptr<traffic::TrafficInfo::Coloring const>> m_mwmToTraffic;
  /// Copy of the ignored closures taken with the traffic, so the lookups during routing need no lock.
  std::unordered_set<Segment> m_ignoredClosures;
  /// Copy of the outside groups taken with the traffic, same reason.
  ankerl::unordered_dense::map<Segment, traffic::SpeedGroup, std::hash<Segment>> m_externalGroups;
  bool m_externalPrimary = false;
  std::optional<ms::LatLon> m_requestStart;
  /// Copies of the persistent queues taken with the traffic (A6).
  ankerl::unordered_dense::map<NumMwmId, std::set<traffic::TrafficInfo::RoadSegmentId>> m_persistentMap;
  std::unordered_set<Segment> m_persistentExternal;
};
}  // namespace routing
