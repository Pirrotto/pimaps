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
std::string_view constexpr kFlowLayer = "Traffic flow";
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

// CoMaps mercator: x in [-180, 180] (= longitude), y in [-180, 180] (web mercator scaled to degrees).
double constexpr kMercatorSpan = 360.0;

double TileCount(int zoom)
{
  return static_cast<double>(1u << zoom);
}

int ClampTile(double v, int zoom)
{
  int const n = 1 << zoom;
  return std::clamp(static_cast<int>(std::floor(v)), 0, n - 1);
}

double ToTileX(double mercX, int zoom)
{
  return (mercX + 180.0) / kMercatorSpan * TileCount(zoom);
}

double ToTileY(double mercY, int zoom)
{
  return (180.0 - mercY) / kMercatorSpan * TileCount(zoom);
}

m2::PointD TileLocalToMercator(TileId const & tile, double px, double py, double extent)
{
  double const n = TileCount(tile.m_zoom);
  double const x = (tile.m_x + px / extent) / n * kMercatorSpan - 180.0;
  double const y = 180.0 - (tile.m_y + py / extent) / n * kMercatorSpan;
  return {x, y};
}

/** Free-flowing traffic is only drawn on main roads; on minor ones only slowdowns, to keep the map readable. */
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
  };

  explicit SegmentGrid(double cellSize) : m_cellSize(cellSize) {}

  void Add(m2::PointD const & a, m2::PointD const & b, traffic::SpeedGroup group, bool bothDirections, double margin)
  {
    m2::PointD d = b - a;
    double const len = d.Length();
    if (len <= 0.0)
      return;
    d = d / len;
    size_t const idx = m_segs.size();
    m_segs.push_back({a, b, d, group, bothDirections});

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

std::vector<TileId> TilesForRect(m2::RectD const & rect, int zoom, size_t maxTiles)
{
  std::vector<TileId> tiles;
  if (rect.IsEmptyInterior())
    return tiles;

  int const x0 = ClampTile(ToTileX(rect.minX(), zoom), zoom);
  int const x1 = ClampTile(ToTileX(rect.maxX(), zoom), zoom);
  // Tile Y grows southwards.
  int const y0 = ClampTile(ToTileY(rect.maxY(), zoom), zoom);
  int const y1 = ClampTile(ToTileY(rect.minY(), zoom), zoom);

  for (int x = x0; x <= x1; ++x)
    for (int y = y0; y <= y1; ++y)
      tiles.push_back({zoom, x, y});

  if (tiles.size() > maxTiles)
  {
    double const cx = ToTileX(rect.Center().x, zoom);
    double const cy = ToTileY(rect.Center().y, zoom);
    auto const dist = [&](TileId const & t)
    {
      double const dx = t.m_x + 0.5 - cx;
      double const dy = t.m_y + 0.5 - cy;
      return dx * dx + dy * dy;
    };
    std::sort(tiles.begin(), tiles.end(), [&](TileId const & a, TileId const & b) { return dist(a) < dist(b); });
    tiles.resize(maxTiles);
  }
  return tiles;
}

m2::RectD TileRect(TileId const & tile)
{
  m2::PointD const topLeft = TileLocalToMercator(tile, 0.0, 0.0, 1.0);
  m2::PointD const bottomRight = TileLocalToMercator(tile, 1.0, 1.0, 1.0);
  return m2::RectD(topLeft.x, bottomRight.y, bottomRight.x, topLeft.y);
}

traffic::SpeedGroup ToSpeedGroup(double relativeSpeed, bool closed)
{
  if (closed)
    return traffic::SpeedGroup::TempBlock;
  double const percentage = std::clamp(relativeSpeed, 0.0, 1.0) * 100.0;
  return traffic::GetSpeedGroupByPercentage(percentage);
}

std::optional<std::vector<FlowLine>> DecodeFlowTile(TileId const & tile, std::string_view data)
{
  auto const layers = traffic::mvt::ReadTile(data);
  if (!layers)
    return std::nullopt;

  std::vector<FlowLine> lines;
  for (auto const & layer : *layers)
  {
    if (layer.m_name != kFlowLayer)
      continue;
    double const extent = layer.m_extent > 0 ? layer.m_extent : 4096.0;
    for (auto const & f : layer.m_features)
    {
      if (f.m_type != traffic::mvt::Feature::GeomType::LineString)
        continue;
      // Orbis: relative_speed. Legacy v4 "relative" style: traffic_level (also 0..1).
      auto rel = f.GetNumber("relative_speed");
      if (!rel)
        rel = f.GetNumber("traffic_level");
      bool const closed = f.GetBool("road_closure");
      if (!rel && !closed)
        continue;
      auto const group = ToSpeedGroup(rel.value_or(0.0), closed);
      bool const bothDirections = f.GetString("traffic_road_coverage") == "full";
      for (auto const & part : f.m_parts)
      {
        if (part.size() < 2)
          continue;
        FlowLine line;
        line.m_group = group;
        line.m_bothDirections = bothDirections;
        line.m_points.reserve(part.size());
        for (auto const & p : part)
          line.m_points.push_back(TileLocalToMercator(tile, p.x, p.y, extent));
        lines.push_back(std::move(line));
      }
    }
  }
  return lines;
}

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

FetchResult FetchFlowTile(std::string const & apiKey, TileId const & tile, std::vector<FlowLine> & out,
                          FetchInfo & info)
{
  if (g_useLegacyApi)
    return FetchOnce(apiKey, tile, true /* legacy */, out, info);

  auto const result = FetchOnce(apiKey, tile, false /* legacy */, out, info);
  if (result != FetchResult::Unauthorized && !(result == FetchResult::NetworkError && info.m_httpCode == 400))
    return result;

  // The key may only be enabled for the older TomTom Maps products.
  FetchInfo legacyInfo;
  auto const legacyResult = FetchOnce(apiKey, tile, true /* legacy */, out, legacyInfo);
  if (legacyResult == FetchResult::Ok || legacyResult == FetchResult::NoData)
  {
    LOG(LINFO, ("TomTom traffic: using the legacy v4 flow API"));
    g_useLegacyApi = true;
    info = legacyInfo;
    return legacyResult;
  }
  return result;
}

size_t MatchFlowLines(DataSource const & dataSource, m2::RectD const & rect, int tileZoom,
                      std::vector<FlowLine> const & lines, ColoringByMwm & out)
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

  SegmentGrid grid(radius * 2.0);
  for (auto const & line : lines)
  {
    if (line.m_group == traffic::SpeedGroup::Unknown)
      continue;
    for (size_t i = 0; i + 1 < line.m_points.size(); ++i)
      grid.Add(line.m_points[i], line.m_points[i + 1], line.m_group, line.m_bothDirections, radius);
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
        // A "both directions" line colours the road whichever way its geometry runs.
        if ((forward || s.m_bothDirections) && d2 < bestFwd)
        {
          bestFwd = d2;
          groupFwd = s.m_group;
        }
        if ((reverse || s.m_bothDirections) && d2 < bestRev)
        {
          bestRev = d2;
          groupRev = s.m_group;
        }
      });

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
        ++matched;
      }
      if (!oneWay && groupRev != traffic::SpeedGroup::Unknown)
      {
        coloring[Id(fid.m_index, idx, Id::kReverseDirection)] = groupRev;
        ++matched;
      }
    }
  }, rect, ReadScale(tileZoom));
  return matched;
}
}  // namespace tomtom_traffic
