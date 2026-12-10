#include "routing/traffic_stash.hpp"

#include "routing/segment.hpp"

#include "traffic/traffic_cache.hpp"

#include "indexer/mwm_set.hpp"

#include "geometry/distance_on_sphere.hpp"
#include "geometry/mercator.hpp"

#include "platform/local_country_file.hpp"

#include "base/assert.hpp"
#include "base/checked_cast.hpp"

#include <map>
#include <mutex>

namespace routing
{
using namespace std;

namespace
{
// PiMaps (closures): shared by the session (GUI thread) and the routers (routing thread).
std::mutex g_ignoredClosuresMutex;
std::vector<Segment> g_ignoredClosures;
// PiMaps (Google traffic): same sharing for the outside source.
std::mutex g_externalMutex;
std::vector<std::pair<Segment, traffic::SpeedGroup>> g_externalGroups;
bool g_externalPrimary = false;

// PiMaps (A6): persistent queues, from the traffic thread (TomTom) and the session (Google).
std::mutex g_persistentMutex;
std::map<std::string, std::set<traffic::TrafficInfo::RoadSegmentId>> g_persistentMap;
std::unordered_set<Segment> g_persistentExternal;

traffic::TrafficInfo::RoadSegmentId ToRoadSegmentId(Segment const & segment)
{
  return traffic::TrafficInfo::RoadSegmentId(segment.GetFeatureId(),
                                             base::asserted_cast<uint16_t>(segment.GetSegmentIdx()),
                                             segment.IsForward() ? traffic::TrafficInfo::RoadSegmentId::kForwardDirection
                                                                 : traffic::TrafficInfo::RoadSegmentId::kReverseDirection);
}

// Higher is worse: closed, then G0 (stopped) up to G5 (free flow), then unknown.
int StashSeverity(traffic::SpeedGroup g)
{
  using traffic::SpeedGroup;
  if (g == SpeedGroup::TempBlock)
    return 100;
  if (g == SpeedGroup::Unknown || g >= SpeedGroup::Count)
    return 0;
  return 10 - static_cast<int>(g);  // G0 = 10 ... G5 = 5
}
}  // namespace

// static
void TrafficStash::SetExternalGroups(std::vector<std::pair<Segment, traffic::SpeedGroup>> const & groups,
                                     bool primary)
{
  std::lock_guard lock(g_externalMutex);
  g_externalGroups = groups;
  g_externalPrimary = primary && !groups.empty();
}

// static
std::vector<std::pair<Segment, traffic::SpeedGroup>> TrafficStash::GetExternalGroupsForTests()
{
  std::lock_guard lock(g_externalMutex);
  return g_externalGroups;
}

// static
bool TrafficStash::IsExternalPrimaryForTests()
{
  std::lock_guard lock(g_externalMutex);
  return g_externalPrimary;
}

// static
void TrafficStash::SetIgnoredClosures(std::vector<Segment> const & segments)
{
  std::lock_guard lock(g_ignoredClosuresMutex);
  g_ignoredClosures = segments;
}

std::vector<bool> PersistentRuns(std::vector<std::pair<traffic::SpeedGroup, double>> const & pieces)
{
  std::vector<bool> out(pieces.size(), false);
  auto const slow = [](traffic::SpeedGroup g) { return g == traffic::SpeedGroup::G0 || g == traffic::SpeedGroup::G1; };
  size_t i = 0;
  while (i < pieces.size())
  {
    if (!slow(pieces[i].first))
    {
      ++i;
      continue;
    }
    size_t j = i;
    double length = 0.0;
    while (j < pieces.size() && slow(pieces[j].first))
      length += pieces[j++].second;
    if (length >= kPersistentQueueMinM)
      for (size_t k = i; k < j; ++k)
        out[k] = true;
    i = j;
  }
  return out;
}

// static
void TrafficStash::SetPersistentMap(std::map<std::string, std::set<traffic::TrafficInfo::RoadSegmentId>> byCountry)
{
  std::lock_guard lock(g_persistentMutex);
  g_persistentMap = std::move(byCountry);
}

// static
void TrafficStash::SetPersistentExternal(std::vector<Segment> const & segments)
{
  std::lock_guard lock(g_persistentMutex);
  g_persistentExternal = std::unordered_set<Segment>(segments.begin(), segments.end());
}

// static
bool TrafficStash::IsPersistentNow(NumMwmIds const & numMwmIds, Segment const & segment)
{
  std::lock_guard lock(g_persistentMutex);
  if (g_persistentExternal.count(segment) != 0)
    return true;
  if (g_persistentMap.empty() || !numMwmIds.ContainsFileForMwm(segment.GetMwmId()) ||
      segment.GetSegmentIdx() > 0x7FFF)
    return false;
  auto const it = g_persistentMap.find(numMwmIds.GetFile(segment.GetMwmId()).GetName());
  return it != g_persistentMap.cend() && it->second.count(ToRoadSegmentId(segment)) != 0;
}

bool TrafficStash::IsPersistent(Segment const & segment) const
{
  if (m_persistentExternal.count(segment) != 0)
    return true;
  if (m_persistentMap.empty() || segment.GetSegmentIdx() > 0x7FFF)
    return false;
  auto const it = m_persistentMap.find(segment.GetMwmId());
  return it != m_persistentMap.cend() && it->second.count(ToRoadSegmentId(segment)) != 0;
}

double TrafficAheadWeight(double minutesAhead)
{
  if (minutesAhead <= 15.0)
    return 1.0;
  if (minutesAhead <= 30.0)
    return 1.0 - 0.5 * (minutesAhead - 15.0) / 15.0;
  if (minutesAhead <= 45.0)
    return 0.5 - 0.2 * (minutesAhead - 30.0) / 15.0;
  return 0.3;
}

void TrafficStash::SetRequestStart(m2::PointD const & mercator)
{
  m_requestStart = mercator::ToLatLon(mercator);
}

std::optional<double> TrafficStash::MinutesFromRequestStart(ms::LatLon const & point) const
{
  if (!m_requestStart)
    return {};
  return ms::DistanceOnEarth(*m_requestStart, point) / 1000.0 * kTrafficMinutesPerKm;
}

TrafficStash::TrafficStash(traffic::TrafficCache const & source, shared_ptr<NumMwmIds> numMwmIds)
  : m_source(source)
  , m_numMwmIds(std::move(numMwmIds))
{
  CHECK(m_numMwmIds, ());
}

traffic::SpeedGroup TrafficStash::GetSpeedGroup(Segment const & segment) const
{
  traffic::SpeedGroup const map = GetMapSpeedGroup(segment);
  if (m_externalGroups.empty() || m_ignoredClosures.count(segment) != 0)
    return map;
  auto const it = m_externalGroups.find(segment);
  if (it == m_externalGroups.cend() || it->second == traffic::SpeedGroup::Unknown)
    return map;
  // A TomTom closure stays a closure whatever Google says (the session asks the driver about those).
  if (map == traffic::SpeedGroup::TempBlock)
    return map;
  if (m_externalPrimary)
    return it->second;
  return StashSeverity(it->second) > StashSeverity(map) ? it->second : map;
}

traffic::SpeedGroup TrafficStash::GetMapSpeedGroup(Segment const & segment) const
{
  auto itMwm = m_mwmToTraffic.find(segment.GetMwmId());
  if (itMwm == m_mwmToTraffic.cend())
    return traffic::SpeedGroup::Unknown;

  auto const & coloring = itMwm->second;
  auto const itSeg = coloring->find(traffic::TrafficInfo::RoadSegmentId(
      segment.GetFeatureId(), base::asserted_cast<uint16_t>(segment.GetSegmentIdx()),
      segment.IsForward() ? traffic::TrafficInfo::RoadSegmentId::kForwardDirection
                          : traffic::TrafficInfo::RoadSegmentId::kReverseDirection));

  if (itSeg == coloring->cend())
    return traffic::SpeedGroup::Unknown;

  // PiMaps (closures): the driver already went through it on this trip, so it is not closed.
  if (itSeg->second == traffic::SpeedGroup::TempBlock && m_ignoredClosures.count(segment) != 0)
    return traffic::SpeedGroup::Unknown;

  return itSeg->second;
}

void TrafficStash::SetColoring(NumMwmId numMwmId, shared_ptr<traffic::TrafficInfo::Coloring const> coloring)
{
  m_mwmToTraffic[numMwmId] = coloring;
}

bool TrafficStash::Has(NumMwmId numMwmId) const
{
  return m_mwmToTraffic.find(numMwmId) != m_mwmToTraffic.cend();
}

void TrafficStash::CopyTraffic()
{
  traffic::AllMwmTrafficInfo copy;
  m_source.CopyTraffic(copy);
  for (auto const & kv : copy)
  {
    auto const numMwmId = m_numMwmIds->GetId(kv.first.GetInfo()->GetLocalFile().GetCountryFile());
    CHECK(kv.second, ());
    SetColoring(numMwmId, kv.second);
  }
  {
    std::lock_guard lock(g_ignoredClosuresMutex);
    m_ignoredClosures = std::unordered_set<Segment>(g_ignoredClosures.begin(), g_ignoredClosures.end());
  }
  {
    std::lock_guard lock(g_persistentMutex);
    m_persistentExternal = g_persistentExternal;
    for (auto const & [country, ids] : g_persistentMap)
    {
      platform::CountryFile const file(country);
      if (m_numMwmIds->ContainsFile(file))
        m_persistentMap[m_numMwmIds->GetId(file)] = ids;
    }
  }
  std::lock_guard lock(g_externalMutex);
  m_externalGroups.clear();
  for (auto const & [segment, group] : g_externalGroups)
    m_externalGroups[segment] = group;
  m_externalPrimary = g_externalPrimary;
}
}  // namespace routing
