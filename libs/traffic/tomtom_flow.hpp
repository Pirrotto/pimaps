#pragma once

#include "traffic/speed_groups.hpp"

#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"

#include <cstddef>
#include <optional>
#include <string_view>
#include <vector>

/**
 * PiMaps: TomTom flow tiles, the parts that need no map data (tile maths and decoding), so they can be unit
 * tested on their own. Matching onto road segments and downloading live in map/tomtom_traffic.
 */
namespace tomtom_traffic
{
struct TileId
{
  int m_zoom = 0;
  int m_x = 0;
  int m_y = 0;

  bool operator<(TileId const & o) const
  {
    if (m_zoom != o.m_zoom)
      return m_zoom < o.m_zoom;
    if (m_x != o.m_x)
      return m_x < o.m_x;
    return m_y < o.m_y;
  }
  bool operator==(TileId const & o) const { return m_zoom == o.m_zoom && m_x == o.m_x && m_y == o.m_y; }
};

/** A piece of road with uniform traffic, in mercator coordinates, ordered in the direction of travel. */
struct FlowLine
{
  std::vector<m2::PointD> m_points;
  traffic::SpeedGroup m_group = traffic::SpeedGroup::Unknown;
  /** Legacy API "full" coverage: the value applies to both directions and the geometry order is arbitrary. */
  bool m_bothDirections = false;
  /** PiMaps: coarse road level from TomTom (0 motorway/trunk, 1 primary/secondary, 2 smaller), -1 unknown. */
  int m_roadLevel = -1;
};

/** Zoom used for flow tiles: detailed enough for every road class we colour, few enough tiles per screen. */
int constexpr kTileZoom = 13;

/** Tiles at |zoom| covering |rect| (mercator), at most |maxTiles|, nearest to the rect centre first. */
std::vector<TileId> TilesForRect(m2::RectD const & rect, int zoom, size_t maxTiles);

/** Mercator bounds of a tile. */
m2::RectD TileRect(TileId const & tile);

/** Converts TomTom's relative speed (0..1) and closure flag into a CoMaps speed group. */
traffic::SpeedGroup ToSpeedGroup(double relativeSpeed, bool closed);

/** Decodes a TomTom flow tile (protobuf body). @return std::nullopt if the data is malformed. */
std::optional<std::vector<FlowLine>> DecodeFlowTile(TileId const & tile, std::string_view data);

}  // namespace tomtom_traffic
