#include "routing/traffic_stash.hpp"

#include "routing/segment.hpp"

#include "traffic/traffic_cache.hpp"

#include "indexer/mwm_set.hpp"

#include "geometry/distance_on_sphere.hpp"
#include "geometry/mercator.hpp"

#include "platform/local_country_file.hpp"

#include "base/assert.hpp"
#include "base/checked_cast.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <cmath>
#include <functional>
#include <limits>
#include <map>
#include <mutex>
#include <set>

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
std::pair<double, double> g_persistentSummary{0.0, 0.0};  // PiMaps: chains, near incidents (metres)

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

std::vector<bool> QueuesAlongRoads(std::vector<QueueLine> const & lines, size_t * queues)
{
  // Nodes: each line as given (orientation 0) and, if it holds for both directions, reversed (orientation 1).
  struct Node
  {
    size_t m_line;
    m2::PointD m_start, m_end, m_startDir, m_endDir;
  };
  std::vector<Node> nodes;
  std::vector<double> lengthM(lines.size(), 0.0);
  for (size_t i = 0; i < lines.size(); ++i)
  {
    auto const & pts = lines[i].m_points;
    if (pts.size() < 2)
      continue;
    for (size_t k = 1; k < pts.size(); ++k)
      lengthM[i] += mercator::DistanceOnEarth(pts[k - 1], pts[k]);
    nodes.push_back({i, pts.front(), pts.back(), pts[1] - pts[0], pts.back() - pts[pts.size() - 2]});
    if (lines[i].m_bothDirections)
      nodes.push_back({i, pts.back(), pts.front(), pts[pts.size() - 2] - pts.back(), pts[0] - pts[1]});
  }

  double constexpr kCell = 2e-4;  // mercator units, about 15-20 m in central Europe
  double const kMaxAngleCos = std::cos(45.0 * math::pi / 180.0);
  auto const cellOf = [](m2::PointD const & p)
  { return std::make_pair(static_cast<int64_t>(std::floor(p.x / kCell)), static_cast<int64_t>(std::floor(p.y / kCell))); };
  std::map<std::pair<int64_t, int64_t>, std::vector<size_t>> starts;
  for (size_t n = 0; n < nodes.size(); ++n)
    starts[cellOf(nodes[n].m_start)].push_back(n);

  // One successor per node: the start next to its end with the smallest turn (45 degrees at most).
  size_t constexpr kNone = std::numeric_limits<size_t>::max();
  std::vector<size_t> next(nodes.size(), kNone);
  std::vector<std::vector<size_t>> prev(nodes.size());
  for (size_t n = 0; n < nodes.size(); ++n)
  {
    auto const c = cellOf(nodes[n].m_end);
    double const endLen = nodes[n].m_endDir.Length();
    double bestCos = kMaxAngleCos;
    for (int64_t dx = -1; dx <= 1; ++dx)
    {
      for (int64_t dy = -1; dy <= 1; ++dy)
      {
        auto const it = starts.find({c.first + dx, c.second + dy});
        if (it == starts.end())
          continue;
        for (size_t m : it->second)
        {
          if (nodes[m].m_line == nodes[n].m_line)
            continue;
          double const startLen = nodes[m].m_startDir.Length();
          if (endLen <= 0.0 || startLen <= 0.0)
            continue;
          double const cosAngle = m2::DotProduct(nodes[n].m_endDir, nodes[m].m_startDir) / (endLen * startLen);
          if (cosAngle >= bestCos)
          {
            bestCos = cosAngle;
            next[n] = m;
          }
        }
      }
    }
    if (next[n] != kNone)
      prev[next[n]].push_back(n);
  }

  // Longest chain through each node: forward along the successors, backward along the longest predecessors.
  // A line seen twice in one chain (a loop) stops it.
  std::vector<bool> result(lines.size(), false);
  for (size_t n = 0; n < nodes.size(); ++n)
  {
    std::set<size_t> used = {nodes[n].m_line};
    double forward = 0.0;
    for (size_t m = next[n]; m != kNone && used.insert(nodes[m].m_line).second; m = next[m])
      forward += lengthM[nodes[m].m_line];
    std::function<double(size_t, std::set<size_t> &)> back = [&](size_t node, std::set<size_t> & seen) -> double
    {
      double best = 0.0;
      for (size_t p : prev[node])
      {
        if (!seen.insert(nodes[p].m_line).second)
          continue;
        best = std::max(best, lengthM[nodes[p].m_line] + back(p, seen));
        seen.erase(nodes[p].m_line);
      }
      return best;
    };
    double const backward = back(n, used);
    if (lengthM[nodes[n].m_line] + forward + backward >= kPersistentQueueMinM)
      result[nodes[n].m_line] = true;
  }
  if (queues)
  {
    // A queue starts at a persistent line none of whose predecessors is persistent.
    std::set<size_t> firsts;
    for (size_t n = 0; n < nodes.size(); ++n)
    {
      if (!result[nodes[n].m_line])
        continue;
      bool const continued = std::any_of(prev[n].begin(), prev[n].end(),
                                         [&](size_t p) { return result[nodes[p].m_line]; });
      if (!continued)
        firsts.insert(nodes[n].m_line);
    }
    *queues = firsts.size();
  }
  return result;
}

// static
void TrafficStash::SetPersistentMap(std::map<std::string, std::set<traffic::TrafficInfo::RoadSegmentId>> byCountry)
{
  std::lock_guard lock(g_persistentMutex);
  g_persistentMap = std::move(byCountry);
}

// static
void TrafficStash::SetPersistentSummary(double chainsM, double nearIncidentsM)
{
  std::lock_guard lock(g_persistentMutex);
  g_persistentSummary = {chainsM, nearIncidentsM};
}

// static
std::pair<double, double> TrafficStash::GetPersistentSummary()
{
  std::lock_guard lock(g_persistentMutex);
  return g_persistentSummary;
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

bool IsLastingIncident(bool roadworks, int magnitudeOfDelay)
{
  return !roadworks || magnitudeOfDelay >= kPersistentRoadworksMinMagnitude;
}

std::vector<bool> QueuesNearIncidents(std::vector<std::pair<traffic::SpeedGroup, std::vector<m2::PointD>>> const & lines,
                                      std::vector<m2::PointD> const & incidents)
{
  std::vector<bool> near(lines.size(), false);
  for (size_t i = 0; i < lines.size() && !incidents.empty(); ++i)
  {
    auto const & [group, pts] = lines[i];
    if (group != traffic::SpeedGroup::G0 && group != traffic::SpeedGroup::G1)
      continue;
    for (auto const & inc : incidents)
    {
      for (size_t k = 1; k < pts.size() && !near[i]; ++k)
      {
        m2::PointD const ab = pts[k] - pts[k - 1];
        double const len2 = ab.SquaredLength();
        double const t = len2 > 0.0 ? std::clamp(m2::DotProduct(inc - pts[k - 1], ab) / len2, 0.0, 1.0) : 0.0;
        near[i] = mercator::DistanceOnEarth(inc, pts[k - 1] + ab * t) <= kPersistentIncidentM;
      }
      if (near[i])
        break;
    }
  }
  return near;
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
