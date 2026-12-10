#pragma once

#include "traffic/traffic_info.hpp"

#include "map/tomtom_traffic.hpp"

#include "drape_frontend/drape_engine_safe_ptr.hpp"

#include "drape/pointers.hpp"

#include "indexer/mwm_set.hpp"

#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"
#include "geometry/screenbase.hpp"

#include "base/thread.hpp"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <functional>
#include <map>
#include <mutex>
#include <optional>
#include <set>
#include <string>
#include <utility>
#include <vector>

class DataSource;

namespace df
{
class DrapeEngine;
}  // namespace df

class TrafficManager final
{
public:
  /**
   * @brief Global state of traffic information.
   */
  enum class TrafficState
  {
    /** Traffic is disabled, no traffic data will be retrieved or considered for routing. */
    Disabled,
    /** Traffic is enabled and working normally (the first request may not have been scheduled yet). */
    Enabled,
    /** At least one request is currently pending. */
    WaitingData,
    /** At least one MWM has stale traffic data. */
    Outdated,
    /** Traffic data for at least one MWM was invalid or not found on the server. */
    NoData,
    /** At least one request failed or timed out. */
    NetworkError,
    /** Traffic data could not be retrieved because the map data is outdated. */
    ExpiredData,
    /** Traffic data could not be retrieved because the app version is outdated. */
    ExpiredApp
  };

  struct MyPosition
  {
    m2::PointD m_position = m2::PointD(0.0, 0.0);
    bool m_knownPosition = false;

    MyPosition() = default;
    MyPosition(m2::PointD const & position) : m_position(position), m_knownPosition(true) {}
  };

  using TrafficStateChangedFn = std::function<void(TrafficState)>;
  using GetMwmsByRectFn = std::function<std::vector<MwmSet::MwmId>(m2::RectD const &)>;

  TrafficManager(DataSource const & dataSource, GetMwmsByRectFn const & getMwmsByRectFn, size_t maxCacheSizeBytes,
                 traffic::TrafficObserver & observer);
  ~TrafficManager();

  void Teardown();

  TrafficState GetState() const;
  void SetStateListener(TrafficStateChangedFn const & onStateChangedFn);

  void SetDrapeEngine(ref_ptr<df::DrapeEngine> engine);
  /**
   * @brief Sets the version of the MWM used locally.
   */
  void SetCurrentDataVersion(int64_t dataVersion);

  void SetEnabled(bool enabled);
  bool IsEnabled() const;

  void UpdateViewport(ScreenBase const & screen);
  void UpdateMyPosition(MyPosition const & myPosition);


  void OnDestroySurface();
  void OnRecoverSurface();
  void OnMwmDeregistered(platform::LocalCountryFile const & countryFile);

  /** PiMaps: re-send colourings shortly after the map style changes (e.g. entering navigation). */
  void OnMapStyleChanged();

  void OnEnterForeground();
  void OnEnterBackground();

  void SetSimplifiedColorScheme(bool simplified);
  bool HasSimplifiedColorScheme() const { return m_hasSimplifiedColorScheme; }

  /** PiMaps (A6): where TomTom reports roadworks, accidents and closures (mercator): slow traffic within 500 m of
   * them is a persistent queue for routing. Any thread. */
  void SetPersistentIncidents(std::vector<m2::PointD> && points);
  /** PiMaps: |fn| gets the number of every batch of TomTom requests (traffic thread). Set it before traffic starts. */
  void SetRequestsCountedFn(std::function<void(int)> && fn);

  /** PiMaps: polyline of the active car route; traffic is downloaded along it. Empty clears it. */
  void SetRoute(std::vector<m2::PointD> && polyline);
  /** PiMaps (A2): a new route in preview: fetch its corridor now (tiles touched by the route and their 8 neighbours,
   * z12, at most 40; routes over 150 km: the first 80 km). |onReady| runs on the gui thread once the corridor
   * is in (or was already fresh); not at all if traffic cannot be fetched (the caller has its own time limit). */
  void RequestCorridor(std::vector<m2::PointD> && polyline, std::function<void()> && onReady);

  /** PiMaps: TomTom API key used for real-time traffic. Empty disables downloads. */
  void SetApiKey(std::string const & apiKey);
  std::string GetApiKey() const;
  /// PiMaps: the key that older versions kept in settings.ini (cloud backup), removed from there. The app now keeps
  /// it in its own non-backed-up storage and passes it with SetApiKey; empty when there was none.
  static std::string TakeLegacyApiKey();
  /// PiMaps: TomTom tile requests made today (local day), for the key screen.
  int GetRequestsToday() const;
  /** PiMaps: one-line, human-readable status of the last traffic update (for the settings screen). */
  std::string GetDiagnostics() const;

  /// PiMaps: download traffic only while a route is active (saves the TomTom quota). Persisted.
  void SetOnlyInNavigation(bool onlyInNavigation);
  bool IsOnlyInNavigation() const;

private:
  struct CachedTile
  {
    std::chrono::steady_clock::time_point m_fetchedAt;
    tomtom_traffic::ColoringByMwm m_coloring;
    /** PiMaps (A6): the tile's TomTom lines and, per coloured segment, the line it came from. */
    std::vector<tomtom_traffic::FlowLine> m_lines;
    tomtom_traffic::LineOfSegment m_lineOf;
  };
  /** PiMaps (A6): long queues (3 km of G0/G1 across tiles) and slow stretches near roadworks / accidents /
   * closures, given to routing (TrafficStash::SetPersistentMap). Traffic thread. */
  void UpdatePersistentQueues();

  void ThreadRoutine();
  /** Downloads/matches what is needed for the current viewport and position, then pushes colorings. */
  void UpdateTraffic(std::string const & apiKey, std::vector<tomtom_traffic::TileId> const & tiles);
  void PushColorings(tomtom_traffic::ColoringByMwm && colorings);
  void WakeUp();
  void SetDiagnostics(std::string const & text);


  void UpdateActiveMwms(m2::RectD const & rect, std::vector<MwmSet::MwmId> & lastMwmsByRect,
                        std::set<MwmSet::MwmId> & activeMwms);

  // This is a group of methods that haven't their own synchronization inside.

  void Clear();
  void ChangeState(TrafficState newState);

  bool IsInvalidState() const;

  void UniteActiveMwms(std::set<MwmSet::MwmId> & activeMwms) const;

  void Pause();
  void Resume();

  template <class F>
  void ForEachActiveMwm(F && f) const
  {
    std::set<MwmSet::MwmId> activeMwms;
    UniteActiveMwms(activeMwms);
    std::for_each(activeMwms.begin(), activeMwms.end(), std::forward<F>(f));
  }

  DataSource const & m_dataSource;
  GetMwmsByRectFn m_getMwmsByRectFn;
  traffic::TrafficObserver & m_observer;

  std::string m_apiKey;
  std::string m_diagnostics;
  bool m_onlyInNavigation = false;
  // TomTom requests sent today (local calendar day), for the diagnostics line.
  int m_requestsToday = 0;
  int m_requestsDay = -1;
  void CountRequests(int n);
  /** PiMaps: told about every TomTom request (the app keeps the daily count across restarts). */
  std::function<void(int)> m_requestsCountedFn;
  std::vector<m2::PointD> m_route;
  /** PiMaps (A6): incident points for persistent queues (guarded by m_mutex). */
  std::vector<m2::PointD> m_persistentIncidents;
  /** Last logged persistent summary (traffic thread). */
  std::pair<int, size_t> m_lastPersistentLog{-1, 0};
  /** PiMaps (A2): waiting for the corridor of a new route (guarded by m_mutex). */
  std::function<void()> m_corridorReadyFn;
  bool m_wakeUp = false;
  std::chrono::steady_clock::time_point m_lastPositionUpdate;
  std::chrono::steady_clock::time_point m_backoffUntil;

  // Accessed only from the traffic thread.
  std::map<tomtom_traffic::TileId, CachedTile> m_tileCache;
  std::set<MwmSet::MwmId> m_pushedMwms;
  /** Last coloring given to routing per mwm: unchanged data must not trigger a route rebuild. */
  std::map<MwmSet::MwmId, traffic::TrafficInfo::Coloring> m_routingColorings;

  df::DrapeEngineSafePtr m_drapeEngine;
  std::atomic<int64_t> m_currentDataVersion;

  // These fields have a flag of their initialization.
  std::pair<MyPosition, bool> m_currentPosition = {MyPosition(), false};
  std::pair<ScreenBase, bool> m_currentModelView = {ScreenBase(), false};

  std::atomic<TrafficState> m_state;
  TrafficStateChangedFn m_onStateChangedFn;

  // PiMaps: the simplified scheme paints 58-83% of free flow yellow, which makes normal city traffic look jammed.
  bool m_hasSimplifiedColorScheme = false;


  bool m_isRunning;
  std::condition_variable m_condition;

  std::vector<MwmSet::MwmId> m_lastDrapeMwmsByRect;
  std::vector<MwmSet::MwmId> m_lastRoutingMwmsByRect;
  std::set<MwmSet::MwmId> m_activeDrapeMwms;
  std::set<MwmSet::MwmId> m_activeRoutingMwms;


  std::atomic<bool> m_isPaused;

  std::mutex m_mutex;
  threads::SimpleThread m_thread;
};

extern std::string DebugPrint(TrafficManager::TrafficState state);
