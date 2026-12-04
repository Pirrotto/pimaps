#pragma once

#include "traffic/speed_groups.hpp"
#include "traffic/traffic_info.hpp"

#include "indexer/mwm_set.hpp"

#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"

#include <cstdint>
#include <map>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

class DataSource;

/**
 * PiMaps: real-time traffic from TomTom Orbis vector flow tiles, mapped onto CoMaps road segments.
 *
 * TomTom encodes direction in the geometry: each linestring runs in the direction of travel, and two-way
 * roads have one linestring per side. We match every road segment of the local map to the nearest flow
 * line with a compatible bearing and give it that line's speed group.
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
};

/** Details of one download, for the diagnostics line in settings. */
struct FetchInfo
{
  int m_httpCode = 0;
  bool m_legacyApi = false;
  size_t m_bytes = 0;
};

using ColoringByMwm = std::map<MwmSet::MwmId, traffic::TrafficInfo::Coloring>;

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

enum class FetchResult
{
  Ok,
  NoData,        // Empty tile or 204/404.
  Unauthorized,  // Wrong or disabled API key (401/403).
  QuotaExceeded, // 429.
  NetworkError,
};

/** Downloads and decodes one flow tile. Blocking; call from a worker thread. */
FetchResult FetchFlowTile(std::string const & apiKey, TileId const & tile, std::vector<FlowLine> & out,
                          FetchInfo & info);

/**
 * Assigns speed groups to local road segments inside |rect| that lie along |lines|.
 * Results are merged into |out| (one coloring per mwm).
 */
/**
 * @param tileZoom zoom of the flow tile: coarser tiles only match main roads, with a wider tolerance
 * (their geometry is less precise).
 * @return number of road segment directions that got a colour.
 */
size_t MatchFlowLines(DataSource const & dataSource, m2::RectD const & rect, int tileZoom,
                      std::vector<FlowLine> const & lines, ColoringByMwm & out);
}  // namespace tomtom_traffic
