#include "map/tomtom_traffic.hpp"

#include "traffic/mvt_reader.hpp"

#include "indexer/data_source.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/ftypes_matcher.hpp"
#include "indexer/scales.hpp"

#include "platform/http_client.hpp"

#include "coding/zlib.hpp"

#include "geometry/mercator.hpp"

#include "base/logging.hpp"

#include <mutex>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <iterator>
#include <limits>
#include <unordered_map>

namespace tomtom_traffic
{
namespace
{
std::string_view constexpr kUrlPrefix = "https://api.tomtom.com/maps/orbis/traffic/flow/vector/tile/";
// Older "TomTom Maps" Traffic API v4, used when the key is not enabled for Orbis.
std::string_view constexpr kLegacyUrlPrefix = "https://api.tomtom.com/traffic/map/4/tile/flow/relative/";

/** Set once the Orbis endpoint refused the key and the legacy one accepted it. */
std::atomic<bool> g_useLegacyApi{false};

/** Max distance between a local road segment and a TomTom flow line to be considered the same road. */
double MatchDistanceMeters(int tileZoom)
{
  // Tile coordinates are quantised to 1/4096 of the tile and coarse tiles are simplified.
  switch (tileZoom)
  {
  case 13: return 22.0;
  case 12: return 26.0;
  case 11: return 35.0;
  case 10: return 50.0;
  case 9: return 70.0;
  default: return tileZoom > 13 ? 22.0 : 100.0;
  }
}

/** Map scale used to read local roads for a tile: coarse tiles only need roads visible at that scale. */
int ReadScale(int tileZoom)
{
  return tileZoom >= kTileZoom ? scales::GetUpperScale() : std::min(scales::GetUpperScale(), tileZoom + 3);
}
/** cos(35°): bearing tolerance between a road segment and a flow line. */
double constexpr kMinBearingCos = 0.82;


bool ShowsFreeFlow(ftypes::HighwayClass hc)
{
  using ftypes::HighwayClass;
  return hc == HighwayClass::Motorway || hc == HighwayClass::Trunk || hc == HighwayClass::Primary ||
         hc == HighwayClass::Secondary;
}

bool IsColoredRoad(ftypes::HighwayClass hc)
{
  // Must match the classes for which drape_frontend/rule_drawer.cpp builds traffic geometry.
  using ftypes::HighwayClass;
  switch (hc)
  {
  case HighwayClass::Motorway:
  case HighwayClass::Trunk:
  case HighwayClass::Primary:
  case HighwayClass::Secondary:
  case HighwayClass::Tertiary:
  case HighwayClass::LivingStreet:
  case HighwayClass::Service:
  case HighwayClass::ServiceMinor: return true;
  default: return false;
  }
}

double DistanceToSegmentSq(m2::PointD const & p, m2::PointD const & a, m2::PointD const & b)
{
  m2::PointD const ab = b - a;
  double const len2 = ab.SquaredLength();
  if (len2 <= 0.0)
    return p.SquaredLength(a);
  double t = m2::DotProduct(p - a, ab) / len2;
  t = std::clamp(t, 0.0, 1.0);
  m2::PointD const proj = a + ab * t;
  return p.SquaredLength(proj);
}

/** PiMaps: 0 motorway/trunk, 1 primary/secondary, 2 smaller roads, -1 unknown. */
int RoadLevel(ftypes::HighwayClass hc)
{
  using ftypes::HighwayClass;
  switch (hc)
  {
  case HighwayClass::Motorway:
  case HighwayClass::Trunk: return 0;
  case HighwayClass::Primary:
  case HighwayClass::Secondary: return 1;
  default: return 2;
  }
}

/** Uniform grid over flow-line segments for fast nearest-segment lookup. */
class SegmentGrid
{
public:
  struct Seg
  {
    m2::PointD m_a;
    m2::PointD m_b;
    m2::PointD m_dir;  // Unit vector a -> b.
    traffic::SpeedGroup m_group;
    bool m_bothDirections;
    int m_roadLevel;
    uint32_t m_line;  // PiMaps (A6): index of the TomTom line.
  };

  explicit SegmentGrid(double cellSize) : m_cellSize(cellSize) {}

  void Add(m2::PointD const & a, m2::PointD const & b, traffic::SpeedGroup group, bool bothDirections, int roadLevel,
           double margin, uint32_t line)
  {
    m2::PointD d = b - a;
    double const len = d.Length();
    if (len <= 0.0)
      return;
    d = d / len;
    size_t const idx = m_segs.size();
    m_segs.push_back({a, b, d, group, bothDirections, roadLevel, line});

    int const x0 = Cell(std::min(a.x, b.x) - margin);
    int const x1 = Cell(std::max(a.x, b.x) + margin);
    int const y0 = Cell(std::min(a.y, b.y) - margin);
    int const y1 = Cell(std::max(a.y, b.y) + margin);
    // Guard against pathological long segments.
    if (static_cast<int64_t>(x1 - x0 + 1) * (y1 - y0 + 1) > 4096)
      return;
    for (int x = x0; x <= x1; ++x)
      for (int y = y0; y <= y1; ++y)
        m_cells[Key(x, y)].push_back(idx);
  }

  template <class Fn>
  void ForEachNear(m2::PointD const & p, Fn && fn) const
  {
    auto const it = m_cells.find(Key(Cell(p.x), Cell(p.y)));
    if (it == m_cells.end())
      return;
    for (size_t idx : it->second)
      fn(m_segs[idx]);
  }

  bool Empty() const { return m_segs.empty(); }

private:
  int Cell(double v) const { return static_cast<int>(std::floor(v / m_cellSize)); }
  static int64_t Key(int x, int y) { return (static_cast<int64_t>(x) << 32) ^ static_cast<uint32_t>(y); }

  double m_cellSize;
  std::vector<Seg> m_segs;
  std::unordered_map<int64_t, std::vector<size_t>> m_cells;
};
}  // namespace

namespace
{
FetchResult FetchOnce(std::string const & apiKey, TileId const & tile, bool legacy, std::vector<FlowLine> & out,
                      FetchInfo & info)
{
  std::string url(legacy ? kLegacyUrlPrefix : kUrlPrefix);
  url += std::to_string(tile.m_zoom) + "/" + std::to_string(tile.m_x) + "/" + std::to_string(tile.m_y);
  if (legacy)
    url += ".pbf?key=" + apiKey;
  else
    url += "?apiVersion=2";

  platform::HttpClient request(url);
  if (!legacy)
  {
    request.SetRawHeader("TomTom-Api-Key", apiKey);
    request.SetRawHeader("TomTom-Api-Version", "2");
  }
  request.SetTimeout(20.0);

  info = {};
  info.m_legacyApi = legacy;
  if (!request.RunHttpRequest())
    return FetchResult::NetworkError;

  int const code = request.ErrorCode();
  info.m_httpCode = code;
  if (code == 401 || code == 403)
    return FetchResult::Unauthorized;
  if (code == 429)
    return FetchResult::QuotaExceeded;
  if (code == 204 || code == 404)
    return FetchResult::NoData;
  if (code != 200)
  {
    LOG(LWARNING, ("TomTom traffic: HTTP", code, "for tile", tile.m_zoom, tile.m_x, tile.m_y, "legacy", legacy));
    return FetchResult::NetworkError;
  }

  std::string body = request.ServerResponse();
  info.m_bytes = body.size();
  // Some CDNs return gzip without Content-Encoding, so the HTTP stack does not unpack it.
  if (body.size() > 2 && static_cast<uint8_t>(body[0]) == 0x1f && static_cast<uint8_t>(body[1]) == 0x8b)
  {
    std::string inflated;
    coding::ZLib::Inflate inflate(coding::ZLib::Inflate::Format::GZip);
    if (inflate(body, std::back_inserter(inflated)))
      body = std::move(inflated);
  }

  auto decoded = DecodeFlowTile(tile, body);
  if (!decoded)
  {
    LOG(LWARNING, ("TomTom traffic: malformed tile", tile.m_zoom, tile.m_x, tile.m_y, "bytes", body.size()));
    return FetchResult::NetworkError;
  }
  out = std::move(*decoded);
  return out.empty() ? FetchResult::NoData : FetchResult::Ok;
}
}  // namespace

namespace
{
// PiMaps: which endpoint refused the current key (401/403), remembered until the key changes, so a rejected
// endpoint is not asked again on every cycle.
std::mutex g_endpointMutex;
std::string g_endpointKey;
bool g_orbisDenied = false;
bool g_legacyDenied = false;
}  // namespace

FetchResult FetchFlowTile(std::string const & apiKey, TileId const & tile, std::vector<FlowLine> & out,
                          FetchInfo & info)
{
  bool orbisDenied, legacyDenied;
  {
    std::lock_guard<std::mutex> lock(g_endpointMutex);
    if (apiKey != g_endpointKey)
    {
      g_endpointKey = apiKey;
      g_orbisDenied = g_legacyDenied = false;
      g_useLegacyApi = false;
    }
    orbisDenied = g_orbisDenied;
    legacyDenied = g_legacyDenied;
  }
  auto const remember = [&apiKey](bool legacy)
  {
    std::lock_guard<std::mutex> lock(g_endpointMutex);
    if (apiKey == g_endpointKey)
      (legacy ? g_legacyDenied : g_orbisDenied) = true;
  };

  int requests = 0;
  if (orbisDenied && legacyDenied)
  {
    info = {};
    info.m_httpCode = 403;
    info.m_requests = 0;
    return FetchResult::Unauthorized;
  }

  if (g_useLegacyApi || orbisDenied)
  {
    auto const r = FetchOnce(apiKey, tile, true /* legacy */, out, info);
    info.m_requests = 1;
    if (r == FetchResult::Unauthorized)
      remember(true /* legacy */);
    return r;
  }

  auto const result = FetchOnce(apiKey, tile, false /* legacy */, out, info);
  ++requests;
  if (result == FetchResult::Unauthorized)
    remember(false /* legacy */);
  if ((result != FetchResult::Unauthorized && !(result == FetchResult::NetworkError && info.m_httpCode == 400)) ||
      legacyDenied)
  {
    info.m_requests = requests;
    return result;
  }

  // The key may only be enabled for the older TomTom Maps products.
  FetchInfo legacyInfo;
  auto const legacyResult = FetchOnce(apiKey, tile, true /* legacy */, out, legacyInfo);
  ++requests;
  if (legacyResult == FetchResult::Ok || legacyResult == FetchResult::NoData)
  {
    LOG(LINFO, ("TomTom traffic: using the legacy v4 flow API"));
    g_useLegacyApi = true;
    info = legacyInfo;
    info.m_requests = requests;
    return legacyResult;
  }
  if (legacyResult == FetchResult::Unauthorized)
    remember(true /* legacy */);
  info.m_requests = requests;
  return result;
}

size_t MatchFlowLines(DataSource const & dataSource, m2::RectD const & rect, int tileZoom,
                      std::vector<FlowLine> const & lines, ColoringByMwm & out, LineOfSegment * lineOf)
{
  size_t matched = 0;
  if (lines.empty())
    return matched;

  // Mercator is conformal, so one scale factor per tile is enough for both axes.
  m2::PointD const c = rect.Center();
  double constexpr kProbe = 1e-3;
  double const metersPerUnit = mercator::DistanceOnEarth(c, c + m2::PointD(kProbe, 0.0)) / kProbe;
  if (metersPerUnit <= 0.0)
    return matched;
  double const radius = MatchDistanceMeters(tileZoom) / metersPerUnit;
  // Coarse tiles: only main roads, both to keep matching fast and to avoid snapping to parallel streets.
  bool const mainRoadsOnly = tileZoom < 11;
  double const radiusSq = radius * radius;
  // PiMaps: a closure weighs 1e4 in routing, so it needs a tight match (half the radius), a compatible road level
  // and TomTom closure lines covering at least half of the road segment.
  double const closureRadiusSq = radiusSq / 4.0;
  double constexpr kMinClosureCoverage = 0.5;

  SegmentGrid grid(radius * 2.0);
  for (size_t l = 0; l < lines.size(); ++l)
  {
    auto const & line = lines[l];
    if (line.m_group == traffic::SpeedGroup::Unknown)
      continue;
    for (size_t i = 0; i + 1 < line.m_points.size(); ++i)
      grid.Add(line.m_points[i], line.m_points[i + 1], line.m_group, line.m_bothDirections, line.m_roadLevel, radius,
               static_cast<uint32_t>(l));
  }
  if (grid.Empty())
    return matched;

  auto const & oneWayChecker = ftypes::IsOneWayChecker::Instance();

  dataSource.ForEachInRect([&](FeatureType & f)
  {
    if (f.GetGeomType() != feature::GeomType::Line)
      return;
    feature::TypesHolder const types(f);
    auto const highwayClass = ftypes::GetHighwayClass(types);
    if (!IsColoredRoad(highwayClass))
      return;
    bool const showFreeFlow = ShowsFreeFlow(highwayClass);
    int const roadLevel = RoadLevel(highwayClass);
    if (mainRoadsOnly && highwayClass != ftypes::HighwayClass::Motorway && highwayClass != ftypes::HighwayClass::Trunk &&
        highwayClass != ftypes::HighwayClass::Primary)
      return;

    bool const oneWay = oneWayChecker(types);
    auto const fid = f.GetID();

    f.ResetGeometry();
    auto const & points = f.GetPoints(FeatureType::BEST_GEOMETRY);
    size_t const count = points.size();
    if (count < 2)
      return;

    auto & coloring = out[fid.m_mwmId];
    // RoadSegmentId stores the segment index in 15 bits.
    size_t const maxSeg = std::min<size_t>(count - 1, 0x7FFF);
    for (size_t i = 0; i < maxSeg; ++i)
    {
      m2::PointD const & a = points[i];
      m2::PointD const & b = points[i + 1];
      m2::PointD const mid = (a + b) * 0.5;
      if (!rect.IsPointInside(mid))
        continue;
      m2::PointD dir = b - a;
      double const len = dir.Length();
      if (len <= 0.0)
        continue;
      dir = dir / len;

      double bestFwd = std::numeric_limits<double>::max();
      double bestRev = std::numeric_limits<double>::max();
      auto groupFwd = traffic::SpeedGroup::Unknown;
      auto groupRev = traffic::SpeedGroup::Unknown;
      uint32_t lineFwd = 0;
      uint32_t lineRev = 0;
      double closureFwd = 0.0, closureRev = 0.0;  // covered length of the road segment

      grid.ForEachNear(mid, [&](SegmentGrid::Seg const & s)
      {
        double const d2 = DistanceToSegmentSq(mid, s.m_a, s.m_b);
        if (d2 > radiusSq)
          return;
        double const cosAngle = m2::DotProduct(dir, s.m_dir);
        bool const forward = cosAngle >= kMinBearingCos;
        bool const reverse = cosAngle <= -kMinBearingCos;
        if (!forward && !reverse)
          return;
        if (s.m_group == traffic::SpeedGroup::TempBlock)
        {
          if (d2 > closureRadiusSq || (s.m_roadLevel >= 0 && s.m_roadLevel != roadLevel))
            return;
          // Overlap of the TomTom piece projected on the road segment.
          double const t1 = m2::DotProduct(s.m_a - a, dir);
          double const t2 = m2::DotProduct(s.m_b - a, dir);
          double const overlap = std::max(0.0, std::min(std::max(t1, t2), len) - std::max(std::min(t1, t2), 0.0));
          if (forward || s.m_bothDirections)
            closureFwd += overlap;
          if (reverse || s.m_bothDirections)
            closureRev += overlap;
          return;
        }
        // A "both directions" line colours the road whichever way its geometry runs.
        if ((forward || s.m_bothDirections) && d2 < bestFwd)
        {
          bestFwd = d2;
          groupFwd = s.m_group;
          lineFwd = s.m_line;
        }
        if ((reverse || s.m_bothDirections) && d2 < bestRev)
        {
          bestRev = d2;
          groupRev = s.m_group;
          lineRev = s.m_line;
        }
      });

      if (closureFwd >= kMinClosureCoverage * len)
        groupFwd = traffic::SpeedGroup::TempBlock;
      if (closureRev >= kMinClosureCoverage * len)
        groupRev = traffic::SpeedGroup::TempBlock;

      if (!showFreeFlow)
      {
        if (groupFwd >= traffic::SpeedGroup::G4 && groupFwd != traffic::SpeedGroup::TempBlock)
          groupFwd = traffic::SpeedGroup::Unknown;
        if (groupRev >= traffic::SpeedGroup::G4 && groupRev != traffic::SpeedGroup::TempBlock)
          groupRev = traffic::SpeedGroup::Unknown;
      }

      auto const idx = static_cast<uint16_t>(i);
      using Id = traffic::TrafficInfo::RoadSegmentId;
      if (groupFwd != traffic::SpeedGroup::Unknown)
      {
        coloring[Id(fid.m_index, idx, Id::kForwardDirection)] = groupFwd;
        if (lineOf && groupFwd != traffic::SpeedGroup::TempBlock)
          (*lineOf)[fid.m_mwmId][Id(fid.m_index, idx, Id::kForwardDirection)] = lineFwd;
        ++matched;
      }
      if (!oneWay && groupRev != traffic::SpeedGroup::Unknown)
      {
        coloring[Id(fid.m_index, idx, Id::kReverseDirection)] = groupRev;
        if (lineOf && groupRev != traffic::SpeedGroup::TempBlock)
          (*lineOf)[fid.m_mwmId][Id(fid.m_index, idx, Id::kReverseDirection)] = lineRev;
        ++matched;
      }
    }
  }, rect, ReadScale(tileZoom));
  return matched;
}
}  // namespace tomtom_traffic
