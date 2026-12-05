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

  traffic::SpeedGroup GetSpeedGroup(Segment const & segment) const;
  void SetColoring(NumMwmId numMwmId, std::shared_ptr<traffic::TrafficInfo::Coloring const> coloring);
  bool Has(NumMwmId numMwmId) const;

  /// PiMaps (closures): segments the driver went through although they were marked closed. Every router then
  /// treats them as open until the list changes; an empty list (new trip) forgets them. Any thread.
  static void SetIgnoredClosures(std::vector<Segment> const & segments);

private:
  void CopyTraffic();

  void Clear()
  {
    m_mwmToTraffic.clear();
    m_ignoredClosures.clear();
  }

  traffic::TrafficCache const & m_source;
  std::shared_ptr<NumMwmIds> m_numMwmIds;
  ankerl::unordered_dense::map<NumMwmId, std::shared_ptr<traffic::TrafficInfo::Coloring const>> m_mwmToTraffic;
  /// Copy of the ignored closures taken with the traffic, so the lookups during routing need no lock.
  std::unordered_set<Segment> m_ignoredClosures;
};
}  // namespace routing
