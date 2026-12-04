#include "map/pimaps_incidents.hpp"

#include "map/bookmark_manager.hpp"

namespace pimaps
{
std::string SymbolName(IncidentKind kind)
{
  switch (kind)
  {
  case IncidentKind::Accident: return "pimaps-incident-accident";
  case IncidentKind::Roadworks: return "pimaps-incident-roadworks";
  case IncidentKind::Closed: return "pimaps-incident-closed";
  case IncidentKind::Police: return "pimaps-incident-police";
  case IncidentKind::MobileCamera: return "pimaps-incident-camera";
  case IncidentKind::Jam: return "pimaps-incident-jam";
  case IncidentKind::Hazard: break;
  }
  return "pimaps-incident-hazard";
}

void SetIncidents(BookmarkManager & bmManager, std::vector<Incident> const & incidents)
{
  auto es = bmManager.GetEditSession();
  es.ClearGroup(UserMark::Type::PIMAPS_INCIDENT);
  for (auto const & inc : incidents)
  {
    auto * mark = es.CreateUserMark<PiMapsIncidentMark>(inc.m_point);
    mark->SetKind(inc.m_kind);
  }
}
}  // namespace pimaps

PiMapsIncidentMark::PiMapsIncidentMark(m2::PointD const & ptOrg) : UserMark(ptOrg, Type::PIMAPS_INCIDENT) {}

void PiMapsIncidentMark::SetKind(pimaps::IncidentKind kind)
{
  SetDirty();
  m_kind = kind;
}

drape_ptr<df::UserPointMark::SymbolNameZoomInfo> PiMapsIncidentMark::GetSymbolNames() const
{
  auto symbol = make_unique_dp<SymbolNameZoomInfo>();
  symbol->insert(std::make_pair(1 /* zoom */, pimaps::SymbolName(m_kind)));
  return symbol;
}
