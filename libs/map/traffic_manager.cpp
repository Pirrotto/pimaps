#include "map/traffic_manager.hpp"

#include "drape_frontend/drape_engine.hpp"
#include "drape_frontend/traffic_generator.hpp"
#include "drape_frontend/visual_params.hpp"

#include "geometry/mercator.hpp"

#include "indexer/data_source.hpp"

#include "routing/traffic_stash.hpp"

#include "platform/platform.hpp"
#include "platform/settings.hpp"

#include "base/assert.hpp"
#include "base/logging.hpp"
#include "base/timer.hpp"

#include <algorithm>
#include <functional>
#include <cmath>
#include <ctime>
#include <limits>
#include <optional>

using namespace std::chrono;

namespace
{
/** Poll interval for traffic data */
auto constexpr kUpdateInterval = minutes(1);

/** TomTom flow data is refreshed about once a minute; re-downloading a tile more often wastes quota. */
auto constexpr kTileRefreshInterval = minutes(3);
/** Older tiles are no longer shown. */
auto constexpr kTileMaxAge = minutes(10);
/** Pause after the daily/monthly quota is exhausted. */
auto constexpr kQuotaBackoff = minutes(30);
/** Keep fetching around the car for this long after the last position update, even in background. */
auto constexpr kPositionRelevance = minutes(3);

/** Square around the current position that always gets traffic (covers the next minutes of driving). */
double constexpr kPositionSquareSideM = 8000.0;
size_t constexpr kMaxViewportTiles = 16;
size_t constexpr kMaxPositionTiles = 9;
// PiMaps (A2): corridor of ±1 tile around the route, so a way round a queue is not taken for free just because no
// traffic was downloaded for it.
size_t constexpr kMaxRouteTiles = 40;
double constexpr kLongRouteM = 150000.0;
double constexpr kLongRouteCorridorM = 80000.0;
size_t constexpr kMaxCachedTiles = 96;
/** Route corridor tiles: ~6.5 km wide in central Europe, include all main roads. */
int constexpr kRouteTileZoom = 12;
/** Sampling step along the route when collecting corridor tiles (a z12 tile is 6 km or more wide). */
double constexpr kRouteSampleStepM = 500.0;

struct Area
{
  m2::RectD m_rect;
  int m_zoom;
  size_t m_maxTiles;
};

/** Flow tile zoom for a map zoom: coarser tiles when zoomed out, so the whole screen gets traffic. */
int TileZoomForViewport(int viewportZoom)
{
  // One tile zoom above the map zoom: ~2x2 to 4x4 tiles fill the screen at any zoom (z8 tiles ~110 km).
  return std::clamp(viewportZoom + 1, 8, tomtom_traffic::kTileZoom);
}

/** PiMaps (A2): the tiles the route touches from |startIdx| on (in route order), then their 8 neighbours, at most
 * kMaxRouteTiles; a route over kLongRouteM is covered for its first kLongRouteCorridorM only. */
std::vector<tomtom_traffic::TileId> CorridorTiles(std::vector<m2::PointD> const & route, size_t startIdx)
{
  std::vector<tomtom_traffic::TileId> touched;
  if (route.size() < 2 || startIdx >= route.size())
    return touched;
  double total = 0.0;
  for (size_t i = startIdx + 1; i < route.size(); ++i)
    total += mercator::DistanceOnEarth(route[i - 1], route[i]);
  double const limitM = total > kLongRouteM ? kLongRouteCorridorM : total;

  auto const addTouched = [&touched](m2::PointD const & p)
  {
    auto const r = mercator::RectByCenterXYAndSizeInMeters(p, 1.0);
    for (auto const & t : tomtom_traffic::TilesForRect(r, kRouteTileZoom, 1))
      if (std::find(touched.begin(), touched.end(), t) == touched.end())
        touched.push_back(t);
  };
  double along = 0.0;
  addTouched(route[startIdx]);
  for (size_t i = startIdx + 1; i < route.size() && along <= limitM; ++i)
  {
    m2::PointD const a = route[i - 1];
    m2::PointD const b = route[i];
    double const len = mercator::DistanceOnEarth(a, b);
    // Samples inside long route pieces too, so no tile the line crosses is skipped.
    int const steps = std::max(1, static_cast<int>(std::ceil(len / kRouteSampleStepM)));
    for (int k = 1; k <= steps; ++k)
      addTouched(a + (b - a) * (static_cast<double>(k) / steps));
    along += len;
  }

  std::vector<tomtom_traffic::TileId> tiles;
  for (auto const & t : touched)
  {
    if (tiles.size() >= kMaxRouteTiles)
      break;
    tiles.push_back(t);
  }
  int const maxIdx = (1 << kRouteTileZoom) - 1;
  for (auto const & t : touched)
  {
    for (int dy = -1; dy <= 1; ++dy)
    {
      for (int dx = -1; dx <= 1; ++dx)
      {
        if (tiles.size() >= kMaxRouteTiles)
          return tiles;
        tomtom_traffic::TileId n = t;
        n.m_x += dx;
        n.m_y += dy;
        if (n.m_x < 0 || n.m_y < 0 || n.m_x > maxIdx || n.m_y > maxIdx)
          continue;
        if (std::find(tiles.begin(), tiles.end(), n) == tiles.end())
          tiles.push_back(n);
      }
    }
  }
  return tiles;
}

std::string_view constexpr kApiKeySetting = "PiMapsTomTomApiKey";
std::string_view constexpr kOnlyInNavigationSetting = "PiMapsTrafficOnlyNav";
}  // namespace

TrafficManager::TrafficManager(DataSource const & dataSource, GetMwmsByRectFn const & getMwmsByRectFn,
                               size_t maxCacheSizeBytes, traffic::TrafficObserver & observer)
  : m_dataSource(dataSource)
  , m_getMwmsByRectFn(getMwmsByRectFn)
  , m_observer(observer)
  , m_currentDataVersion(0)
  , m_state(TrafficState::Disabled)
  , m_isRunning(true)
  , m_isPaused(false)
  , m_thread(&TrafficManager::ThreadRoutine, this)
{
  CHECK(m_getMwmsByRectFn != nullptr, ());
  // PiMaps: the API key is not read from settings.ini (backed up to the cloud); the app sets it at start.
  settings::TryGet(kOnlyInNavigationSetting, m_onlyInNavigation);
}

void TrafficManager::SetOnlyInNavigation(bool onlyInNavigation)
{
  {
    std::lock_guard<std::mutex> lock(m_mutex);
    if (m_onlyInNavigation == onlyInNavigation)
      return;
    m_onlyInNavigation = onlyInNavigation;
  }
  settings::Set(kOnlyInNavigationSetting, onlyInNavigation);
  WakeUp();
}

bool TrafficManager::IsOnlyInNavigation() const
{
  std::lock_guard<std::mutex> lock(const_cast<std::mutex &>(m_mutex));
  return m_onlyInNavigation;
}

void TrafficManager::CountRequests(int n)
{
  auto const now = std::time(nullptr);
  std::tm tm{};
  localtime_r(&now, &tm);
  std::lock_guard<std::mutex> lock(m_mutex);
  if (tm.tm_yday != m_requestsDay)
  {
    m_requestsDay = tm.tm_yday;
    m_requestsToday = 0;
  }
  m_requestsToday += n;
}

TrafficManager::~TrafficManager()
{
#ifdef DEBUG
  {
    std::lock_guard<std::mutex> lock(m_mutex);
    ASSERT(!m_isRunning, ());
  }
#endif
}

void TrafficManager::Teardown()
{
  {
    std::lock_guard<std::mutex> lock(m_mutex);
    if (!m_isRunning)
      return;
    m_isRunning = false;
  }
  m_condition.notify_one();
  m_thread.join();
}

TrafficManager::TrafficState TrafficManager::GetState() const
{
  return m_state;
}

void TrafficManager::SetStateListener(TrafficStateChangedFn const & onStateChangedFn)
{
  m_onStateChangedFn = onStateChangedFn;
}

void TrafficManager::SetEnabled(bool enabled)
{
  {
    std::lock_guard<std::mutex> lock(m_mutex);
    if (enabled == IsEnabled())
      return;
    ChangeState(enabled ? TrafficState::Enabled : TrafficState::Disabled);
  }

  m_drapeEngine.SafeCall(&df::DrapeEngine::EnableTraffic, enabled);

  if (enabled)
    WakeUp();
  else
    GetPlatform().RunTask(Platform::Thread::Gui, [this]() { m_observer.OnTrafficInfoClear(); });
}

void TrafficManager::Clear()
{
  // Called with m_mutex held; the traffic thread drops its caches when it sees the disabled state.
}

void TrafficManager::SetRoute(std::vector<m2::PointD> && polyline)
{
  bool newRoute;
  {
    std::lock_guard<std::mutex> lock(m_mutex);
    newRoute = m_route.empty() && !polyline.empty();
    m_route = std::move(polyline);
  }
  // Fetch the corridor right away for a new route; rebuilds caused by traffic itself must not loop.
  if (newRoute && IsEnabled())
    WakeUp();
}

void TrafficManager::RequestCorridor(std::vector<m2::PointD> && polyline, std::function<void()> && onReady)
{
  {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_route = std::move(polyline);
    m_corridorReadyFn = std::move(onReady);
  }
  if (IsEnabled())
    WakeUp();
}

void TrafficManager::SetApiKey(std::string const & apiKey)
{
  {
    std::lock_guard<std::mutex> lock(m_mutex);
    if (apiKey == m_apiKey)
      return;
    m_apiKey = apiKey;
    m_backoffUntil = {};
    if (m_state == TrafficState::NetworkError || m_state == TrafficState::NoData)
      ChangeState(IsEnabled() ? TrafficState::Enabled : TrafficState::Disabled);
  }
  WakeUp();
}

int TrafficManager::GetRequestsToday() const
{
  auto const now = std::time(nullptr);
  std::tm tm{};
  localtime_r(&now, &tm);
  std::lock_guard<std::mutex> lock(const_cast<std::mutex &>(m_mutex));
  return tm.tm_yday == m_requestsDay ? m_requestsToday : 0;
}

// static
std::string TrafficManager::TakeLegacyApiKey()
{
  std::string key;
  if (settings::Get(kApiKeySetting, key))
    settings::Delete(kApiKeySetting);
  return key;
}

std::string TrafficManager::GetDiagnostics() const
{
  std::lock_guard<std::mutex> lock(const_cast<std::mutex &>(m_mutex));
  if (m_state == TrafficState::Disabled)
    return "Traffic layer off";
  return m_diagnostics.empty() ? std::string("Waiting for the first update") : m_diagnostics;
}

void TrafficManager::SetDiagnostics(std::string const & text)
{
  auto const now = std::time(nullptr);
  std::tm tm{};
  localtime_r(&now, &tm);
  char buf[16];
  std::strftime(buf, sizeof(buf), "%H:%M:%S", &tm);
  std::lock_guard<std::mutex> lock(m_mutex);
  m_diagnostics = std::string(buf) + " " + text;
}

std::string TrafficManager::GetApiKey() const
{
  std::lock_guard<std::mutex> lock(const_cast<std::mutex &>(m_mutex));
  return m_apiKey;
}

void TrafficManager::WakeUp()
{
  {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_wakeUp = true;
  }
  m_condition.notify_one();
}

void TrafficManager::SetDrapeEngine(ref_ptr<df::DrapeEngine> engine)
{
  m_drapeEngine.Set(engine);
}

void TrafficManager::SetCurrentDataVersion(int64_t dataVersion)
{
  m_currentDataVersion = dataVersion;
}

void TrafficManager::OnMwmDeregistered(platform::LocalCountryFile const & countryFile)
{
  // TODO we don’t need this any more (called by Framework::OnMapDeregistered())
}

void TrafficManager::OnDestroySurface()
{
  Pause();
}

void TrafficManager::OnRecoverSurface()
{
  Resume();
}

void TrafficManager::UpdateActiveMwms(m2::RectD const & rect, std::vector<MwmSet::MwmId> & lastMwmsByRect,
                                      std::set<MwmSet::MwmId> & activeMwms)
{
  auto mwms = m_getMwmsByRectFn(rect);
  if (lastMwmsByRect == mwms)
    return;
  lastMwmsByRect = mwms;

  {
    std::lock_guard<std::mutex> lock(m_mutex);
    activeMwms.clear();
    for (auto const & mwm : mwms)
      if (mwm.IsAlive())
        activeMwms.insert(mwm);
  }
}

void TrafficManager::UpdateMyPosition(MyPosition const & myPosition)
{
  // Side of square around |myPosition|. Every mwm which is covered by the square
  // will get traffic info.
  double constexpr kSquareSideM = 5000.0;
  bool firstPosition;
  {
    std::lock_guard<std::mutex> lock(m_mutex);
    firstPosition = !m_currentPosition.second || !m_currentPosition.first.m_knownPosition;
    m_currentPosition = {myPosition, true /* initialized */};
    if (myPosition.m_knownPosition)
      m_lastPositionUpdate = steady_clock::now();
  }

  if (!IsEnabled() || !myPosition.m_knownPosition)
    return;

  m2::RectD const rect = mercator::RectByCenterXYAndSizeInMeters(myPosition.m_position, kSquareSideM / 2.0);
  UpdateActiveMwms(rect, m_lastRoutingMwmsByRect, m_activeRoutingMwms);
  if (firstPosition)
    WakeUp();
}

void TrafficManager::UpdateViewport(ScreenBase const & screen)
{
  bool movedFar = false;
  {
    std::lock_guard<std::mutex> lock(m_mutex);
    if (m_currentModelView.second)
    {
      // Refresh promptly when the user pans to a new area instead of waiting for the next poll.
      auto const & prev = m_currentModelView.first.ClipRect();
      auto const & cur = screen.ClipRect();
      movedFar = !prev.IsIntersect(cur) || cur.SizeX() > prev.SizeX() * 2.0;
    }
    m_currentModelView = {screen, true /* initialized */};
  }

  if (!IsEnabled() || m_isPaused)
    return;

  if (df::GetZoomLevel(screen.GetScale()) < df::kRoadClass0ZoomLevel)
    return;

  UpdateActiveMwms(screen.ClipRect(), m_lastDrapeMwmsByRect, m_activeDrapeMwms);
  if (movedFar)
    WakeUp();
}

void TrafficManager::ThreadRoutine()
{
  while (true)
  {
    std::string apiKey;
    std::vector<m2::RectD> rects;
    std::vector<int> zooms;
    std::vector<m2::PointD> route;
    std::optional<m2::PointD> position;
    bool onlyInNavigation = false;
    std::function<void()> corridorReadyFn;
    {
      std::unique_lock<std::mutex> lock(m_mutex);
      m_condition.wait_for(lock, kUpdateInterval, [this]() { return !m_isRunning || m_wakeUp; });
      if (!m_isRunning)
        return;
      m_wakeUp = false;

      if (!IsEnabled())
      {
        m_tileCache.clear();
        m_pushedMwms.clear();
        m_routingColorings.clear();
        continue;
      }

      auto const now = steady_clock::now();
      if (now < m_backoffUntil)
        continue;

      apiKey = m_apiKey;
      // PiMaps: "traffic only while navigating": without a route nothing is downloaded.
      onlyInNavigation = m_onlyInNavigation;

      if (!m_isPaused && m_currentModelView.second && !(onlyInNavigation && m_route.empty()))
      {
        int const viewportZoom = df::GetZoomLevel(m_currentModelView.first.GetScale());
        if (viewportZoom >= df::kRoadClass0ZoomLevel)
        {
          rects.push_back(m_currentModelView.first.ClipRect());
          zooms.push_back(TileZoomForViewport(viewportZoom));
        }
      }

      bool const positionFresh = m_currentPosition.second && m_currentPosition.first.m_knownPosition &&
                                 now - m_lastPositionUpdate < kPositionRelevance;
      if (positionFresh && !(onlyInNavigation && m_route.empty()))
        position = m_currentPosition.first.m_position;
      route = m_route;
      corridorReadyFn = std::move(m_corridorReadyFn);
      m_corridorReadyFn = nullptr;
    }

    std::vector<Area> areas;
    for (size_t i = 0; i < rects.size(); ++i)
      areas.push_back({rects[i], zooms[i], kMaxViewportTiles});
    if (position)
    {
      areas.push_back({mercator::RectByCenterXYAndSizeInMeters(*position, kPositionSquareSideM / 2.0),
                       tomtom_traffic::kTileZoom, kMaxPositionTiles});
    }

    // Route corridor: from the point nearest to the car (or the start) towards the destination.
    std::vector<tomtom_traffic::TileId> routeTiles;
    if (route.size() >= 2)
    {
      size_t startIdx = 0;
      if (position)
      {
        double best = std::numeric_limits<double>::max();
        for (size_t i = 0; i < route.size(); ++i)
        {
          double const d = route[i].SquaredLength(*position);
          if (d < best)
          {
            best = d;
            startIdx = i;
          }
        }
      }
      routeTiles = CorridorTiles(route, startIdx);
    }

    if (apiKey.empty())
    {
      SetDiagnostics("no TomTom key");
      ChangeState(TrafficState::NoData);
      continue;
    }
    if (areas.empty() && routeTiles.empty())
    {
      SetDiagnostics(onlyInNavigation ? "traffic only while navigating: start a route"
                                      : "nothing to update: zoom in on the map or start moving");
      continue;
    }

    // Order matters for the tile budget: what is around the car first, then the route, then the screen.
    std::vector<tomtom_traffic::TileId> tiles;
    auto const addTile = [&tiles](tomtom_traffic::TileId const & t)
    {
      if (std::find(tiles.begin(), tiles.end(), t) == tiles.end())
        tiles.push_back(t);
    };
    for (auto it = areas.rbegin(); it != areas.rend(); ++it)
    {
      if (it->m_maxTiles == kMaxViewportTiles)
        continue;
      for (auto const & t : tomtom_traffic::TilesForRect(it->m_rect, it->m_zoom, it->m_maxTiles))
        addTile(t);
    }
    for (auto const & t : routeTiles)
      addTile(t);
    for (auto const & a : areas)
    {
      if (a.m_maxTiles != kMaxViewportTiles)
        continue;
      for (auto const & t : tomtom_traffic::TilesForRect(a.m_rect, a.m_zoom, a.m_maxTiles))
        addTile(t);
    }

    size_t newRouteTiles = 0;
    if (corridorReadyFn)
    {
      auto const now = steady_clock::now();
      for (auto const & t : routeTiles)
      {
        auto const it = m_tileCache.find(t);
        if (it == m_tileCache.end() || now - it->second.m_fetchedAt >= kTileRefreshInterval)
          ++newRouteTiles;
      }
    }
    base::Timer corridorTimer;
    UpdateTraffic(apiKey, tiles);
    if (corridorReadyFn)
    {
      LOG(LINFO, ("PiMaps: corridor", routeTiles.size(), "tiles (", newRouteTiles, "new ) in",
                  static_cast<int>(corridorTimer.ElapsedMilliseconds()), "ms"));
      GetPlatform().RunTask(Platform::Thread::Gui, std::move(corridorReadyFn));
    }
  }
}

void TrafficManager::UpdateTraffic(std::string const & apiKey, std::vector<tomtom_traffic::TileId> const & tiles)
{
  using tomtom_traffic::FetchResult;
  using tomtom_traffic::TileId;

  auto const now = steady_clock::now();
  bool anyFetched = false;
  bool networkError = false;
  size_t tilesOk = 0, tilesEmpty = 0, tilesFailed = 0, linesTotal = 0, cachedUsed = 0;
  tomtom_traffic::FetchInfo lastInfo;
  std::string error;

  for (auto const & tile : tiles)
  {
    auto const it = m_tileCache.find(tile);
    if (it != m_tileCache.end() && now - it->second.m_fetchedAt < kTileRefreshInterval)
    {
      ++cachedUsed;
      continue;
    }

    {
      std::lock_guard<std::mutex> lock(m_mutex);
      if (!m_isRunning || !IsEnabled())
        return;
    }

    if (!anyFetched)
      ChangeState(TrafficState::WaitingData);

    std::vector<tomtom_traffic::FlowLine> lines;
    auto const result = tomtom_traffic::FetchFlowTile(apiKey, tile, lines, lastInfo);
    CountRequests(lastInfo.m_requests);
    anyFetched = true;

    if (result == FetchResult::Unauthorized)
    {
      LOG(LWARNING, ("TomTom traffic: API key rejected"));
      SetDiagnostics("TomTom rejected the key (HTTP " + std::to_string(lastInfo.m_httpCode) +
                     "): check it and that Traffic API is enabled for it. Retry in 30 min or after changing the key");
      ChangeState(TrafficState::NetworkError);
      std::lock_guard<std::mutex> lock(m_mutex);
      m_backoffUntil = now + kQuotaBackoff;
      return;
    }
    if (result == FetchResult::QuotaExceeded)
    {
      LOG(LWARNING, ("TomTom traffic: quota exceeded, pausing downloads"));
      error = "quota exceeded (HTTP 429), paused 30 min";
      std::lock_guard<std::mutex> lock(m_mutex);
      m_backoffUntil = now + kQuotaBackoff;
      break;
    }
    if (result == FetchResult::NetworkError)
    {
      networkError = true;
      ++tilesFailed;
      error = lastInfo.m_httpCode == 0 ? std::string("no connection")
              : lastInfo.m_httpCode == 200
                  ? "unreadable tile (" + std::to_string(lastInfo.m_bytes) + " bytes)"
                  : "HTTP " + std::to_string(lastInfo.m_httpCode);
      continue;
    }

    CachedTile cached;
    cached.m_fetchedAt = now;
    if (result == FetchResult::Ok)
    {
      ++tilesOk;
      linesTotal += lines.size();
      tomtom_traffic::MatchFlowLines(m_dataSource, tomtom_traffic::TileRect(tile), tile.m_zoom, lines,
                                     cached.m_coloring, &cached.m_lineOf);
      cached.m_lines = std::move(lines);
    }
    else
    {
      ++tilesEmpty;
    }
    m_tileCache[tile] = std::move(cached);
  }

  // Drop stale tiles and keep the cache bounded (oldest first).
  for (auto it = m_tileCache.begin(); it != m_tileCache.end();)
  {
    if (now - it->second.m_fetchedAt > kTileMaxAge)
      it = m_tileCache.erase(it);
    else
      ++it;
  }
  while (m_tileCache.size() > kMaxCachedTiles)
  {
    auto oldest = std::min_element(m_tileCache.begin(), m_tileCache.end(), [](auto const & a, auto const & b)
    { return a.second.m_fetchedAt < b.second.m_fetchedAt; });
    m_tileCache.erase(oldest);
  }

  tomtom_traffic::ColoringByMwm merged;
  for (auto const & [tile, cached] : m_tileCache)
  {
    for (auto const & [mwmId, coloring] : cached.m_coloring)
    {
      if (!mwmId.IsAlive() || coloring.empty())
        continue;
      auto & dst = merged[mwmId];
      for (auto const & kv : coloring)
        dst[kv.first] = kv.second;
    }
  }

  size_t segments = 0;
  for (auto const & kv : merged)
    segments += kv.second.size();

  // PiMaps (A6): before routing gets the new colours, so a rebuild already knows which queues last.
  UpdatePersistentQueues();
  PushColorings(std::move(merged));

  std::string diag = std::string(lastInfo.m_legacyApi ? "API v4" : "API Orbis");
  if (lastInfo.m_httpCode != 0)
    diag += " HTTP " + std::to_string(lastInfo.m_httpCode);
  diag += " | tiles: " + std::to_string(tilesOk) + " ok, " + std::to_string(tilesEmpty) + " empty, " +
          std::to_string(tilesFailed) + " failed, " + std::to_string(cachedUsed) + " cached | " +
          std::to_string(linesTotal) + " TomTom lines | " + std::to_string(segments) + " road segments coloured";
  if (!error.empty())
    diag += " | error: " + error;
  {
    std::lock_guard<std::mutex> lock(m_mutex);
    diag += " | requests today: " + std::to_string(m_requestsToday);
  }
  SetDiagnostics(diag);

  if (networkError && m_tileCache.empty())
    ChangeState(TrafficState::NetworkError);
  else
    ChangeState(m_tileCache.empty() ? TrafficState::NoData : TrafficState::Enabled);
}

void TrafficManager::SetPersistentIncidents(std::vector<m2::PointD> && points)
{
  std::lock_guard<std::mutex> lock(m_mutex);
  m_persistentIncidents = std::move(points);
}

void TrafficManager::UpdatePersistentQueues()
{
  using traffic::SpeedGroup;
  std::vector<m2::PointD> incidents;
  {
    std::lock_guard<std::mutex> lock(m_mutex);
    incidents = m_persistentIncidents;
  }

  // Every TomTom line of the cached tiles, by (tile, index).
  struct Ref
  {
    tomtom_traffic::TileId const * m_tile;
    uint32_t m_index;
    double m_lengthM;
  };
  std::vector<Ref> refs;
  std::map<tomtom_traffic::TileId, std::vector<size_t>> refOf;  // tile -> ref index per line (or SIZE_MAX)
  for (auto const & [tile, cached] : m_tileCache)
  {
    auto & idx = refOf[tile];
    idx.assign(cached.m_lines.size(), std::numeric_limits<size_t>::max());
    for (size_t l = 0; l < cached.m_lines.size(); ++l)
    {
      auto const & line = cached.m_lines[l];
      if (line.m_points.size() < 2 || line.m_group == SpeedGroup::Unknown || line.m_group == SpeedGroup::TempBlock ||
          line.m_group > SpeedGroup::G3)
        continue;
      double len = 0.0;
      for (size_t i = 1; i < line.m_points.size(); ++i)
        len += mercator::DistanceOnEarth(line.m_points[i - 1], line.m_points[i]);
      idx[l] = refs.size();
      refs.push_back({&tile, static_cast<uint32_t>(l), len});
    }
  }
  auto const lineOf = [&](Ref const & r) -> tomtom_traffic::FlowLine const & {
    return m_tileCache.at(*r.m_tile).m_lines[r.m_index];
  };

  // G0/G1 lines that touch end to end (also across tiles, which cut lines at their border) form one queue.
  std::vector<size_t> parent(refs.size());
  for (size_t i = 0; i < parent.size(); ++i)
    parent[i] = i;
  std::function<size_t(size_t)> const find = [&](size_t i) { return parent[i] == i ? i : parent[i] = find(parent[i]); };
  double constexpr kCell = 2e-4;  // mercator units, about 15-20 m here
  std::map<std::pair<int64_t, int64_t>, std::vector<size_t>> ends;
  auto const cellOf = [](m2::PointD const & p)
  { return std::make_pair(static_cast<int64_t>(std::floor(p.x / kCell)), static_cast<int64_t>(std::floor(p.y / kCell))); };
  for (size_t i = 0; i < refs.size(); ++i)
  {
    auto const & line = lineOf(refs[i]);
    if (line.m_group != SpeedGroup::G0 && line.m_group != SpeedGroup::G1)
      continue;
    for (auto const & p : {line.m_points.front(), line.m_points.back()})
    {
      auto const c = cellOf(p);
      for (int64_t dx = -1; dx <= 1; ++dx)
      {
        for (int64_t dy = -1; dy <= 1; ++dy)
        {
          auto const it = ends.find({c.first + dx, c.second + dy});
          if (it == ends.end())
            continue;
          for (size_t j : it->second)
            parent[find(i)] = find(j);
        }
      }
      ends[c].push_back(i);
    }
  }
  std::map<size_t, double> chainM;
  for (size_t i = 0; i < refs.size(); ++i)
  {
    auto const g = lineOf(refs[i]).m_group;
    if (g == SpeedGroup::G0 || g == SpeedGroup::G1)
      chainM[find(i)] += refs[i].m_lengthM;
  }

  std::vector<bool> persistent(refs.size(), false);
  double persistentM = 0.0;
  std::set<size_t> stretches;
  for (size_t i = 0; i < refs.size(); ++i)
  {
    auto const g = lineOf(refs[i]).m_group;
    if ((g == SpeedGroup::G0 || g == SpeedGroup::G1) && chainM[find(i)] >= routing::kPersistentQueueMinM)
    {
      persistent[i] = true;
      persistentM += refs[i].m_lengthM;
      stretches.insert(find(i));
    }
  }
  // Slow lines (G0..G3) within 500 m of roadworks, an accident or a closure: that queue lasts too.
  for (size_t i = 0; i < refs.size() && !incidents.empty(); ++i)
  {
    if (persistent[i])
      continue;
    auto const & pts = lineOf(refs[i]).m_points;
    bool near = false;
    for (auto const & inc : incidents)
    {
      for (size_t k = 1; k < pts.size() && !near; ++k)
      {
        m2::PointD const ab = pts[k] - pts[k - 1];
        double const len2 = ab.SquaredLength();
        double const t = len2 > 0.0 ? std::clamp(m2::DotProduct(inc - pts[k - 1], ab) / len2, 0.0, 1.0) : 0.0;
        near = mercator::DistanceOnEarth(inc, pts[k - 1] + ab * t) <= routing::kPersistentIncidentM;
      }
      if (near)
        break;
    }
    if (near)
    {
      persistent[i] = true;
      persistentM += refs[i].m_lengthM;
      stretches.insert(refs.size() + i);
    }
  }

  // The road segments matched to those lines, by country file.
  std::map<std::string, std::set<traffic::TrafficInfo::RoadSegmentId>> byCountry;
  for (auto const & [tile, cached] : m_tileCache)
  {
    auto const & idx = refOf[tile];
    for (auto const & [mwmId, segs] : cached.m_lineOf)
    {
      if (!mwmId.IsAlive())
        continue;
      std::set<traffic::TrafficInfo::RoadSegmentId> * dst = nullptr;
      for (auto const & [rsid, line] : segs)
      {
        if (line >= idx.size() || idx[line] == std::numeric_limits<size_t>::max() || !persistent[idx[line]])
          continue;
        if (!dst)
          dst = &byCountry[mwmId.GetInfo()->GetCountryName()];
        dst->insert(rsid);
      }
    }
  }

  std::pair<int, size_t> const summary{static_cast<int>(std::round(persistentM / 100.0)), stretches.size()};
  if (summary != m_lastPersistentLog)
  {
    m_lastPersistentLog = summary;
    LOG(LINFO, ("PiMaps: persistent queues", summary.first / 10.0, "km on", summary.second, "stretches"));
  }
  routing::TrafficStash::SetPersistentMap(std::move(byCountry));
}

void TrafficManager::PushColorings(tomtom_traffic::ColoringByMwm && colorings)
{
  std::set<MwmSet::MwmId> pushed;
  int64_t const version = m_currentDataVersion;

  for (auto & [mwmId, coloring] : colorings)
  {
    pushed.insert(mwmId);
    traffic::TrafficInfo::Coloring copy = coloring;
    traffic::TrafficInfo drapeInfo(mwmId, version, std::move(copy));
    m_drapeEngine.SafeCall(&df::DrapeEngine::UpdateTraffic, static_cast<traffic::TrafficInfo const &>(drapeInfo));

    // Every routing update rebuilds the active route, so only send real changes.
    auto const prev = m_routingColorings.find(mwmId);
    if (prev != m_routingColorings.end() && prev->second == coloring)
      continue;
    m_routingColorings[mwmId] = coloring;
    // RoutingSession re-posts to the GUI thread itself.
    m_observer.OnTrafficInfoAdded(traffic::TrafficInfo(mwmId, version, std::move(coloring)));
  }

  for (auto const & mwmId : m_pushedMwms)
  {
    if (pushed.count(mwmId) != 0)
      continue;
    m_routingColorings.erase(mwmId);
    m_observer.OnTrafficInfoRemoved(mwmId);
    m_drapeEngine.SafeCall(&df::DrapeEngine::ClearTrafficCache, mwmId);
  }
  m_pushedMwms = std::move(pushed);
}

bool TrafficManager::IsEnabled() const
{
  return m_state != TrafficState::Disabled;
}

bool TrafficManager::IsInvalidState() const
{
  return m_state == TrafficState::NetworkError;
}

void TrafficManager::ChangeState(TrafficState newState)
{
  if (m_state == newState)
    return;

  m_state = newState;

  GetPlatform().RunTask(Platform::Thread::Gui, [this, newState]()
  {
    if (m_onStateChangedFn != nullptr)
      m_onStateChangedFn(newState);
  });
}

void TrafficManager::OnMapStyleChanged()
{
  if (!IsEnabled())
    return;
  // Let drape re-read the tiles with the new style first.
  GetPlatform().RunDelayedTask(Platform::Thread::Background, seconds(2), [this]() { WakeUp(); });
}

void TrafficManager::OnEnterForeground()
{
  Resume();
}

void TrafficManager::OnEnterBackground()
{
  Pause();
}

void TrafficManager::Pause()
{
  m_isPaused = true;
}

void TrafficManager::Resume()
{
  if (!m_isPaused)
    return;

  m_isPaused = false;
  WakeUp();
}

void TrafficManager::SetSimplifiedColorScheme(bool simplified)
{
  m_hasSimplifiedColorScheme = simplified;
  m_drapeEngine.SafeCall(&df::DrapeEngine::SetSimplifiedTrafficColors, simplified);
}

std::string DebugPrint(TrafficManager::TrafficState state)
{
  switch (state)
  {
  case TrafficManager::TrafficState::Disabled: return "Disabled";
  case TrafficManager::TrafficState::Enabled: return "Enabled";
  case TrafficManager::TrafficState::WaitingData: return "WaitingData";
  case TrafficManager::TrafficState::Outdated: return "Outdated";
  case TrafficManager::TrafficState::NoData: return "NoData";
  case TrafficManager::TrafficState::NetworkError: return "NetworkError";
  case TrafficManager::TrafficState::ExpiredData: return "ExpiredData";
  case TrafficManager::TrafficState::ExpiredApp: return "ExpiredApp";
  default: ASSERT(false, ("Unknown state"));
  }
  return "Unknown";
}
