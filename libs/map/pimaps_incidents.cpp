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

namespace
{
// Region-id prefixes (the country part of map region ids). Easy to extend.
char const * const kEnforcementProhibitedCountries[] = {"Switzerland", "Germany"};
}  // namespace

bool IsEnforcementKind(IncidentKind kind)
{
  return kind == IncidentKind::Police || kind == IncidentKind::MobileCamera;
}

bool IsEnforcementAlertProhibited(std::string const & regionId)
{
  for (char const * country : kEnforcementProhibitedCountries)
  {
    std::string const prefix(country);
    if (regionId.compare(0, prefix.size(), prefix) == 0 &&
        (regionId.size() == prefix.size() || regionId[prefix.size()] == '_'))
      return true;
  }
  return false;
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
