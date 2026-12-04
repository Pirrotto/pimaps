#pragma once

#include <cstdint>
#include <map>
#include <optional>
#include <string>
#include <string_view>
#include <variant>
#include <vector>

namespace traffic
{
namespace mvt
{
/**
 * @brief Minimal reader for Mapbox Vector Tiles (protobuf, spec v2).
 *
 * Only what PiMaps needs for TomTom traffic flow tiles: layers, line geometries and feature tags.
 * Coordinates are returned in tile space (0..extent, origin top-left).
 */
struct Point
{
  int32_t x = 0;
  int32_t y = 0;
};

using Value = std::variant<std::monostate, std::string, double, int64_t, uint64_t, bool>;

struct Feature
{
  enum class GeomType : uint8_t
  {
    Unknown = 0,
    Point = 1,
    LineString = 2,
    Polygon = 3
  };

  GeomType m_type = GeomType::Unknown;
  std::map<std::string, Value> m_tags;
  /** One entry per MoveTo; for lines each entry is a separate linestring. */
  std::vector<std::vector<Point>> m_parts;

  std::optional<double> GetNumber(std::string const & key) const;
  bool GetBool(std::string const & key) const;
  std::string GetString(std::string const & key) const;
};

struct Layer
{
  std::string m_name;
  uint32_t m_extent = 4096;
  std::vector<Feature> m_features;
};

/** @return std::nullopt if |data| is not a well-formed tile. */
std::optional<std::vector<Layer>> ReadTile(std::string_view data);
}  // namespace mvt
}  // namespace traffic
