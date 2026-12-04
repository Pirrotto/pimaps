#include "traffic/mvt_reader.hpp"

#include <cstring>

namespace traffic
{
namespace mvt
{
namespace
{
// Protobuf wire types.
uint32_t constexpr kVarint = 0;
uint32_t constexpr kFixed64 = 1;
uint32_t constexpr kLengthDelimited = 2;
uint32_t constexpr kFixed32 = 5;

class PbReader
{
public:
  explicit PbReader(std::string_view data) : m_data(data) {}

  bool AtEnd() const { return m_pos >= m_data.size(); }
  bool Failed() const { return m_failed; }

  bool ReadVarint(uint64_t & out)
  {
    out = 0;
    for (int shift = 0; shift < 64; shift += 7)
    {
      if (m_pos >= m_data.size())
        return Fail();
      auto const byte = static_cast<uint8_t>(m_data[m_pos++]);
      out |= static_cast<uint64_t>(byte & 0x7F) << shift;
      if ((byte & 0x80) == 0)
        return true;
    }
    return Fail();
  }

  bool ReadKey(uint32_t & field, uint32_t & wireType)
  {
    uint64_t key;
    if (!ReadVarint(key))
      return false;
    field = static_cast<uint32_t>(key >> 3);
    wireType = static_cast<uint32_t>(key & 0x7);
    return true;
  }

  bool ReadBytes(std::string_view & out)
  {
    uint64_t len;
    if (!ReadVarint(len))
      return false;
    if (len > m_data.size() - m_pos)
      return Fail();
    out = m_data.substr(m_pos, static_cast<size_t>(len));
    m_pos += static_cast<size_t>(len);
    return true;
  }

  bool ReadFixed64(uint64_t & out)
  {
    if (m_data.size() - m_pos < 8)
      return Fail();
    std::memcpy(&out, m_data.data() + m_pos, 8);  // Little-endian on all supported targets.
    m_pos += 8;
    return true;
  }

  bool ReadFixed32(uint32_t & out)
  {
    if (m_data.size() - m_pos < 4)
      return Fail();
    std::memcpy(&out, m_data.data() + m_pos, 4);
    m_pos += 4;
    return true;
  }

  bool Skip(uint32_t wireType)
  {
    switch (wireType)
    {
    case kVarint:
    {
      uint64_t v;
      return ReadVarint(v);
    }
    case kFixed64:
    {
      uint64_t v;
      return ReadFixed64(v);
    }
    case kLengthDelimited:
    {
      std::string_view v;
      return ReadBytes(v);
    }
    case kFixed32:
    {
      uint32_t v;
      return ReadFixed32(v);
    }
    default: return Fail();
    }
  }

private:
  bool Fail()
  {
    m_failed = true;
    return false;
  }

  std::string_view m_data;
  size_t m_pos = 0;
  bool m_failed = false;
};

bool ReadPackedVarints(std::string_view data, std::vector<uint32_t> & out)
{
  PbReader r(data);
  while (!r.AtEnd())
  {
    uint64_t v;
    if (!r.ReadVarint(v))
      return false;
    out.push_back(static_cast<uint32_t>(v));
  }
  return true;
}

int32_t ZigZag(uint32_t v)
{
  return static_cast<int32_t>((v >> 1) ^ (~(v & 1) + 1));
}

bool ReadValue(std::string_view data, Value & out)
{
  PbReader r(data);
  while (!r.AtEnd())
  {
    uint32_t field, wireType;
    if (!r.ReadKey(field, wireType))
      return false;
    switch (field)
    {
    case 1:  // string_value
    {
      std::string_view s;
      if (wireType != kLengthDelimited || !r.ReadBytes(s))
        return false;
      out = std::string(s);
      break;
    }
    case 2:  // float_value
    {
      uint32_t bits;
      if (wireType != kFixed32 || !r.ReadFixed32(bits))
        return false;
      float f;
      std::memcpy(&f, &bits, sizeof(f));
      out = static_cast<double>(f);
      break;
    }
    case 3:  // double_value
    {
      uint64_t bits;
      if (wireType != kFixed64 || !r.ReadFixed64(bits))
        return false;
      double d;
      std::memcpy(&d, &bits, sizeof(d));
      out = d;
      break;
    }
    case 4:  // int_value
    case 5:  // uint_value
    case 6:  // sint_value
    case 7:  // bool_value
    {
      uint64_t v;
      if (wireType != kVarint || !r.ReadVarint(v))
        return false;
      if (field == 4)
        out = static_cast<int64_t>(v);
      else if (field == 5)
        out = v;
      else if (field == 6)
        out = static_cast<int64_t>((v >> 1) ^ (~(v & 1) + 1));
      else
        out = v != 0;
      break;
    }
    default:
      if (!r.Skip(wireType))
        return false;
    }
  }
  return true;
}

void DecodeGeometry(std::vector<uint32_t> const & cmds, Feature & feature)
{
  int32_t x = 0;
  int32_t y = 0;
  size_t i = 0;
  while (i < cmds.size())
  {
    uint32_t const cmdInt = cmds[i++];
    uint32_t const cmd = cmdInt & 0x7;
    uint32_t const count = cmdInt >> 3;
    if (cmd == 1 || cmd == 2)  // MoveTo, LineTo
    {
      for (uint32_t k = 0; k < count; ++k)
      {
        if (i + 2 > cmds.size())
          return;
        x += ZigZag(cmds[i++]);
        y += ZigZag(cmds[i++]);
        if (cmd == 1)
          feature.m_parts.emplace_back();
        if (feature.m_parts.empty())
          feature.m_parts.emplace_back();
        feature.m_parts.back().push_back({x, y});
      }
    }
    else if (cmd == 7)  // ClosePath, no parameters.
    {
      if (!feature.m_parts.empty() && !feature.m_parts.back().empty())
        feature.m_parts.back().push_back(feature.m_parts.back().front());
    }
    else
    {
      return;  // Unknown command: stop decoding this feature.
    }
  }
}

bool ReadLayer(std::string_view data, Layer & layer)
{
  PbReader r(data);
  std::vector<std::string> keys;
  std::vector<Value> values;
  struct RawFeature
  {
    std::vector<uint32_t> m_tags;
    std::vector<uint32_t> m_geometry;
    uint32_t m_type = 0;
  };
  std::vector<RawFeature> rawFeatures;

  while (!r.AtEnd())
  {
    uint32_t field, wireType;
    if (!r.ReadKey(field, wireType))
      return false;
    if (field == 1 && wireType == kLengthDelimited)  // name
    {
      std::string_view s;
      if (!r.ReadBytes(s))
        return false;
      layer.m_name = std::string(s);
    }
    else if (field == 2 && wireType == kLengthDelimited)  // feature
    {
      std::string_view fdata;
      if (!r.ReadBytes(fdata))
        return false;
      PbReader fr(fdata);
      RawFeature raw;
      while (!fr.AtEnd())
      {
        uint32_t ff, fw;
        if (!fr.ReadKey(ff, fw))
          return false;
        if ((ff == 2 || ff == 4) && fw == kLengthDelimited)  // tags / geometry (packed)
        {
          std::string_view packed;
          if (!fr.ReadBytes(packed) || !ReadPackedVarints(packed, ff == 2 ? raw.m_tags : raw.m_geometry))
            return false;
        }
        else if (ff == 3 && fw == kVarint)  // type
        {
          uint64_t t;
          if (!fr.ReadVarint(t))
            return false;
          raw.m_type = static_cast<uint32_t>(t);
        }
        else if (!fr.Skip(fw))
        {
          return false;
        }
      }
      rawFeatures.push_back(std::move(raw));
    }
    else if (field == 3 && wireType == kLengthDelimited)  // keys
    {
      std::string_view s;
      if (!r.ReadBytes(s))
        return false;
      keys.emplace_back(s);
    }
    else if (field == 4 && wireType == kLengthDelimited)  // values
    {
      std::string_view s;
      if (!r.ReadBytes(s))
        return false;
      Value v;
      if (!ReadValue(s, v))
        return false;
      values.push_back(std::move(v));
    }
    else if (field == 5 && wireType == kVarint)  // extent
    {
      uint64_t e;
      if (!r.ReadVarint(e))
        return false;
      layer.m_extent = static_cast<uint32_t>(e);
    }
    else if (!r.Skip(wireType))
    {
      return false;
    }
  }

  layer.m_features.reserve(rawFeatures.size());
  for (auto & raw : rawFeatures)
  {
    Feature f;
    f.m_type = raw.m_type <= 3 ? static_cast<Feature::GeomType>(raw.m_type) : Feature::GeomType::Unknown;
    for (size_t i = 0; i + 1 < raw.m_tags.size(); i += 2)
    {
      auto const k = raw.m_tags[i];
      auto const v = raw.m_tags[i + 1];
      if (k < keys.size() && v < values.size())
        f.m_tags[keys[k]] = values[v];
    }
    DecodeGeometry(raw.m_geometry, f);
    layer.m_features.push_back(std::move(f));
  }
  return true;
}
}  // namespace

std::optional<double> Feature::GetNumber(std::string const & key) const
{
  auto const it = m_tags.find(key);
  if (it == m_tags.end())
    return std::nullopt;
  if (auto const * d = std::get_if<double>(&it->second))
    return *d;
  if (auto const * i = std::get_if<int64_t>(&it->second))
    return static_cast<double>(*i);
  if (auto const * u = std::get_if<uint64_t>(&it->second))
    return static_cast<double>(*u);
  return std::nullopt;
}

bool Feature::GetBool(std::string const & key) const
{
  auto const it = m_tags.find(key);
  if (it == m_tags.end())
    return false;
  if (auto const * b = std::get_if<bool>(&it->second))
    return *b;
  if (auto const * s = std::get_if<std::string>(&it->second))
    return *s == "true";
  if (auto const n = GetNumber(key))
    return *n != 0.0;
  return false;
}

std::string Feature::GetString(std::string const & key) const
{
  auto const it = m_tags.find(key);
  if (it == m_tags.end())
    return {};
  if (auto const * s = std::get_if<std::string>(&it->second))
    return *s;
  return {};
}

std::optional<std::vector<Layer>> ReadTile(std::string_view data)
{
  PbReader r(data);
  std::vector<Layer> layers;
  while (!r.AtEnd())
  {
    uint32_t field, wireType;
    if (!r.ReadKey(field, wireType))
      return std::nullopt;
    if (field == 3 && wireType == kLengthDelimited)
    {
      std::string_view ldata;
      if (!r.ReadBytes(ldata))
        return std::nullopt;
      Layer layer;
      if (!ReadLayer(ldata, layer))
        return std::nullopt;
      layers.push_back(std::move(layer));
    }
    else if (!r.Skip(wireType))
    {
      return std::nullopt;
    }
  }
  return layers;
}
}  // namespace mvt
}  // namespace traffic
