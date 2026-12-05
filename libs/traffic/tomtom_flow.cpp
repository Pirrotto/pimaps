#include "traffic/tomtom_flow.hpp"

#include "traffic/mvt_reader.hpp"

#include "geometry/mercator.hpp"

#include <algorithm>
#include <cmath>
#include <string>

namespace tomtom_traffic
{
namespace
{
std::string_view constexpr kFlowLayer = "Traffic flow";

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

namespace
{
/**
 * PiMaps: coarse road level from the tile tags. Orbis: "road_category" (motorway, trunk, primary, secondary, ...);
 * legacy v4: numeric "road_type" (0 motorway, 1 international, 2 major, 3 secondary, 4+ smaller).
 */
int RoadLevelFromTags(traffic::mvt::Feature const & f)
{
  auto const category = f.GetString("road_category");
  if (category == "motorway" || category == "trunk")
    return 0;
  if (category == "primary" || category == "secondary")
    return 1;
  if (!category.empty())
    return 2;
  if (auto const type = f.GetNumber("road_type"))
    return *type <= 1 ? 0 : (*type <= 3 ? 1 : 2);
  return -1;
}
}  // namespace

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
      int const roadLevel = RoadLevelFromTags(f);
      for (auto const & part : f.m_parts)
      {
        if (part.size() < 2)
          continue;
        FlowLine line;
        line.m_group = group;
        line.m_bothDirections = bothDirections;
        line.m_roadLevel = roadLevel;
        line.m_points.reserve(part.size());
        for (auto const & p : part)
          line.m_points.push_back(TileLocalToMercator(tile, p.x, p.y, extent));
        lines.push_back(std::move(line));
      }
    }
  }
  return lines;
}

}  // namespace tomtom_traffic
