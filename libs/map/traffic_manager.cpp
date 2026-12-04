#include "map/traffic_manager.hpp"

#include "drape_frontend/drape_engine.hpp"
#include "drape_frontend/traffic_generator.hpp"
#include "drape_frontend/visual_params.hpp"

#include "geometry/mercator.hpp"

#include "indexer/data_source.hpp"

#include "platform/platform.hpp"
#include "platform/settings.hpp"

#include "base/assert.hpp"
#include "base/logging.hpp"

#include <algorithm>
#include <ctime>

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
size_t constexpr kMaxViewportTiles = 12;
size_t constexpr kMaxPositionTiles = 9;
size_t constexpr kMaxCachedTiles = 64;

std::string_view constexpr kApiKeySetting = "PiMapsTomTomApiKey";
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
  settings::TryGet(kApiKeySetting, m_apiKey);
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
  settings::Set(kApiKeySetting, apiKey);
  WakeUp();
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

      if (!m_isPaused && m_currentModelView.second &&
          df::GetZoomLevel(m_currentModelView.first.GetScale()) >= df::kRoadClass0ZoomLevel)
      {
        rects.push_back(m_currentModelView.first.ClipRect());
      }

      bool const positionFresh = m_currentPosition.second && m_currentPosition.first.m_knownPosition &&
                                 now - m_lastPositionUpdate < kPositionRelevance;
      if (positionFresh)
      {
        rects.push_back(mercator::RectByCenterXYAndSizeInMeters(m_currentPosition.first.m_position,
                                                                kPositionSquareSideM / 2.0));
      }
    }

    if (apiKey.empty())
    {
      SetDiagnostics("no TomTom key");
      ChangeState(TrafficState::NoData);
      continue;
    }
    if (rects.empty())
    {
      SetDiagnostics("nothing to update: zoom in on the map or start moving");
      continue;
    }

    UpdateTraffic(apiKey, rects);
  }
}

void TrafficManager::UpdateTraffic(std::string const & apiKey, std::vector<m2::RectD> const & rects)
{
  using tomtom_traffic::FetchResult;
  using tomtom_traffic::TileId;

  std::vector<TileId> tiles;
  for (size_t i = 0; i < rects.size(); ++i)
  {
    // rects[0] is the viewport when present; the position square always comes last.
    size_t const maxTiles = (i + 1 == rects.size() && rects.size() > 1) ? kMaxPositionTiles : kMaxViewportTiles;
    for (auto const & t : tomtom_traffic::TilesForRect(rects[i], tomtom_traffic::kTileZoom, maxTiles))
      if (std::find(tiles.begin(), tiles.end(), t) == tiles.end())
        tiles.push_back(t);
  }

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
      tomtom_traffic::MatchFlowLines(m_dataSource, tomtom_traffic::TileRect(tile), lines, cached.m_coloring);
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

  PushColorings(std::move(merged));

  std::string diag = std::string(lastInfo.m_legacyApi ? "API v4" : "API Orbis");
  if (lastInfo.m_httpCode != 0)
    diag += " HTTP " + std::to_string(lastInfo.m_httpCode);
  diag += " | tiles: " + std::to_string(tilesOk) + " ok, " + std::to_string(tilesEmpty) + " empty, " +
          std::to_string(tilesFailed) + " failed, " + std::to_string(cachedUsed) + " cached | " +
          std::to_string(linesTotal) + " TomTom lines | " + std::to_string(segments) + " road segments coloured";
  if (!error.empty())
    diag += " | error: " + error;
  SetDiagnostics(diag);

  if (networkError && m_tileCache.empty())
    ChangeState(TrafficState::NetworkError);
  else
    ChangeState(m_tileCache.empty() ? TrafficState::NoData : TrafficState::Enabled);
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
