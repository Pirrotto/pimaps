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

## Traffic sources

- **TomTom** (official API, the user's own key): flow tiles for the map and the route colours, and incidents.
- **Google** (`PiMapsGoogleTraffic`, optional, off by default; turning it on shows a consent dialog each time,
  and the consent cookies are only set after "Accept"; turning it off stops requests, drops cookies and removes
  Google's traffic from the route): while navigating, every
  2 minutes, the app asks Google's public Maps web endpoint for a driving route from the current position to the
  destination, logged out, the way the Google Maps website does (approach studied from Vela Maps; our own code).
  The congested stretches of that route are matched onto PiMaps' route in the core
  (`RoutingSession::SetExternalTraffic`: same road within 30 m, same direction within 50°). Google is the primary
  source where it covers the route; TomTom fills the rest. Not an official API: it can stop working when Google changes its site, and Google may
  block it. Google sees position and destination of each request.
- While driving, traffic never changes the route by itself: `PiMapsReroutePrompt` asks first (phone card,
  Android Auto alert) when the delay on the rest of the route reaches 5 minutes.
- Closures: a TomTom closure (`TempBlock`) stays closed when Google has no data there or sees slow traffic. When
  Google sees traffic flowing on the same segment, the closure is *uncertain*: drawn grey and dashed on the route,
  announced as "Possible closure (reported by TomTom)", and avoided only if the driver says yes
  (`PiMapsReroutePrompt`). "Keep route" (or no answer) keeps it on the route for the rest of the trip
  (`RoutingSession::KeepUncertainClosure`), so a later re-plan does not avoid it without asking. If Google later
  sees traffic stopped there (G0/G1) while TomTom still closes it, the driver is asked once more ("The closure
  seems confirmed": Avoid / Keep route, `RoutingSession::GetConfirmedKeptClosureAhead`), never twice per trip. A closed segment
  (uncertain or not) the driver actually goes through counts as open for the rest of the trip, in the route
  colours and in the router (`TrafficStash::SetIgnoredClosures`). Only real GPS positions count: segments passed
  during a tunnel estimate are skipped (`RoutingSession::SetEstimatedPosition`).

## Driving alerts

`PiMapsAlertGate` speaks one alert at a time (20 s apart unless more important): road closed, accident, jam,
speed limit, others. Minor hazards and roadworks from TomTom stay on the map only. `PiMapsSpeedWarning` warns when
the speed stays above the OpenStreetMap limit by 5 km/h or 5 % for 4 s.

## Design: depth and glass

- Glass surfaces: `pimaps_glass` / `pimaps_glass_stroke` (translucent fill and light border). There is no real blur
  behind panels over the map, which is drawn with OpenGL. Eco mode (`PiMapsMotion.isEco`) makes them opaque and
  turns animations off.
- Motion: `PiMapsMotion` (spring in 450 ms, out 180 ms; only translation, scale and alpha); skipped when the
  system animations are off.
- Typography: `PiMapsType` with Roboto Flex (variable font, SIL Open Font License 1.1, downloaded by the build into
  `assets/fonts`); high-legibility mode makes it heavier and wider.

## Tunnels

Route segments carry a tunnel flag (highway-*-tunnel, set in `DirectionsEngine::LoadPathAttributes`).
`RoutingSession::GetTunnelAhead` gives the next tunnel on the route. `LocationHelper` estimates the position only
when GPS is lost (2 s) within 150 m before a tunnel entrance or inside one, at the lower of the last speed and the
traffic speed, up to the tunnel exit plus 200 m. Coarse fixes (> 50 m) are ignored only while that estimate runs.
