#pragma once

#include "traffic/speed_groups.hpp"
#include "traffic/tomtom_flow.hpp"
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
/** Details of one download, for the diagnostics line in settings. */
struct FetchInfo
{
  /** Requests actually sent for this tile (0 when the endpoints were skipped, up to 2 with the fallback). */
  int m_requests = 0;
  int m_httpCode = 0;
  bool m_legacyApi = false;
  size_t m_bytes = 0;
};

using ColoringByMwm = std::map<MwmSet::MwmId, traffic::TrafficInfo::Coloring>;
/** PiMaps (A6): for each coloured road segment, the index of the TomTom line (in the tile's list) it was matched to. */
using LineOfSegment = std::map<MwmSet::MwmId, std::map<traffic::TrafficInfo::RoadSegmentId, uint32_t>>;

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
                      std::vector<FlowLine> const & lines, ColoringByMwm & out,
                      LineOfSegment * lineOf = nullptr);
}  // namespace tomtom_traffic
