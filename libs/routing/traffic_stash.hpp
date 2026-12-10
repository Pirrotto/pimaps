#pragma once

#include "traffic/speed_groups.hpp"
#include "traffic/traffic_info.hpp"

#include "routing/segment.hpp"

#include "routing_common/num_mwm_id.hpp"

#include <memory>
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

  /// PiMaps (closures): segments the driver went through although they were marked closed. Every router then
  /// treats them as open until the list changes; an empty list (new trip) forgets them. Any thread.
  static void SetIgnoredClosures(std::vector<Segment> const & segments);

  /// PiMaps (Google traffic): speed groups of the outside source per segment, |primary| when it is the main
  /// source. Known limit: Google only answers for the route it was asked about, so these cover the segments of
  /// the current route (and of the alternatives), not the whole road network; elsewhere the router sees TomTom
  /// only. An empty list switches the source off. Any thread.
  static void SetExternalGroups(std::vector<std::pair<Segment, traffic::SpeedGroup>> const & groups, bool primary);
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
  }

  traffic::TrafficCache const & m_source;
  std::shared_ptr<NumMwmIds> m_numMwmIds;
  ankerl::unordered_dense::map<NumMwmId, std::shared_ptr<traffic::TrafficInfo::Coloring const>> m_mwmToTraffic;
  /// Copy of the ignored closures taken with the traffic, so the lookups during routing need no lock.
  std::unordered_set<Segment> m_ignoredClosures;
  /// Copy of the outside groups taken with the traffic, same reason.
  ankerl::unordered_dense::map<Segment, traffic::SpeedGroup, std::hash<Segment>> m_externalGroups;
  bool m_externalPrimary = false;
};
}  // namespace routing
