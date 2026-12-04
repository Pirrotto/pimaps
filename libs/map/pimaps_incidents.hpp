#pragma once

#include "map/user_mark.hpp"

#include <string>
#include <vector>

class BookmarkManager;

namespace pimaps
{
// Kinds shared with the Android side (IncidentKind in PiMapsIncidents.java). Do not reorder.
enum class IncidentKind : int
{
  Accident = 0,
  Roadworks = 1,
  Closed = 2,
  Hazard = 3,
  Police = 4,
  MobileCamera = 5,
  Jam = 6,
};

struct Incident
{
  m2::PointD m_point;  // mercator
  IncidentKind m_kind = IncidentKind::Hazard;
};

/// Replaces all incident marks on the map. Gui thread only.
void SetIncidents(BookmarkManager & bmManager, std::vector<Incident> const & incidents);

std::string SymbolName(IncidentKind kind);
}  // namespace pimaps

class PiMapsIncidentMark : public UserMark
{
public:
  explicit PiMapsIncidentMark(m2::PointD const & ptOrg);

  void SetKind(pimaps::IncidentKind kind);

  bool SymbolIsPOI() const override { return true; }
  dp::Anchor GetAnchor() const override { return dp::Anchor::Bottom; }
  df::DepthLayer GetDepthLayer() const override { return df::DepthLayer::RoutingBottomMarkLayer; }
  uint16_t GetPriority() const override { return static_cast<uint16_t>(Priority::RoadWarning); }
  df::SpecialDisplacement GetDisplacement() const override { return df::SpecialDisplacement::SpecialModeUserMark; }
  drape_ptr<SymbolNameZoomInfo> GetSymbolNames() const override;
  int GetMinZoom() const override { return 10; }

private:
  pimaps::IncidentKind m_kind = pimaps::IncidentKind::Hazard;
};
