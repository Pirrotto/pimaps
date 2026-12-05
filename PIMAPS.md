# PiMaps (dev)

Private developer build of a navigation app based on [CoMaps](https://codeberg.org/comaps/comaps)
(Apache 2.0), itself a fork of Organic Maps.

Branches:
- `upstream` — unmodified CoMaps snapshot, refreshed by the "Import CoMaps upstream" workflow.
- `main` — PiMaps changes on top of upstream.

Planned additions: speed cameras and reports (user-controlled), fuel consumption and cost,
weather along the route, TomTom real-time traffic, tunnel dead reckoning.

## Police check and speed camera warnings

Warning about police checks and speed cameras is illegal in some countries (Switzerland: SVG art. 98a;
Germany: StVO §23 (1c) while driving). Every feature of this kind — the user's police / mobile camera
reports today, and any future speed-camera function — must go through one gate:

- Android: `PiMapsIncidents.isEnforcementAllowed(context)` (setting "Police check and speed camera alerts",
  off by default, AND the current country allows it). Pins, voice, popups and the report menus use it.
- Core: `pimaps::IsEnforcementAlertProhibited(regionId)` in `libs/map/pimaps_incidents.cpp`. To add a country,
  add its map region-id prefix to `kEnforcementProhibitedCountries`.

CoMaps' own speed-camera data is already removed from Swiss and German maps at map generation.
