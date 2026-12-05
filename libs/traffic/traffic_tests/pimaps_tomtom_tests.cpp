// PiMaps: tests for the MVT reader and the TomTom flow-tile helpers.
#include "testing/testing.hpp"

#include "traffic/mvt_reader.hpp"
#include "traffic/speed_groups.hpp"
#include "traffic/tomtom_flow.hpp"

#include "geometry/mercator.hpp"

#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

namespace pimaps_tomtom_tests
{
using namespace std;

// ---- tiny protobuf writer -------------------------------------------------------------------------------
void Varint(string & out, uint64_t v)
{
  while (v >= 0x80)
  {
    out.push_back(static_cast<char>((v & 0x7F) | 0x80));
    v >>= 7;
  }
  out.push_back(static_cast<char>(v));
}

void Key(string & out, uint32_t field, uint32_t wire) { Varint(out, (static_cast<uint64_t>(field) << 3) | wire); }

void Bytes(string & out, uint32_t field, string const & data)
{
  Key(out, field, 2);
  Varint(out, data.size());
  out += data;
}

void Packed(string & out, uint32_t field, vector<uint32_t> const & values)
{
  string body;
  for (auto v : values)
    Varint(body, v);
  Bytes(out, field, body);
}

uint32_t ZigZag(int32_t v) { return static_cast<uint32_t>((v << 1) ^ (v >> 31)); }

string DoubleValue(double d)
{
  string v;
  Key(v, 3, 1);  // double_value, fixed64
  uint64_t bits;
  memcpy(&bits, &d, sizeof(bits));
  for (int i = 0; i < 8; ++i)
    v.push_back(static_cast<char>((bits >> (8 * i)) & 0xFF));
  return v;
}

string BoolValue(bool b)
{
  string v;
  Key(v, 7, 0);
  Varint(v, b ? 1 : 0);
  return v;
}

/// One "Traffic flow" layer with one line feature from (100,100) to (200,100) in tile space.
string MakeFlowTile(vector<uint32_t> const & geometry, double relativeSpeed, bool closed)
{
  string feature;
  Packed(feature, 2, {0, 0, 1, 1});  // tags: relative_speed=values[0], road_closure=values[1]
  Key(feature, 3, 0);
  Varint(feature, 2);                // LINESTRING
  Packed(feature, 4, geometry);

  string layer;
  Key(layer, 15, 0);
  Varint(layer, 2);                  // version
  Bytes(layer, 1, "Traffic flow");
  Bytes(layer, 2, feature);
  Bytes(layer, 3, "relative_speed");
  Bytes(layer, 3, "road_closure");
  Bytes(layer, 4, DoubleValue(relativeSpeed));
  Bytes(layer, 4, BoolValue(closed));
  Key(layer, 5, 0);
  Varint(layer, 4096);               // extent

  string tile;
  Bytes(tile, 3, layer);
  return tile;
}

vector<uint32_t> const kLine = {(1u << 3) | 1, ZigZag(100), ZigZag(100), (1u << 3) | 2, ZigZag(100), ZigZag(0)};

// ---- mvt_reader ---------------------------------------------------------------------------------------
UNIT_TEST(PiMaps_Mvt_MinimalValidTile)
{
  auto const layers = traffic::mvt::ReadTile(MakeFlowTile(kLine, 0.5, false));
  TEST(layers, ());
  TEST_EQUAL(layers->size(), 1, ());
  auto const & layer = layers->front();
  TEST_EQUAL(layer.m_name, "Traffic flow", ());
  TEST_EQUAL(layer.m_extent, 4096, ());
  TEST_EQUAL(layer.m_features.size(), 1, ());
  auto const & f = layer.m_features.front();
  TEST(f.m_type == traffic::mvt::Feature::GeomType::LineString, ());
  TEST_EQUAL(f.m_parts.size(), 1, ());
  TEST_EQUAL(f.m_parts[0].size(), 2, ());
  TEST_EQUAL(f.m_parts[0][1].x, 200, ());
  TEST_EQUAL(f.m_parts[0][1].y, 100, ());
  TEST(f.GetNumber("relative_speed"), ());
  TEST_ALMOST_EQUAL_ABS(*f.GetNumber("relative_speed"), 0.5, 1e-9, ());
  TEST(!f.GetBool("road_closure"), ());
}

UNIT_TEST(PiMaps_Mvt_TruncatedData)
{
  string const tile = MakeFlowTile(kLine, 0.5, false);
  for (size_t cut : {size_t{1}, tile.size() / 2, tile.size() - 1})
    TEST(!traffic::mvt::ReadTile(string_view(tile).substr(0, cut)), (cut));
}

UNIT_TEST(PiMaps_Mvt_VarintTooLong)
{
  string bad;
  Key(bad, 3, 2);
  for (int i = 0; i < 11; ++i)
    bad.push_back(static_cast<char>(0xFF));  // never terminates within 64 bits
  TEST(!traffic::mvt::ReadTile(bad), ());
}

UNIT_TEST(PiMaps_Mvt_LengthOutOfBounds)
{
  string bad;
  Key(bad, 3, 2);
  Varint(bad, 1000);  // claims 1000 bytes, has 3
  bad += "abc";
  TEST(!traffic::mvt::ReadTile(bad), ());
}

UNIT_TEST(PiMaps_Mvt_UnknownGeometryCommand)
{
  // MoveTo, LineTo, then command 5 (unknown): decoding of the feature stops, what came before is kept.
  vector<uint32_t> geometry = kLine;
  geometry.push_back((1u << 3) | 5);
  geometry.push_back(ZigZag(1));
  auto const layers = traffic::mvt::ReadTile(MakeFlowTile(geometry, 0.5, false));
  TEST(layers, ());
  auto const & f = layers->front().m_features.front();
  TEST_EQUAL(f.m_parts.size(), 1, ());
  TEST_EQUAL(f.m_parts[0].size(), 2, ());
}

// ---- tomtom_flow ---------------------------------------------------------------------------------------
UNIT_TEST(PiMaps_TomTom_ToSpeedGroup)
{
  using traffic::SpeedGroup;
  TEST_EQUAL(tomtom_traffic::ToSpeedGroup(0.5, true), SpeedGroup::TempBlock, ());
  TEST_EQUAL(tomtom_traffic::ToSpeedGroup(0.05, false), SpeedGroup::G0, ());
  TEST_EQUAL(tomtom_traffic::ToSpeedGroup(0.5, false), SpeedGroup::G3, ());
  TEST_EQUAL(tomtom_traffic::ToSpeedGroup(0.9, false), SpeedGroup::G5, ());
  // Out of range values are clamped.
  TEST_EQUAL(tomtom_traffic::ToSpeedGroup(1.7, false), SpeedGroup::G5, ());
  TEST_EQUAL(tomtom_traffic::ToSpeedGroup(-1.0, false), tomtom_traffic::ToSpeedGroup(0.0, false), ());
}

UNIT_TEST(PiMaps_TomTom_TilesForRect)
{
  // Zurich, ~1 km square at z13: a handful of tiles, all containing part of the rect, centre tile first.
  m2::PointD const zurich = mercator::FromLatLon(47.3769, 8.5417);
  auto const rect = mercator::RectByCenterXYAndSizeInMeters(zurich, 500.0);
  auto const tiles = tomtom_traffic::TilesForRect(rect, 13, 16);
  TEST(!tiles.empty(), ());
  TEST_LESS_OR_EQUAL(tiles.size(), 4, ());
  TEST(tomtom_traffic::TileRect(tiles.front()).IsPointInside(zurich), ());
  for (auto const & t : tiles)
  {
    TEST_EQUAL(t.m_zoom, 13, ());
    TEST(tomtom_traffic::TileRect(t).IsIntersect(rect), ());
  }
  // The tile budget is respected.
  auto const big = mercator::RectByCenterXYAndSizeInMeters(zurich, 20000.0);
  TEST_EQUAL(tomtom_traffic::TilesForRect(big, 13, 9).size(), 9, ());
}

UNIT_TEST(PiMaps_TomTom_DecodeFlowTile)
{
  tomtom_traffic::TileId const tile{13, 4290, 2867};
  auto const lines = tomtom_traffic::DecodeFlowTile(tile, MakeFlowTile(kLine, 0.5, false));
  TEST(lines, ());
  TEST_EQUAL(lines->size(), 1, ());
  auto const & line = lines->front();
  TEST_EQUAL(line.m_group, traffic::SpeedGroup::G3, ());
  TEST_EQUAL(line.m_points.size(), 2, ());
  auto const r = tomtom_traffic::TileRect(tile);
  for (auto const & p : line.m_points)
    TEST(r.IsPointInside(p), (p));
  // West to east: x grows, y stays.
  TEST_LESS(line.m_points[0].x, line.m_points[1].x, ());
  TEST_ALMOST_EQUAL_ABS(line.m_points[0].y, line.m_points[1].y, 1e-9, ());

  auto const closed = tomtom_traffic::DecodeFlowTile(tile, MakeFlowTile(kLine, 0.5, true));
  TEST(closed && !closed->empty(), ());
  TEST_EQUAL(closed->front().m_group, traffic::SpeedGroup::TempBlock, ());

  TEST(!tomtom_traffic::DecodeFlowTile(tile, "not a tile"), ());
}
}  // namespace pimaps_tomtom_tests
