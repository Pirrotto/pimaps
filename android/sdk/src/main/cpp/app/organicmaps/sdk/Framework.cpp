#include "app/organicmaps/sdk/Framework.hpp"

#include "app/organicmaps/sdk/UserMarkHelper.hpp"
#include "app/organicmaps/sdk/core/jni_helper.hpp"
#include "app/organicmaps/sdk/opengl/androidoglcontextfactory.hpp"
#include "app/organicmaps/sdk/platform/AndroidPlatform.hpp"
#include "app/organicmaps/sdk/routing/JunctionInfo.hpp"
#include "app/organicmaps/sdk/routing/RouteMarkData.hpp"
#include "app/organicmaps/sdk/routing/RouteMarkType.hpp"
#include "app/organicmaps/sdk/routing/RouteRecommendationType.hpp"
#include "app/organicmaps/sdk/routing/RouteStepInfo.hpp"
#include "app/organicmaps/sdk/routing/RoutingInfo.hpp"
#include "app/organicmaps/sdk/routing/TransitRouteInfo.hpp"
#include "app/organicmaps/sdk/util/Distance.hpp"
#include "app/organicmaps/sdk/util/FeatureIdBuilder.hpp"
#include "app/organicmaps/sdk/util/NetworkPolicy.hpp"
#include "app/organicmaps/sdk/vulkan/android_vulkan_context_factory.hpp"

#include "map/bookmark_helpers.hpp"
#include "map/chart_generator.hpp"
#include "map/everywhere_search_params.hpp"
#include "map/user_mark.hpp"

#include "storage/country_info_getter.hpp"
#include "storage/storage_defines.hpp"
#include "storage/storage_helpers.hpp"

#include "drape_frontend/user_event_stream.hpp"
#include "drape_frontend/visual_params.hpp"

#include "drape/pointers.hpp"
#include "drape/support_manager.hpp"
#include "drape/visual_scale.hpp"

#include "coding/files_container.hpp"

#include "geometry/angles.hpp"
#include "geometry/distance_on_sphere.hpp"
#include "geometry/mercator.hpp"
#include "geometry/point_with_altitude.hpp"

#include "indexer/feature_decl.hpp"
#include "indexer/feature_altitude.hpp"
#include "indexer/map_object.hpp"
#include "indexer/validate_and_format_contacts.hpp"

#include "map/pimaps_incidents.hpp"

#include "routing/following_info.hpp"
#include "routing/speed_camera_manager.hpp"
#include "routing/traffic_stash.hpp"

#include "platform/country_file.hpp"
#include "platform/local_country_file.hpp"
#include "platform/local_country_file_utils.hpp"
#include "platform/locale.hpp"
#include "platform/localization.hpp"
#include "platform/location.hpp"
#include "platform/measurement_utils.hpp"
#include "platform/network_policy.hpp"
#include "platform/platform.hpp"
#include "platform/preferred_languages.hpp"
#include "platform/settings.hpp"
#include "platform/utm_mgrs_utils.hpp"

#include "base/assert.hpp"
#include "base/file_name_utils.hpp"
#include "base/logging.hpp"
#include "base/math.hpp"
#include "base/sunrise_sunset.hpp"

#include "ge0/url_generator.hpp"

#include "3party/open-location-code/openlocationcode.h"

#include <memory>
#include <string>
#include <vector>

#include <android/api-level.h>

#include "drape/accessibility_data.hpp"

using namespace std;
using namespace std::placeholders;

unique_ptr<android::Framework> g_framework;

namespace platform
{
NetworkPolicy ToNativeNetworkPolicy(JNIEnv * env, jobject obj)
{
  return NetworkPolicy(network_policy::GetNetworkPolicyStatus(env, obj));
}
}  // namespace platform

using namespace storage;
using platform::CountryFile;
using platform::LocalCountryFile;
using platform::ToNativeNetworkPolicy;

static_assert(sizeof(int) >= 4, "Size of jint in less than 4 bytes.");

::Framework * frm()
{
  return g_framework->NativeFramework();
}

namespace
{
jobject g_placePageActivationListener = nullptr;

android::AndroidVulkanContextFactory * CastFactory(drape_ptr<dp::GraphicsContextFactory> const & f)
{
  return dynamic_cast<android::AndroidVulkanContextFactory *>(f.get());
}
}  // namespace

namespace android
{

enum MultiTouchAction
{
  MULTITOUCH_UP = 0x00000001,
  MULTITOUCH_DOWN = 0x00000002,
  MULTITOUCH_MOVE = 0x00000003,
  MULTITOUCH_CANCEL = 0x00000004
};

Framework::Framework(std::function<void()> && afterMapsLoaded) : m_work({} /* params */, false /* loadMaps */)
{
  m_work.LoadMapsAsync(std::move(afterMapsLoaded));

  m_work.GetTrafficManager().SetStateListener(bind(&Framework::TrafficStateChanged, this, _1));
  m_work.GetTransitManager().SetStateListener(bind(&Framework::TransitSchemeStateChanged, this, _1));
  m_work.GetIsolinesManager().SetStateListener(bind(&Framework::IsolinesSchemeStateChanged, this, _1));
  m_work.GetPowerManager().Subscribe(this);
}

void Framework::OnLocationError(int errorCode)
{
  m_work.OnLocationError(static_cast<location::TLocationError>(errorCode));
}

void Framework::OnLocationUpdated(location::GpsInfo const & info)
{
  m_work.OnLocationUpdate(info);
}

void Framework::OnCompassUpdated(location::CompassInfo const & info, bool forceRedraw)
{
  static double const COMPASS_THRESHOLD = math::DegToRad(1.0);

  /// @todo Do not emit compass bearing too often.
  /// Need to make more experiments in future.
  if (forceRedraw || fabs(ang::GetShortestDistance(m_lastCompass, info.m_bearing)) >= COMPASS_THRESHOLD)
  {
    m_lastCompass = info.m_bearing;
    m_work.OnCompassUpdate(info);
  }
}

void Framework::MyPositionModeChanged(location::EMyPositionMode mode, bool routingActive)
{
  if (m_myPositionModeSignal)
    m_myPositionModeSignal(mode, routingActive);
}

void Framework::TrafficStateChanged(TrafficManager::TrafficState state)
{
  if (m_onTrafficStateChangedFn)
    m_onTrafficStateChangedFn(state);
}

void Framework::TransitSchemeStateChanged(TransitReadManager::TransitSchemeState state)
{
  if (m_onTransitStateChangedFn)
    m_onTransitStateChangedFn(state);
}

void Framework::IsolinesSchemeStateChanged(IsolinesManager::IsolinesState state)
{
  if (m_onIsolinesStateChangedFn)
    m_onIsolinesStateChangedFn(state);
}

bool Framework::DestroySurfaceOnDetach()
{
  if (m_vulkanContextFactory)
    return false;
  return true;
}

bool Framework::CreateDrapeEngine(JNIEnv * env, jobject jSurface, int densityDpi, bool firstLaunch,
                                  bool launchByDeepLink, uint32_t appVersionCode, bool isCustomROM)
{
  // Vulkan is supported only since Android 8.0, because some Android devices with Android 7.x
  // have fatal driver issue, which can lead to process termination and whole OS destabilization.
  int constexpr kMinSdkVersionForVulkan = 26;
  int const sdkVersion = android_get_device_api_level();
  LOG(LINFO, ("Android SDK version in the Drape Engine:", sdkVersion));
  auto const vulkanForbidden =
      sdkVersion < kMinSdkVersionForVulkan || dp::SupportManager::Instance().IsVulkanForbidden();
  if (vulkanForbidden)
    LOG(LWARNING, ("Vulkan API is forbidden on this device."));

  m_vulkanContextFactory.reset();
  m_oglContextFactory.reset();
  ::Framework::DrapeCreationParams p;

  if (m_work.LoadPreferredGraphicsAPI() == dp::ApiVersion::Vulkan && !vulkanForbidden)
  {
    auto vkFactory = make_unique_dp<AndroidVulkanContextFactory>(appVersionCode, sdkVersion, isCustomROM);
    if (!vkFactory->IsVulkanSupported())
    {
      LOG(LWARNING, ("Vulkan API is not supported."));
    }
    else
    {
      vkFactory->SetSurface(env, jSurface);
      if (!vkFactory->IsValid())
      {
        LOG(LWARNING, ("Invalid Vulkan API context."));
      }
      else
      {
        p.m_apiVersion = dp::ApiVersion::Vulkan;
        p.m_surfaceWidth = vkFactory->GetWidth();
        p.m_surfaceHeight = vkFactory->GetHeight();

        m_vulkanContextFactory = std::move(vkFactory);
      }
    }
  }

  if (!m_vulkanContextFactory)
  {
    auto oglFactory = make_unique_dp<AndroidOGLContextFactory>(env, jSurface);
    if (!oglFactory->IsValid())
    {
      LOG(LWARNING, ("Invalid GL context."));
      return false;
    }
    p.m_apiVersion = dp::ApiVersion::OpenGLES3;
    p.m_surfaceWidth = oglFactory->GetWidth();
    p.m_surfaceHeight = oglFactory->GetHeight();

    m_oglContextFactory = make_unique_dp<dp::ThreadSafeFactory>(oglFactory.release());
  }

  p.m_visualScale = static_cast<float>(dp::VisualScale(densityDpi));
  // Drape doesn't care about Editor vs Api mode differences.
  p.m_isChoosePositionMode = m_isChoosePositionMode != ChoosePositionMode::None;
  p.m_hints.m_isFirstLaunch = firstLaunch;
  p.m_hints.m_isLaunchByDeepLink = launchByDeepLink;
  ASSERT(!m_guiPositions.empty(), ("GUI elements must be set-up before engine is created"));
  p.m_widgetsInitInfo = m_guiPositions;

  m_work.SetMyPositionModeListener(bind(&Framework::MyPositionModeChanged, this, _1, _2));

  if (m_vulkanContextFactory)
    m_work.CreateDrapeEngine(make_ref(m_vulkanContextFactory), std::move(p));
  else
    m_work.CreateDrapeEngine(make_ref(m_oglContextFactory), std::move(p));
  m_work.EnterForeground();

  return true;
}

bool Framework::IsDrapeEngineCreated() const
{
  return m_work.IsDrapeEngineCreated();
}

void Framework::UpdateDpi(int dpi)
{
  ASSERT_GREATER(dpi, 0, ());
  m_work.UpdateVisualScale(dp::VisualScale(dpi));
}

void Framework::Resize(JNIEnv * env, jobject jSurface, int w, int h)
{
  if (m_vulkanContextFactory)
  {
    auto vulkanContextFactory = CastFactory(m_vulkanContextFactory);
    if (vulkanContextFactory->GetWidth() != w || vulkanContextFactory->GetHeight() != h)
    {
      m_vulkanContextFactory->SetPresentAvailable(false);
      m_work.SetRenderingDisabled(false /* destroySurface */);

      vulkanContextFactory->ChangeSurface(env, jSurface, w, h);

      vulkanContextFactory->SetPresentAvailable(true);
      m_work.SetRenderingEnabled();
    }
  }
  else
  {
    m_oglContextFactory->CastFactory<AndroidOGLContextFactory>()->UpdateSurfaceSize(w, h);
  }
  m_work.OnSize(w, h);
}

void Framework::DetachSurface(bool destroySurface)
{
  LOG(LINFO, ("Detach surface started. destroySurface =", destroySurface));
  if (m_vulkanContextFactory)
  {
    m_vulkanContextFactory->SetPresentAvailable(false);
  }
  else
  {
    ASSERT(m_oglContextFactory != nullptr, ());
    m_oglContextFactory->SetPresentAvailable(false);
  }

  if (destroySurface)
  {
    LOG(LINFO, ("Destroy surface."));
    m_isSurfaceDestroyed = true;
    m_work.OnDestroySurface();
  }

  if (m_vulkanContextFactory)
  {
    // With Vulkan we don't need to recreate all graphics resources,
    // we have to destroy only resources bound with surface (swapchains,
    // image views, framebuffers and command buffers). All these resources will be
    // destroyed in ResetSurface().
    m_work.SetRenderingDisabled(false /* destroySurface */);

    // Allow pipeline dump only on enter background.
    CastFactory(m_vulkanContextFactory)->ResetSurface(destroySurface /* allowPipelineDump */);
  }
  else
  {
    m_work.SetRenderingDisabled(destroySurface);
    auto factory = m_oglContextFactory->CastFactory<AndroidOGLContextFactory>();
    factory->ResetSurface();
  }
  LOG(LINFO, ("Detach surface finished."));
}

bool Framework::AttachSurface(JNIEnv * env, jobject jSurface)
{
  LOG(LINFO, ("Attach surface started."));

  int w = 0, h = 0;
  if (m_vulkanContextFactory)
  {
    auto factory = CastFactory(m_vulkanContextFactory);
    factory->SetSurface(env, jSurface);
    if (!factory->IsValid())
    {
      LOG(LWARNING, ("Invalid Vulkan API context."));
      return false;
    }
    w = factory->GetWidth();
    h = factory->GetHeight();
  }
  else
  {
    ASSERT(m_oglContextFactory != nullptr, ());
    auto factory = m_oglContextFactory->CastFactory<AndroidOGLContextFactory>();
    factory->SetSurface(env, jSurface);
    if (!factory->IsValid())
    {
      LOG(LWARNING, ("Invalid GL context."));
      return false;
    }
    w = factory->GetWidth();
    h = factory->GetHeight();
  }

  ASSERT(!m_guiPositions.empty(), ("GUI elements must be set-up before engine is created"));

  if (m_vulkanContextFactory)
  {
    m_vulkanContextFactory->SetPresentAvailable(true);
    m_work.SetRenderingEnabled();
  }
  else
  {
    m_oglContextFactory->SetPresentAvailable(true);
    m_work.SetRenderingEnabled(make_ref(m_oglContextFactory));
  }

  if (m_isSurfaceDestroyed)
  {
    LOG(LINFO, ("Recover surface, viewport size:", w, h));
    bool const recreateContextDependentResources = (m_vulkanContextFactory == nullptr);
    m_work.OnRecoverSurface(w, h, recreateContextDependentResources);
    m_isSurfaceDestroyed = false;
  }

  LOG(LINFO, ("Attach surface finished."));

  return true;
}

void Framework::PauseSurfaceRendering()
{
  if (m_vulkanContextFactory)
    m_vulkanContextFactory->SetPresentAvailable(false);
  if (m_oglContextFactory)
    m_oglContextFactory->SetPresentAvailable(false);

  LOG(LINFO, ("Pause surface rendering."));
}

void Framework::ResumeSurfaceRendering()
{
  if (m_vulkanContextFactory)
  {
    if (CastFactory(m_vulkanContextFactory)->IsValid())
      m_vulkanContextFactory->SetPresentAvailable(true);
  }
  if (m_oglContextFactory)
  {
    AndroidOGLContextFactory * factory = m_oglContextFactory->CastFactory<AndroidOGLContextFactory>();
    if (factory->IsValid())
      factory->SetPresentAvailable(true);
  }
  LOG(LINFO, ("Resume surface rendering."));
}

void Framework::SwitchToMapAppearance(MapAppearance mapAppearance)
{
  m_work.SwitchToMapAppearance(mapAppearance);
}

MapAppearance Framework::CurrentMapAppearance()
{
  return m_work.CurrentMapAppearance();
}

void Framework::SwitchToMapMode(MapMode mapMode)
{
  m_work.SwitchToMapMode(mapMode);
}

MapMode Framework::CurrentMapMode()
{
  return m_work.CurrentMapMode();
}

void Framework::SwitchToUsingVehicleStyle(bool enabled)
{
  m_work.SwitchToUsingVehicleStyle(enabled);
}

bool Framework::IsUsingVehicleStyle()
{
  return m_work.IsUsingVehicleStyle();
}

void Framework::Save3dMode(bool allow3d, bool allow3dBuildings)
{
  m_work.Save3dMode(allow3d, allow3dBuildings);
}

void Framework::Set3dMode(bool allow3d, bool allow3dBuildings)
{
  m_work.Allow3dMode(allow3d, allow3dBuildings);
}

void Framework::Get3dMode(bool & allow3d, bool & allow3dBuildings)
{
  m_work.Load3dMode(allow3d, allow3dBuildings);
}

void Framework::SetMapLanguageCode(std::string const & languageCode)
{
  m_work.SetCustomMapLanguageCode(languageCode);
}

std::string Framework::GetMapLanguageCode()
{
  return m_work.GetCustomMapLanguageCode().value_or("auto");
}

void Framework::SetChoosePositionMode(ChoosePositionMode mode, bool isBusiness, m2::PointD const * optionalPosition)
{
  m_isChoosePositionMode = mode;
  m_work.BlockTapEvents(mode != ChoosePositionMode::None);
  m_work.EnableChoosePositionMode(mode != ChoosePositionMode::None, isBusiness, optionalPosition);
}

ChoosePositionMode Framework::GetChoosePositionMode()
{
  return m_isChoosePositionMode;
}

Storage & Framework::GetStorage()
{
  return m_work.GetStorage();
}

DataSource const & Framework::GetDataSource()
{
  return m_work.GetDataSource();
}

void Framework::ShowNode(CountryId const & idx, bool zoomToDownloadButton)
{
  if (zoomToDownloadButton)
  {
    m2::RectD const rect = CalcLimitRect(idx, m_work.GetStorage(), m_work.GetCountryInfoGetter());
    m_work.SetViewportCenter(rect.Center(), 10);
  }
  else
  {
    m_work.ShowNode(idx);
  }
}

void Framework::Scale(double factor, m2::PointD const & pxPoint, bool isAnim)
{
  m_work.Scale(factor, pxPoint, isAnim);
}

void Framework::Scroll(double distanceX, double distanceY)
{
  m_work.Scroll(distanceX, distanceY);
}

void Framework::Touch(int action, Finger const & f1, Finger const & f2, uint8_t maskedPointer)
{
  MultiTouchAction eventType = static_cast<MultiTouchAction>(action);
  df::TouchEvent event;

  switch (eventType)
  {
  case MULTITOUCH_DOWN: event.SetTouchType(df::TouchEvent::TOUCH_DOWN); break;
  case MULTITOUCH_MOVE: event.SetTouchType(df::TouchEvent::TOUCH_MOVE); break;
  case MULTITOUCH_UP: event.SetTouchType(df::TouchEvent::TOUCH_UP); break;
  case MULTITOUCH_CANCEL: event.SetTouchType(df::TouchEvent::TOUCH_CANCEL); break;
  default: return;
  }

  df::Touch touch;
  touch.m_location = m2::PointD(f1.m_x, f1.m_y);
  touch.m_id = f1.m_id;
  event.SetFirstTouch(touch);

  touch.m_location = m2::PointD(f2.m_x, f2.m_y);
  touch.m_id = f2.m_id;
  event.SetSecondTouch(touch);

  event.SetFirstMaskedPointer(maskedPointer);
  m_work.TouchEvent(event);
}

m2::PointD Framework::GetViewportCenter() const
{
  return m_work.GetViewportCenter();
}

void Framework::AddString(string const & name, string const & value)
{
  m_work.AddString(name, value);
}

void Framework::Scale(::Framework::EScaleMode mode)
{
  m_work.Scale(mode, true);
}

void Framework::Scale(m2::PointD const & centerPt, int targetZoom, bool animate)
{
  ref_ptr<df::DrapeEngine> engine = m_work.GetDrapeEngine();
  if (engine)
    engine->SetModelViewCenter(centerPt, targetZoom, animate, false);
}

dp::TAccessibilityStableID Framework::GetAccessibilityNodeAtPoint(m2::PointD const & point)
{
  ref_ptr<df::DrapeEngine> engine = m_work.GetDrapeEngine();
  if (engine)
  {
    auto presenter = engine->GetAccessibilityPresenter();
    if (presenter)
      return (*presenter)->GetNodeAtPoint(point);
  }
  return 0;
}

// Not reentrant-safe; return value is only valid until the next call of this method.
dp::TAccessibilityStableIDContainer & Framework::GetAllAccessibilityNodes()
{
  m_allAccessibilityNodes.clear();

  ref_ptr<df::DrapeEngine> engine = m_work.GetDrapeEngine();
  if (engine)
  {
    auto presenter = engine->GetAccessibilityPresenter();
    if (presenter)
      (*presenter)->GetAllNodes(m_allAccessibilityNodes);
  }
  return m_allAccessibilityNodes;
}

// Not async-safe; return value is only valid until control of the thread is yielded.
// Make a copy if you want to store it.
std::optional<ref_ptr<dp::AccessibilityNodeContext>> Framework::GetAccessibilityNodeContext(
    dp::TAccessibilityStableID id)
{
  ref_ptr<df::DrapeEngine> engine = m_work.GetDrapeEngine();
  if (engine)
  {
    auto presenter = engine->GetAccessibilityPresenter();
    if (presenter)
    {
      auto overlay = (*presenter)->GetNode(id);
      if (overlay)
        return overlay;
    }
  }
  return {};
}

bool Framework::SetAccessibilityUpdateCallback(std::optional<dp::AccessibilityPresenter::TUpdateCallback> const & cb)
{
  ref_ptr<df::DrapeEngine> engine = m_work.GetDrapeEngine();
  if (engine)
  {
    auto presenter = engine->GetAccessibilityPresenter();

    if (static_cast<bool>(presenter) != static_cast<bool>(cb))
    {
      std::optional<drape_ptr<dp::AccessibilityPresenter>> new_presenter;
      if (cb)
        new_presenter = make_unique_dp<dp::AccessibilityPresenter>();
      else
        new_presenter = {};
      engine->SetAccessibilityPresenter(std::move(new_presenter));
      presenter = engine->GetAccessibilityPresenter();
    }

    if (presenter)
    {
      (*presenter)->SetUpdateCallback(cb);
      return true;
    }
  }
  return !cb;
}

void Framework::SetAccessibilityFreezeFrame(bool freeze)
{
  // we could just freeze the accessibility presenter, but better to freeze the whole drape engine so that the screen aligns
  // (e.g. for low vision users who still use sight during touch exploration)
  if (freeze)
    m_work.SetRenderingDisabled(false /* destroySurface */);
  else
    m_work.SetRenderingEnabled();
}

::Framework * Framework::NativeFramework()
{
  return &m_work;
}

bool Framework::Search(search::EverywhereSearchParams const & params)
{
  m_searchQuery = params.m_query;
  return m_work.GetSearchAPI().SearchEverywhere(params);
}

void Framework::AddLocalMaps()
{
  m_work.RegisterAllMaps();
}

void Framework::RemoveLocalMaps()
{
  m_work.DeregisterAllMaps();
}

void Framework::ReloadWorldMaps()
{
  /// @todo Can invent more optimal routine to remove/add World files only.
  RemoveLocalMaps();
  AddLocalMaps();
}

void Framework::ReplaceBookmark(kml::MarkId markId, kml::BookmarkData & bm)
{
  m_work.GetBookmarkManager().GetEditSession().UpdateBookmark(markId, bm);
}

void Framework::ReplaceTrack(kml::TrackId trackId, kml::TrackData & trackData)
{
  m_work.GetBookmarkManager().GetEditSession().UpdateTrack(trackId, trackData);
}

void Framework::ChangeTrackColor(kml::TrackId trackId, dp::Color color)
{
  m_work.GetBookmarkManager().GetEditSession().ChangeTrackColor(trackId, color);
}

void Framework::MoveBookmark(kml::MarkId markId, kml::MarkGroupId curCat, kml::MarkGroupId newCat)
{
  m_work.GetBookmarkManager().GetEditSession().MoveBookmark(markId, curCat, newCat);
}

void Framework::MoveTrack(kml::TrackId trackId, kml::MarkGroupId curCat, kml::MarkGroupId newCat)
{
  m_work.GetBookmarkManager().GetEditSession().MoveTrack(trackId, curCat, newCat);
}

void Framework::ExecuteMapApiRequest()
{
  return m_work.ExecuteMapApiRequest();
}

void Framework::DeactivatePopup()
{
  m_work.DeactivateMapSelection();
}

void Framework::DeactivateMapSelectionCircle(bool restoreViewport)
{
  m_work.DeactivateMapSelectionCircle(restoreViewport);
}

/*
string Framework::GetOutdatedCountriesString()
{
  vector<Country const *> countries;
  class Storage const & storage = GetStorage();
  storage.GetOutdatedCountries(countries);

  string res;
  NodeAttrs attrs;

  for (size_t i = 0; i < countries.size(); ++i)
  {
    storage.GetNodeAttrs(countries[i]->Name(), attrs);

    if (i > 0)
      res += ", ";

    res += attrs.m_nodeLocalName;
  }

  return res;
}
*/

void Framework::SetTrafficStateListener(TrafficManager::TrafficStateChangedFn const & fn)
{
  m_onTrafficStateChangedFn = fn;
}

void Framework::SetTransitSchemeListener(TransitReadManager::TransitStateChangedFn const & function)
{
  m_onTransitStateChangedFn = function;
}

void Framework::SetIsolinesListener(IsolinesManager::IsolinesStateChangedFn const & function)
{
  m_onIsolinesStateChangedFn = function;
}

bool Framework::IsTrafficEnabled()
{
  return NativeFramework()->DrivingMapModeHasTraffic();
}

void Framework::EnableTraffic()
{
  NativeFramework()->DrivingMapModeSetTraffic(true);
}

void Framework::DisableTraffic()
{
  NativeFramework()->DrivingMapModeSetTraffic(false);
}

void Framework::SetMyPositionModeListener(location::TMyPositionModeChanged const & fn)
{
  m_myPositionModeSignal = fn;
}

location::EMyPositionMode Framework::GetMyPositionMode() const
{
  // No need in assertion here, return location::PendingPosition if no engine created.
  // ASSERT(IsDrapeEngineCreated(), ());

  return m_work.GetMyPositionMode();
}

void Framework::SwitchMyPositionNextMode()
{
  ASSERT(IsDrapeEngineCreated(), ());
  m_work.SwitchMyPositionNextMode();
}

void Framework::StartPendingPositionMode()
{
  ASSERT(IsDrapeEngineCreated(), ());
  m_work.StartPendingPositionMode();
}

void Framework::SetupWidget(gui::EWidget widget, float x, float y, dp::Anchor anchor)
{
  m_guiPositions[widget] = gui::Position(m2::PointF(x, y), anchor);
}

void Framework::UpdateMyPositionRoutingOffset(int offsetY)
{
  NativeFramework()->UpdateMyPositionRoutingOffset(false, offsetY);
}

void Framework::SetCarNavigationView (bool enabled)
{
  NativeFramework()->SetCarNavigationView(enabled);
}

void Framework::ApplyWidgets()
{
  gui::TWidgetsLayoutInfo layout;
  for (auto const & widget : m_guiPositions)
    layout[widget.first] = widget.second.m_pixelPivot;

  m_work.SetWidgetLayout(std::move(layout));
}

void Framework::CleanWidgets()
{
  m_guiPositions.clear();
}

void Framework::SetupMeasurementSystem()
{
  m_work.SetupMeasurementSystem();
}

place_page::Info & Framework::GetPlacePageInfo()
{
  return m_work.GetCurrentPlacePageInfo();
}

osm::MapObject Framework::GetMapObjectByID(FeatureID const & featureId) const
{
  return m_work.GetMapObjectByID(featureId);
}

bool Framework::IsAutoRetryDownloadFailed()
{
  return m_work.GetDownloadingPolicy().IsAutoRetryDownloadFailed();
}

bool Framework::IsDownloadOn3gEnabled()
{
  return m_work.GetDownloadingPolicy().IsCellularDownloadEnabled();
}

void Framework::EnableDownloadOn3g()
{
  m_work.GetDownloadingPolicy().EnableCellularDownload(true);
}

/*
int Framework::ToDoAfterUpdate() const
{
  return (int) m_work.ToDoAfterUpdate();
}
*/

void Framework::OnPowerFacilityChanged(power_management::Facility const facility, bool enabled)
{
  // Dummy
  // TODO: provide information for UI Properties.
}

void Framework::OnPowerSchemeChanged(power_management::Scheme const actualScheme)
{
  // Dummy
  // TODO: provide information for UI Properties.
}

FeatureID Framework::BuildFeatureId(JNIEnv * env, jobject featureId)
{
  static FeatureIdBuilder const builder(env);

  return builder.Build(env, featureId);
}
}  // namespace android

//============ GLUE CODE for app.organicmaps.Framework class =============//
/*            ____
 *          _ |||| _
 *          \\    //
 *           \\  //
 *            \\//
 *             \/
 */

extern "C"
{
void CallRoutingListener(shared_ptr<jobject> listener, int errorCode, storage::CountriesSet const & absentMaps)
{
  JNIEnv * env = jni::GetEnv();
  jmethodID const method = jni::GetMethodID(env, *listener, "onRoutingEvent", "(I[Ljava/lang/String;)V");
  ASSERT(method, ());

  env->CallVoidMethod(*listener, method, errorCode,
                      jni::TScopedLocalObjectArrayRef(env, jni::ToJavaStringArray(env, absentMaps)).get());
}

void CallTurnPreviewChangedListener(shared_ptr<jobject> listener, bool isPreviewing, uint32_t segmentIndex)
{
  JNIEnv * env = jni::GetEnv();
  jmethodID const methodId = jni::GetMethodID(env, *listener, "onTurnPreviewChanged", "(ZI)V");
  env->CallVoidMethod(*listener, methodId, static_cast<jboolean>(isPreviewing), static_cast<jint>(segmentIndex));
}

void CallRouteProgressListener(shared_ptr<jobject> listener, float progress)
{
  JNIEnv * env = jni::GetEnv();
  jmethodID const methodId = jni::GetMethodID(env, *listener, "onRouteBuildingProgress", "(F)V");
  env->CallVoidMethod(*listener, methodId, progress);
}

void CallRouteRecommendationListener(shared_ptr<jobject> listener, RoutingManager::Recommendation recommendation)
{
  JNIEnv * env = jni::GetEnv();
  jmethodID const methodId =
      jni::GetMethodID(env, *listener, "onRecommend", "(Lapp/organicmaps/sdk/routing/RouteRecommendationType;)V");
  env->CallVoidMethod(*listener, methodId, GetRouteRecommendationType(env, recommendation));
}

void CallSetRoutingLoadPointsListener(shared_ptr<jobject> listener, bool success)
{
  JNIEnv * env = jni::GetEnv();
  jmethodID const methodId = jni::GetMethodID(env, *listener, "onRoutePointsLoaded", "(Z)V");
  env->CallVoidMethod(*listener, methodId, static_cast<jboolean>(success));
}

RoutingManager::LoadRouteHandler g_loadRouteHandler;

/// @name JNI EXPORTS
JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetAddress(JNIEnv * env, jclass clazz, jdouble lat,
                                                                              jdouble lon)
{
  auto const info = frm()->GetAddressAtPoint(mercator::FromLatLon(lat, lon));
  return jni::ToJavaString(env, info.FormatAddress());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeClearApiPoints(JNIEnv * env, jclass clazz)
{
  frm()->GetBookmarkManager().GetEditSession().ClearGroup(UserMark::Type::API);
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_Framework_nativeParseAndSetApiUrl(JNIEnv * env, jclass clazz,
                                                                                  jstring url)
{
  return static_cast<jint>(frm()->ParseAndSetApiURL(jni::ToNativeString(env, url)));
}

JNIEXPORT jobject JNICALL Java_app_organicmaps_sdk_Framework_nativeGetParsedRoutingData(JNIEnv * env, jclass clazz)
{
  using namespace url_scheme;
  static jclass const pointClazz = jni::GetGlobalClassRef(env, "app/organicmaps/sdk/api/RoutePoint");
  // Java signature : RoutePoint(double lat, double lon, String name)
  static jmethodID const pointConstructor = jni::GetConstructorID(env, pointClazz, "(DDLjava/lang/String;)V");

  static jclass const routeDataClazz = jni::GetGlobalClassRef(env, "app/organicmaps/sdk/api/ParsedRoutingData");
  // Java signature : ParsedRoutingData(RoutePoint[] points, int routerType) {
  static jmethodID const routeDataConstructor =
      jni::GetConstructorID(env, routeDataClazz, "([Lapp/organicmaps/sdk/api/RoutePoint;I)V");

  auto const & routingData = frm()->GetParsedRoutingData();
  jobjectArray points =
      jni::ToJavaArray(env, pointClazz, routingData.m_points, [](JNIEnv * env, RoutePoint const & point)
  {
    jni::TScopedLocalRef const name(env, jni::ToJavaString(env, point.m_name));
    return env->NewObject(pointClazz, pointConstructor, mercator::YToLat(point.m_org.y),
                          mercator::XToLon(point.m_org.x), name.get());
  });

  return env->NewObject(routeDataClazz, routeDataConstructor, points, routingData.m_type);
}

JNIEXPORT jobject JNICALL Java_app_organicmaps_sdk_Framework_nativeGetParsedSearchRequest(JNIEnv * env, jclass clazz)
{
  using namespace url_scheme;
  static jclass const cl = jni::GetGlobalClassRef(env, "app/organicmaps/sdk/api/ParsedSearchRequest");
  // Java signature : ParsedSearchRequest(String query, String locale, double lat, double lon, boolean isSearchOnMap)
  static jmethodID const ctor = jni::GetConstructorID(env, cl, "(Ljava/lang/String;Ljava/lang/String;DDZ)V");
  auto const & r = frm()->GetParsedSearchRequest();
  ms::LatLon const center = frm()->GetParsedCenterLatLon();
  return env->NewObject(cl, ctor, jni::ToJavaString(env, r.m_query), jni::ToJavaString(env, r.m_locale), center.m_lat,
                        center.m_lon, r.m_isSearchOnMap);
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetParsedAppName(JNIEnv * env, jclass)
{
  std::string const & appName = frm()->GetParsedAppName();
  return (appName.empty()) ? nullptr : jni::ToJavaString(env, appName);
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetParsedOAuth2Code(JNIEnv * env, jclass)
{
  std::string const & code = frm()->GetParsedOAuth2Code();
  return jni::ToJavaString(env, code);
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetParsedBackUrl(JNIEnv * env, jclass)
{
  std::string const & backUrl = frm()->GetParsedBackUrl();
  return (backUrl.empty()) ? nullptr : jni::ToJavaString(env, backUrl);
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetParsedCenterLatLon(JNIEnv * env, jclass)
{
  ms::LatLon const center = frm()->GetParsedCenterLatLon();
  if (!center.IsValid())
    return nullptr;

  double latlon[] = {center.m_lat, center.m_lon};
  jdoubleArray jLatLon = env->NewDoubleArray(2);
  env->SetDoubleArrayRegion(jLatLon, 0, 2, latlon);

  return jLatLon;
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativePlacePageActivationListener(JNIEnv * env, jclass,
                                                                                            jobject jListener)
{
  LOG(LINFO, ("Set global map object listener"));
  g_placePageActivationListener = env->NewGlobalRef(jListener);
  // void onPlacePageActivated(MapObject object);
  jmethodID const activatedId = jni::GetMethodID(env, g_placePageActivationListener, "onPlacePageActivated",
                                                 "(Lapp/organicmaps/sdk/widget/placepage/PlacePageData;)V");
  // void onPlacePageDeactivated();
  jmethodID const deactivateId = jni::GetMethodID(env, g_placePageActivationListener, "onPlacePageDeactivated", "()V");
  // void onPlacePageDeactivated();
  jmethodID const switchFullscreenId =
      jni::GetMethodID(env, g_placePageActivationListener, "onSwitchFullScreenMode", "()V");
  auto const fillPlacePage = [activatedId]()
  {
    JNIEnv * env = jni::GetEnv();
    auto const & info = frm()->GetCurrentPlacePageInfo();
    jni::TScopedLocalRef placePageDataRef(env, nullptr);
    placePageDataRef.reset(usermark_helper::CreateMapObject(env, info));
    env->CallVoidMethod(g_placePageActivationListener, activatedId, placePageDataRef.get());
  };
  auto const closePlacePage = [deactivateId]()
  {
    JNIEnv * env = jni::GetEnv();
    env->CallVoidMethod(g_placePageActivationListener, deactivateId);
  };
  auto const switchFullscreen = [switchFullscreenId]()
  {
    JNIEnv * env = jni::GetEnv();
    env->CallVoidMethod(g_placePageActivationListener, switchFullscreenId);
  };

  frm()->SetPlacePageListeners(fillPlacePage, closePlacePage, fillPlacePage, switchFullscreen);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeRemovePlacePageActivationListener(JNIEnv * env, jclass,
                                                                                                  jobject jListener)
{
  if (g_placePageActivationListener == nullptr)
    return;

  if (!env->IsSameObject(g_placePageActivationListener, jListener))
    return;

  frm()->SetPlacePageListeners({} /* onOpen */, {} /* onClose */, {} /* onUpdate */, {} /* onSwitchFullScreen */);
  LOG(LINFO, ("Remove global map object listener"));
  env->DeleteGlobalRef(g_placePageActivationListener);
  g_placePageActivationListener = nullptr;
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetGe0Url(JNIEnv * env, jclass, jdouble lat,
                                                                             jdouble lon, jdouble zoomLevel,
                                                                             jstring name)
{
  ::Framework * fr = frm();
  double const scale = (zoomLevel > 0 ? zoomLevel : fr->GetDrawScale());
  string const url = fr->CodeGe0url(lat, lon, scale, jni::ToNativeString(env, name));
  return jni::ToJavaString(env, url);
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetGeoUri(JNIEnv * env, jclass, jdouble lat,
                                                                             jdouble lon, jdouble zoomLevel,
                                                                             jstring name)
{
  ::Framework * fr = frm();
  double const scale = (zoomLevel > 0 ? zoomLevel : fr->GetDrawScale());
  string const url = ge0::GenerateGeoUri(lat, lon, scale, jni::ToNativeString(env, name));
  return jni::ToJavaString(env, url);
}

JNIEXPORT jobject JNICALL Java_app_organicmaps_sdk_Framework_nativeGetDistanceAndAzimuth(JNIEnv * env, jclass,
                                                                                         jdouble merX, jdouble merY,
                                                                                         jdouble cLat, jdouble cLon,
                                                                                         jdouble north)
{
  platform::Distance distance;
  double azimut = -1.0;
  frm()->GetDistanceAndAzimut(m2::PointD(merX, merY), cLat, cLon, north, distance, azimut);

  static jclass const daClazz = jni::GetGlobalClassRef(env, "app/organicmaps/sdk/bookmarks/data/DistanceAndAzimut");
  // Java signature : DistanceAndAzimut(Distance distance, double azimuth)
  static jmethodID const methodID = jni::GetConstructorID(env, daClazz, "(Lapp/organicmaps/sdk/util/Distance;D)V");

  return env->NewObject(daClazz, methodID, ToJavaDistance(env, distance), static_cast<jdouble>(azimut));
}

JNIEXPORT jobject JNICALL Java_app_organicmaps_sdk_Framework_nativeGetDistanceAndAzimuthFromLatLon(
    JNIEnv * env, jclass clazz, jdouble lat, jdouble lon, jdouble cLat, jdouble cLon, jdouble north)
{
  double const merY = mercator::LatToY(lat);
  double const merX = mercator::LonToX(lon);
  return Java_app_organicmaps_sdk_Framework_nativeGetDistanceAndAzimuth(env, clazz, merX, merY, cLat, cLon, north);
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeFormatLatLon(JNIEnv * env, jclass, jdouble lat,
                                                                                jdouble lon, int coordsFormat)
{
  switch (static_cast<android::CoordinatesFormat>(coordsFormat))
  {
  default:
  case android::CoordinatesFormat::LatLonDMS:  // DMS, comma separated
    return jni::ToJavaString(env, measurement_utils::FormatLatLonAsDMS(lat, lon, true /*withComma*/, 2));
  case android::CoordinatesFormat::LatLonDecimal:  // Decimal, comma separated
    return jni::ToJavaString(env, measurement_utils::FormatLatLon(lat, lon, true /* withComma */, 6));
  case android::CoordinatesFormat::OLCFull:  // Open location code, long format
    return jni::ToJavaString(env, openlocationcode::Encode({lat, lon}));
  case android::CoordinatesFormat::OSMLink:  // Link to osm.org
    return jni::ToJavaString(env, measurement_utils::FormatOsmLink(lat, lon, 14));
  case android::CoordinatesFormat::UTM:  // Universal Transverse Mercator
  {
    string utmFormat = utm_mgrs_utils::FormatUTM(lat, lon);
    if (!utmFormat.empty())
      return jni::ToJavaString(env, utmFormat);
    else
      return nullptr;
  }
  case android::CoordinatesFormat::MGRS:  // Military Grid Reference System
  {
    string mgrsFormat = utm_mgrs_utils::FormatMGRS(lat, lon, 5);
    if (!mgrsFormat.empty())
      return jni::ToJavaString(env, mgrsFormat);
    else
      return nullptr;
  }
  }
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeFormatAltitude(JNIEnv * env, jclass, jdouble alt)
{
  return jni::ToJavaString(env, platform::Distance::FormatAltitude(alt));
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeFormatSpeed(JNIEnv * env, jclass, jdouble speed)
{
  auto const units = measurement_utils::GetMeasurementUnits();
  return jni::ToJavaString(
      env, measurement_utils::FormatSpeedNumeric(speed, units) + " " + platform::GetLocalizedSpeedUnits(units));
}

/*
JNIEXPORT jobject JNICALL
Java_app_organicmaps_sdk_Framework_nativeGetOutdatedCountriesString(JNIEnv * env, jclass)
{
  return jni::ToJavaString(env, g_framework->GetOutdatedCountriesString());
}

JNIEXPORT jobjectArray JNICALL
Java_app_organicmaps_sdk_Framework_nativeGetOutdatedCountries(JNIEnv * env, jclass)
{
  vector<Country const *> countries;
  Storage const & storage = g_framework->GetStorage();
  storage.GetOutdatedCountries(countries);

  vector<string> ids;
  for (auto country : countries)
    ids.push_back(country->Name());

  return jni::ToJavaStringArray(env, ids);
}

JNIEXPORT jint JNICALL
Java_app_organicmaps_sdk_Framework_nativeToDoAfterUpdate(JNIEnv * env, jclass)
{
  return g_framework->ToDoAfterUpdate();
}

JNIEXPORT jboolean JNICALL
Java_app_organicmaps_sdk_Framework_nativeIsDataVersionChanged(JNIEnv * env, jclass)
{
  return frm()->IsDataVersionUpdated() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_app_organicmaps_sdk_Framework_nativeUpdateSavedDataVersion(JNIEnv * env, jclass)
{
  frm()->UpdateSavedDataVersion();
}
*/

JNIEXPORT jlong JNICALL Java_app_organicmaps_sdk_Framework_nativeGetDataVersion(JNIEnv * env, jclass)
{
  return frm()->GetCurrentDataVersion();
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_Framework_nativeGetDrawScale(JNIEnv * env, jclass)
{
  return static_cast<jint>(frm()->GetDrawScale());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativePokeSearchInViewport(JNIEnv * env, jclass)
{
  frm()->GetSearchAPI().PokeSearchInViewport();
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetScreenRectCenter(JNIEnv * env, jclass)
{
  m2::PointD const center = frm()->GetViewportCenter();

  double latlon[] = {mercator::YToLat(center.y), mercator::XToLon(center.x)};
  jdoubleArray jLatLon = env->NewDoubleArray(2);
  env->SetDoubleArrayRegion(jLatLon, 0, 2, latlon);

  return jLatLon;
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeRestoreDownloadQueue(JNIEnv * env, jclass)
{
  frm()->GetStorage().RestoreDownloadQueue();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeShowTrackRect(JNIEnv * env, jclass, jlong track)
{
  frm()->ShowTrack(static_cast<kml::TrackId>(track));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSaveRoute(JNIEnv *, jclass)
{
  frm()->SaveRoute();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetAutoReroute(JNIEnv * env, jclass,
                                                                               jboolean autoReroute)
{
  frm()->GetRoutingManager().SetAutoReroute(static_cast<bool>(autoReroute));
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeAutoReroute(JNIEnv * env, jclass)
{
  return static_cast<jboolean>(frm()->GetRoutingManager().AutoReroute());
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetBookmarkDir(JNIEnv * env, jclass)
{
  return jni::ToJavaString(env, GetPlatform().SettingsDir().c_str());
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetWritableDir(JNIEnv * env, jclass)
{
  return jni::ToJavaString(env, GetPlatform().WritableDir().c_str());
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetSettingsDir(JNIEnv * env, jclass)
{
  return jni::ToJavaString(env, GetPlatform().SettingsDir().c_str());
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetDataFileExt(JNIEnv * env, jclass)
{
  return jni::ToJavaString(env, DATA_FILE_EXTENSION);
}

JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetMovableFilesExts(JNIEnv * env, jclass)
{
  vector<string> exts = {DATA_FILE_EXTENSION, FONT_FILE_EXTENSION};
  platform::CountryIndexes::GetIndexesExts(exts);
  return jni::ToJavaStringArray(env, exts);
}

JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetBookmarksFilesExts(JNIEnv * env, jclass)
{
  static std::array<std::string, 4> const kBookmarkExtensions = {
      std::string{kKmzExtension}, std::string{kKmlExtension}, std::string{kKmbExtension}, std::string{kGpxExtension}};

  return jni::ToJavaStringArray(env, kBookmarkExtensions);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeChangeWritableDir(JNIEnv * env, jclass,
                                                                                  jstring jNewPath)
{
  string newPath = jni::ToNativeString(env, jNewPath);
  g_framework->RemoveLocalMaps();
  android::Platform::Instance().SetWritableDir(newPath);
  g_framework->AddLocalMaps();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsRoutingActive(JNIEnv * env, jclass)
{
  return frm()->GetRoutingManager().IsRoutingActive();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsRouteBuilding(JNIEnv * env, jclass)
{
  return frm()->GetRoutingManager().IsRouteBuilding();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsRouteBuilt(JNIEnv * env, jclass)
{
  return frm()->GetRoutingManager().IsRouteBuilt();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeCloseRouting(JNIEnv * env, jclass)
{
  frm()->GetRoutingManager().CloseRouting(true /* remove route points */);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeBuildRoute(JNIEnv * env, jclass)
{
  frm()->GetRoutingManager().BuildRoute();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeRemoveRoute(JNIEnv * env, jclass)
{
  frm()->GetRoutingManager().RemoveRoute(false /* deactivateFollowing */);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeFollowRoute(JNIEnv * env, jclass)
{
  frm()->GetRoutingManager().FollowRoute();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeDisableFollowing(JNIEnv * env, jclass)
{
  frm()->GetRoutingManager().DisableFollowMode();
}

JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGenerateNotifications(JNIEnv * env, jclass,
                                                                                              jboolean announceStreets)
{
  ::Framework * fr = frm();
  if (!fr->GetRoutingManager().IsRoutingActive())
    return nullptr;

  vector<string> notifications;
  fr->GetRoutingManager().GenerateNotifications(notifications, announceStreets);
  if (notifications.empty())
    return nullptr;

  return jni::ToJavaStringArray(env, notifications);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetSpeedCamManagerMode(JNIEnv * env, jclass, jint mode)
{
  frm()->GetRoutingManager().GetSpeedCamManager().SetMode(static_cast<routing::SpeedCameraManagerMode>(mode));
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_Framework_nativeGetSpeedCamManagerMode(JNIEnv * env, jclass)
{
  return static_cast<jint>(frm()->GetRoutingManager().GetSpeedCamManager().GetMode());
}

JNIEXPORT jobject JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRouteFollowingInfo(JNIEnv * env, jclass)
{
  RoutingManager & rm = frm()->GetRoutingManager();
  if (!rm.IsRoutingActive())
    return nullptr;

  routing::FollowingInfo info;
  rm.GetRouteFollowingInfo(info);
  if (!info.IsValid())
    return nullptr;

  return CreateRoutingInfo(env, info, rm);
}

JNIEXPORT jdouble JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRoadSpeedLimit(JNIEnv *, jclass, jdouble lat,
                                                                                    jdouble lon, jdouble bearingDeg)
{
  return frm()->GetRoutingManager().GetRoadSpeedLimitMps(lat, lon, bearingDeg);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeResetRoadSpeedLimit(JNIEnv *, jclass)
{
  frm()->GetRoutingManager().ResetRoadSpeedLimitCache();
}

JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRouteJunctionPoints(JNIEnv * env, jclass,
                                                                                               jdouble maxDistM)
{
  vector<geometry::PointWithAltitude> points;
  if (!frm()->GetRoutingManager().RoutingSession().GetRouteJunctionPoints(points))
  {
    LOG(LWARNING, ("Can't get the route junction points"));
    return nullptr;
  }

  vector<geometry::PointWithAltitude> result;
  result.reserve(points.size());
  result.push_back(points[0]);
  for (size_t i = 1; i < points.size(); ++i)
  {
    double const dist = ms::DistanceOnEarth(points[i - 1].ToLatLon(), points[i].ToLatLon());
    if (dist > maxDistM)
    {
      int const steps = static_cast<int>(dist / maxDistM) + 1;
      for (int s = 1; s < steps; ++s)
        result.push_back(points[i - 1].Interpolate(points[i], static_cast<double>(s) / steps));
    }
    result.push_back(points[i]);
  }

  return CreateJunctionInfoArray(env, result);
}

JNIEXPORT jintArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGenerateRouteAltitudeChartBits(
    JNIEnv * env, jclass, jint width, jint height, jobject routeAltitudeLimits)
{
  RoutingManager::DistanceAltitude altitudes;
  if (!frm()->GetRoutingManager().GetRouteAltitudesAndDistancesM(altitudes))
  {
    LOG(LWARNING, ("Can't get distance to route points and altitude."));
    return nullptr;
  }

  altitudes.Simplify();

  vector<uint8_t> imageRGBAData;
  if (!altitudes.GenerateRouteAltitudeChart(width, height, imageRGBAData))
  {
    LOG(LWARNING, ("Can't generate route altitude image."));
    return nullptr;
  }

  uint32_t totalAscent, totalDescent;
  altitudes.CalculateAscentDescent(totalAscent, totalDescent);

  // Android platform code has specific result string formatting, so make conversion here.
  using namespace measurement_utils;
  auto units = Units::Metric;
  if (settings::Get(settings::kMeasurementUnits, units) && units == Units::Imperial)
  {
    totalAscent = measurement_utils::MetersToFeet(totalAscent);
    totalDescent = measurement_utils::MetersToFeet(totalDescent);
  }

  jni::TScopedLocalRef const totalAscentString(env, jni::ToJavaString(env, ToStringPrecision(totalAscent, 0)));

  jni::TScopedLocalRef const totalDescentString(env, jni::ToJavaString(env, ToStringPrecision(totalDescent, 0)));

  // Passing route limits.
  // Do not use jni::GetGlobalClassRef, because this class is used only to init static fieldId vars.
  static jclass const routeAltitudeLimitsClass = env->GetObjectClass(routeAltitudeLimits);
  ASSERT(routeAltitudeLimitsClass, ());

  static jfieldID const totalAscentField = env->GetFieldID(routeAltitudeLimitsClass, "totalAscent", "I");
  ASSERT(totalAscentField, ());
  env->SetIntField(routeAltitudeLimits, totalAscentField, static_cast<jint>(totalAscent));

  static jfieldID const totalDescentField = env->GetFieldID(routeAltitudeLimitsClass, "totalDescent", "I");
  ASSERT(totalDescentField, ());
  env->SetIntField(routeAltitudeLimits, totalDescentField, static_cast<jint>(totalDescent));

  static jfieldID const totalAscentStringField =
      env->GetFieldID(routeAltitudeLimitsClass, "totalAscentString", "Ljava/lang/String;");
  ASSERT(totalAscentStringField, ());
  env->SetObjectField(routeAltitudeLimits, totalAscentStringField, totalAscentString.get());

  static jfieldID const totalDescentStringField =
      env->GetFieldID(routeAltitudeLimitsClass, "totalDescentString", "Ljava/lang/String;");
  ASSERT(totalDescentStringField, ());
  env->SetObjectField(routeAltitudeLimits, totalDescentStringField, totalDescentString.get());

  static jfieldID const isMetricUnitsField = env->GetFieldID(routeAltitudeLimitsClass, "isMetricUnits", "Z");
  ASSERT(isMetricUnitsField, ());
  env->SetBooleanField(routeAltitudeLimits, isMetricUnitsField, units == Units::Metric);

  size_t const imageRGBADataSize = imageRGBAData.size();
  ASSERT_NOT_EQUAL(imageRGBADataSize, 0,
                   ("GenerateRouteAltitudeChart returns true but the vector with altitude image bits is empty."));

  size_t const pxlCount = width * height;
  if (maps::kAltitudeChartBPP * pxlCount != imageRGBADataSize)
  {
    LOG(LWARNING,
        ("Wrong size of vector with altitude image bits. Expected size:", pxlCount, ". Real size:", imageRGBADataSize));
    return nullptr;
  }

  jintArray imageRGBADataArray = env->NewIntArray(static_cast<jsize>(pxlCount));
  ASSERT(imageRGBADataArray, ());
  jint * arrayElements = env->GetIntArrayElements(imageRGBADataArray, 0);
  ASSERT(arrayElements, ());

  for (size_t i = 0; i < pxlCount; ++i)
  {
    size_t const shiftInBytes = i * maps::kAltitudeChartBPP;
    // Type of |imageRGBAData| elements is uint8_t. But uint8_t is promoted to unsinged int in code below before
    // shifting. So there's no data lost in code below.
    arrayElements[i] = (imageRGBAData[shiftInBytes + 3] << 24) /* alpha */
                     | (imageRGBAData[shiftInBytes] << 16)     /* red */
                     | (imageRGBAData[shiftInBytes + 1] << 8)  /* green */
                     | (imageRGBAData[shiftInBytes + 2]);      /* blue */
  }
  env->ReleaseIntArrayElements(imageRGBADataArray, arrayElements, 0);

  return imageRGBADataArray;
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeShowCountry(JNIEnv * env, jclass, jstring countryId,
                                                                            jboolean zoomToDownloadButton)
{
  g_framework->ShowNode(jni::ToNativeString(env, countryId), (bool)zoomToDownloadButton);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetRoutingListener(JNIEnv * env, jclass,
                                                                                   jobject listener)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  auto const rf = jni::make_global_ref(listener);
  auto & rm = frm()->GetRoutingManager();
  rm.SetRouteBuildingListener([rf](routing::RouterResultCode e, storage::CountriesSet const & countries)
  { CallRoutingListener(rf, static_cast<int>(e), countries); });
  rm.SetPreviewedTurnChangedCallback([rf](bool isPreviewing, uint32_t segmentIndex)
  { CallTurnPreviewChangedListener(rf, isPreviewing, segmentIndex); });
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetRouteProgressListener(JNIEnv * env, jclass,
                                                                                         jobject listener)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  frm()->GetRoutingManager().SetRouteProgressListener(
      bind(&CallRouteProgressListener, jni::make_global_ref(listener), _1));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetRoutingRecommendationListener(JNIEnv * env, jclass,
                                                                                                 jobject listener)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  frm()->GetRoutingManager().SetRouteRecommendationListener(
      bind(&CallRouteRecommendationListener, jni::make_global_ref(listener), _1));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetRoutingLoadPointsListener(JNIEnv *, jclass,
                                                                                             jobject listener)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  if (listener != nullptr)
    g_loadRouteHandler = bind(&CallSetRoutingLoadPointsListener, jni::make_global_ref(listener), _1);
  else
    g_loadRouteHandler = nullptr;
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeDeactivatePopup(JNIEnv * env, jclass)
{
  return g_framework->DeactivatePopup();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeDeactivateMapSelectionCircle(JNIEnv * env, jclass,
                                                                                             jboolean restoreViewport)
{
  return g_framework->DeactivateMapSelectionCircle(restoreViewport);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeAddRoutePoint(
    JNIEnv * env, jclass, jstring title, jstring subtitle, jobject markType, jint intermediateIndex,
    jboolean isMyPosition, jdouble lat, jdouble lon, jboolean reorderIntermediatePoints)
{
  RouteMarkData data;
  data.m_title = jni::ToNativeString(env, title);
  data.m_subTitle = jni::ToNativeString(env, subtitle);
  data.m_pointType = GetRouteMarkType(env, markType);
  data.m_intermediateIndex = static_cast<size_t>(intermediateIndex);
  data.m_isMyPosition = static_cast<bool>(isMyPosition);
  data.m_position = m2::PointD(mercator::FromLatLon(lat, lon));

  frm()->GetRoutingManager().AddRoutePoint(std::move(data), reorderIntermediatePoints);
}

// PiMaps (Android Auto): a stop added while navigating; listener.onStopRoute(boolean) gets the result on the UI
// thread. False when not navigating (nothing done).
JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeAddStopWhileNavigating(
    JNIEnv * env, jclass, jstring title, jstring subtitle, jdouble lat, jdouble lon, jobject listener)
{
  RouteMarkData data;
  data.m_title = jni::ToNativeString(env, title);
  data.m_subTitle = jni::ToNativeString(env, subtitle);
  data.m_pointType = RouteMarkType::Intermediate;
  data.m_position = m2::PointD(mercator::FromLatLon(lat, lon));
  auto const globalListener = jni::make_global_ref(listener);
  return static_cast<jboolean>(frm()->GetRoutingManager().AddStopWhileNavigating(std::move(data),
                                                                                [globalListener](bool ok)
  {
    JNIEnv * env = jni::GetEnv();
    jmethodID const method = jni::GetMethodID(env, *globalListener, "onStopRoute", "(Z)V");
    env->CallVoidMethod(*globalListener, method, static_cast<jboolean>(ok));
  }));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeRemoveRoutePoints(JNIEnv * env, jclass)
{
  frm()->GetRoutingManager().RemoveRoutePoints();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeRemoveRoutePoint(JNIEnv * env, jclass, jobject markType,
                                                                                 jint intermediateIndex)
{
  frm()->GetRoutingManager().RemoveRoutePoint(GetRouteMarkType(env, markType), static_cast<size_t>(intermediateIndex));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeRemoveIntermediateRoutePoints(JNIEnv * env, jclass)
{
  frm()->GetRoutingManager().RemoveIntermediateRoutePoints();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeCouldAddIntermediatePoint(JNIEnv * env, jclass)
{
  return frm()->GetRoutingManager().CouldAddIntermediatePoint();
}

JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRoutePoints(JNIEnv * env, jclass)
{
  return CreateRouteMarkDataArray(env, frm()->GetRoutingManager().GetRoutePoints());
}

JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetIntermediateStopsProgress(JNIEnv * env, jclass)
{
  return CreateIntermediateStopsProgressArray(env, frm()->GetRoutingManager());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeMoveRoutePoint(JNIEnv * env, jclass, jint currentIndex,
                                                                               jint targetIndex)
{
  frm()->GetRoutingManager().MoveRoutePoint(currentIndex, targetIndex);
}

JNIEXPORT jobject JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRoutePlan(JNIEnv * env, jclass, jstring language)
{
  std::string nativeLanguage = jni::ToNativeString(env, language);
  auto const plan = frm()->GetRoutingManager().GetRoutePlan(nativeLanguage);
  if (!plan)
    return nullptr;

  return ToJavaRoutePlan(env, *plan);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativePreviewTurn(JNIEnv *, jclass, jint segmentIndex)
{
  if (segmentIndex < 0)
    return;

  frm()->PreviewTurn(static_cast<uint32_t>(segmentIndex));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeClearPreviewedTurn(JNIEnv *, jclass)
{
  frm()->GetRoutingManager().ClearPreviewedTurn();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsPreviewingTurn(JNIEnv *, jclass)
{
  return static_cast<jboolean>(frm()->GetRoutingManager().IsPreviewingTurn());
}

JNIEXPORT jobject JNICALL Java_app_organicmaps_sdk_Framework_nativeGetTransitRouteInfo(JNIEnv * env, jclass)
{
  return CreateTransitRouteInfo(env, frm()->GetRoutingManager().GetTransitRouteInfo());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeReloadWorldMaps(JNIEnv * env, jclass)
{
  g_framework->ReloadWorldMaps();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsDayTime(JNIEnv * env, jclass,
                                                                              jlong utcTimeSeconds, jdouble lat,
                                                                              jdouble lon)
{
  DayTimeType const dt = GetDayTime(static_cast<time_t>(utcTimeSeconds), lat, lon);
  return (dt == DayTimeType::Day || dt == DayTimeType::PolarDay);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSet3dMode(JNIEnv * env, jclass, jboolean allow,
                                                                          jboolean allowBuildings)
{
  bool const allow3d = static_cast<bool>(allow);
  bool const allow3dBuildings = static_cast<bool>(allowBuildings);

  g_framework->Save3dMode(allow3d, allow3dBuildings);
  g_framework->Set3dMode(allow3d, allow3dBuildings);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetCarScreenMode(JNIEnv * env, jclass, jboolean enabled)
{
  if (g_framework)
    frm()->SetCarScreenMode(static_cast<bool>(enabled));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeGet3dMode(JNIEnv * env, jclass, jobject result)
{
  bool enabled;
  bool buildings;
  g_framework->Get3dMode(enabled, buildings);

  static jclass const resultClass = env->GetObjectClass(result);

  static jfieldID const enabledField = env->GetFieldID(resultClass, "enabled", "Z");
  env->SetBooleanField(result, enabledField, enabled);

  static jfieldID const buildingsField = env->GetFieldID(resultClass, "buildings", "Z");
  env->SetBooleanField(result, buildingsField, buildings);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetCustomMapDownloadUrl(JNIEnv * env, jclass,
                                                                                        jstring url)
{
  std::string nativeUrl = jni::ToNativeString(env, url);
  GetPlatform().SetCustomMapServerUrl(nativeUrl);

  if (g_framework)
    frm()->GetStorage().ResetMapDownloadMetaConfig();
  else
    LOG(LINFO, ("nativeSetCustomMapDownloadUrl: framework not created yet, skipping ResetMapDownloadMetaConfig"));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetAutoZoomEnabled(JNIEnv * env, jclass,
                                                                                   jboolean enabled)
{
  bool const autoZoomEnabled = static_cast<bool>(enabled);
  frm()->SaveAutoZoom(autoZoomEnabled);
  frm()->AllowAutoZoom(autoZoomEnabled);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetTransitSchemeEnabled(JNIEnv * env, jclass,
                                                                                        jboolean enabled)
{
  if (enabled)
  {
    frm()->SwitchToMapMode(MapMode::PublicTransport);
    frm()->PublicTransportMapModeSetTransitLines(true);
  }
  else
  {
    frm()->PublicTransportMapModeSetTransitLines(false);
    frm()->SwitchToMapMode(MapMode::Default);
  }
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsTransitSchemeEnabled(JNIEnv * env, jclass)
{
  return static_cast<jboolean>(frm()->PublicTransportMapModeHasTransitLines());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetIsolinesLayerEnabled(JNIEnv * env, jclass,
                                                                                        jboolean enabled)
{
  frm()->SetContourLinesLayer(static_cast<bool>(enabled));
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsIsolinesLayerEnabled(JNIEnv * env, jclass)
{
  return static_cast<jboolean>(frm()->HasContourLinesLayer());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetOutdoorsLayerEnabled(JNIEnv * env, jclass,
                                                                                        jboolean enabled)
{
  frm()->SetOutdoorLayer(static_cast<bool>(enabled));
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsOutdoorsLayerEnabled(JNIEnv * env, jclass)
{
  return static_cast<jboolean>(frm()->HasOutdoorLayer());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSwitchToUsingVehicleStyle(JNIEnv * env, jclass,
                                                                                          jboolean enabled)
{
  frm()->SwitchToUsingVehicleStyle(static_cast<bool>(enabled));
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsUsingVehicleStyle(JNIEnv * env, jclass)
{
  return static_cast<jboolean>(frm()->IsUsingVehicleStyle());
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeGetAutoZoomEnabled(JNIEnv *, jclass)
{
  return frm()->LoadAutoZoom();
}

// static void nativeZoomToPoint(double lat, double lon, int zoom, boolean animate);
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeZoomToPoint(JNIEnv * env, jclass, jdouble lat,
                                                                            jdouble lon, jint zoom, jboolean animate)
{
  g_framework->Scale(m2::PointD(mercator::FromLatLon(lat, lon)), zoom, animate);
}

JNIEXPORT jobject JNICALL Java_app_organicmaps_sdk_Framework_nativeDeleteBookmarkFromMapObject(JNIEnv * env, jclass)
{
  if (!frm()->HasPlacePageInfo())
    return nullptr;

  place_page::Info const & info = g_framework->GetPlacePageInfo();
  auto const bookmarkId = info.GetBookmarkId();
  frm()->GetBookmarkManager().GetEditSession().DeleteBookmark(bookmarkId);

  auto buildInfo = info.GetBuildInfo();
  buildInfo.m_match = place_page::BuildInfo::Match::FeatureOnly;
  buildInfo.m_userMarkId = kml::kInvalidMarkId;
  buildInfo.m_source = place_page::BuildInfo::Source::Other;
  frm()->UpdatePlacePageInfoForCurrentSelection(buildInfo);

  return usermark_helper::CreateMapObject(env, g_framework->GetPlacePageInfo());
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetPoiContactUrl(JNIEnv * env, jclass, jint id)
{
  auto const metaID = static_cast<osm::MapObject::MetadataID>(id);
  string_view const value = g_framework->GetPlacePageInfo().GetMetadata(metaID);
  if (osm::isSocialContactTag(metaID))
    return jni::ToJavaString(env, osm::socialContactToURL(metaID, value));
  return jni::ToJavaString(env, value);
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsDownloadedMapAtScreenCenter(JNIEnv *, jclass)
{
  ::Framework * fr = frm();
  return storage::IsPointCoveredByDownloadedMaps(fr->GetViewportCenter(), fr->GetStorage(), fr->GetCountryInfoGetter());
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetActiveObjectFormattedCuisine(JNIEnv * env, jclass)
{
  ::Framework * frm = g_framework->NativeFramework();
  if (!frm->HasPlacePageInfo())
    return {};

  return jni::ToJavaString(env, g_framework->GetPlacePageInfo().FormatCuisines());
}

JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetActiveObjectChargeSockets(JNIEnv * env,
                                                                                                     jclass)
{
  auto sockets = g_framework->GetPlacePageInfo().GetChargeSockets();

  jclass descClass = env->FindClass("app/organicmaps/sdk/bookmarks/data/ChargeSocketDescriptor");
  jmethodID ctor = env->GetMethodID(descClass, "<init>", "(Ljava/lang/String;ID)V");

  // Create a Java array
  jobjectArray result = env->NewObjectArray(sockets.size(), descClass, nullptr);

  for (size_t i = 0; i < sockets.size(); ++i)
  {
    auto const & s = sockets[i];

    jstring jType = env->NewStringUTF(s.type.c_str());
    jobject jDesc = env->NewObject(descClass, ctor, jType, (jint)s.count, (jdouble)s.power);

    env->SetObjectArrayElement(result, i, jDesc);

    env->DeleteLocalRef(jType);
    env->DeleteLocalRef(jDesc);
  }

  return result;
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetVisibleRect(JNIEnv * env, jclass, jint left,
                                                                               jint top, jint right, jint bottom)
{
  frm()->SetVisibleViewport(m2::RectD(left, top, right, bottom));
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsRouteFinished(JNIEnv * env, jclass)
{
  return frm()->GetRoutingManager().IsRouteFinished();
}

// PiMaps: {distanceM, delaySec, startFromBeginM} of the next traffic jam on the route, or null.
JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetNextTrafficJam(JNIEnv * env, jclass,
                                                                                         jdouble maxAheadM)
{
  double distance = 0.0, delay = 0.0, start = 0.0;
  if (!frm()->GetRoutingManager().RoutingSession().GetNextTrafficJam(distance, delay, start, maxAheadM))
    return nullptr;
  jdouble const values[] = {distance, delay, start};
  jdoubleArray result = env->NewDoubleArray(3);
  env->SetDoubleArrayRegion(result, 0, 3, values);
  return result;
}

// PiMaps: the next traffic jam as segments, to recognise it after a re-plan: {segment the car is on, number of slow
// segments of the jam, key and length in cm of each of them, then key and distance in cm after the jam's end of each
// segment of the road after it (up to RoutingSession::kJamAfterM)}, or null. A key packs mwm, feature, segment and
// direction.
JNIEXPORT jlongArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetNextTrafficJamSegments(JNIEnv * env, jclass,
                                                                                               jdouble maxAheadM)
{
  double distance = 0.0, delay = 0.0, start = 0.0;
  std::vector<std::pair<routing::Segment, double>> segments;
  std::vector<std::pair<routing::Segment, double>> after;
  routing::Segment current;
  if (!frm()->GetRoutingManager().RoutingSession().GetNextTrafficJam(distance, delay, start, maxAheadM, &segments,
                                                                      &current, &after))
    return nullptr;
  auto const key = [](routing::Segment const & s) -> jlong
  {
    return static_cast<jlong>((static_cast<uint64_t>(s.GetMwmId() & 0xFFFF) << 47) |
                              (static_cast<uint64_t>(s.GetFeatureId()) << 15) |
                              (static_cast<uint64_t>(s.GetSegmentIdx() & 0x3FFF) << 1) | (s.IsForward() ? 1 : 0));
  };
  std::vector<jlong> values;
  values.reserve(2 + 2 * (segments.size() + after.size()));
  values.push_back(key(current));
  values.push_back(static_cast<jlong>(segments.size()));
  for (auto const & [segment, length] : segments)
  {
    values.push_back(key(segment));
    values.push_back(static_cast<jlong>(std::llround(length * 100.0)));
  }
  for (auto const & [segment, gap] : after)
  {
    values.push_back(key(segment));
    values.push_back(static_cast<jlong>(std::llround(gap * 100.0)));
  }
  jlongArray result = env->NewLongArray(static_cast<jsize>(values.size()));
  env->SetLongArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
  return result;
}

// PiMaps: congested stretches from Google directions. latLons holds lat,lon pairs of every span one after the other;
// counts[i] is the number of points of span i and groups[i] its traffic::SpeedGroup value. Empty arrays clear them.
// primary: these spans replace the map traffic where they cover the route (TomTom stays the fallback elsewhere).
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetExternalTraffic(JNIEnv * env, jclass,
                                                                                jdoubleArray latLons,
                                                                                jintArray counts, jintArray groups,
                                                                                jboolean primary)
{
  jsize const n = env->GetArrayLength(counts);
  if (env->GetArrayLength(groups) != n)
    return;
  jsize const coords = env->GetArrayLength(latLons);
  std::vector<jint> c(n), g(n);
  std::vector<jdouble> ll(coords);
  if (n > 0)
  {
    env->GetIntArrayRegion(counts, 0, n, c.data());
    env->GetIntArrayRegion(groups, 0, n, g.data());
  }
  if (coords > 0)
    env->GetDoubleArrayRegion(latLons, 0, coords, ll.data());

  std::vector<routing::RoutingSession::ExternalTrafficSpan> spans;
  spans.reserve(n);
  size_t pos = 0;
  for (jsize i = 0; i < n; ++i)
  {
    if (c[i] < 0 || pos + 2 * static_cast<size_t>(c[i]) > ll.size())
      return;
    routing::RoutingSession::ExternalTrafficSpan span;
    if (g[i] < 0 || g[i] > static_cast<jint>(traffic::SpeedGroup::TempBlock))
    {
      pos += 2 * static_cast<size_t>(c[i]);
      continue;
    }
    span.m_group = static_cast<traffic::SpeedGroup>(g[i]);
    for (jint k = 0; k < c[i]; ++k, pos += 2)
      span.m_points.push_back(mercator::FromLatLon(ll[pos], ll[pos + 1]));
    spans.push_back(std::move(span));
  }
  frm()->GetRoutingManager().RoutingSession().SetExternalTraffic(std::move(spans), primary == JNI_TRUE);
}

// PiMaps (alternative routes) ---------------------------------------------------------------------------------------
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetAlternativesEnabled(JNIEnv *, jclass,
                                                                                    jboolean enabled)
{
  frm()->GetRoutingManager().SetAlternativesEnabled(enabled == JNI_TRUE);
}

// Per option, kRouteOptionFields values: time s, length m, traffic delay s, toll, motorway, ferry, labels (bits).
JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRouteOptions(JNIEnv * env, jclass)
{
  auto const & options = frm()->GetRoutingManager().RoutingSession().GetRouteOptions();
  std::vector<jdouble> values;
  values.reserve(options.size() * 7);
  for (auto const & o : options)
  {
    values.push_back(o.m_timeSec);
    values.push_back(o.m_lengthM);
    values.push_back(o.m_trafficDelaySec);
    values.push_back(o.m_toll ? 1.0 : 0.0);
    values.push_back(o.m_motorway ? 1.0 : 0.0);
    values.push_back(o.m_ferry ? 1.0 : 0.0);
    values.push_back(static_cast<jdouble>(o.m_labels));
  }
  jdoubleArray result = env->NewDoubleArray(static_cast<jsize>(values.size()));
  if (!values.empty())
    env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
  return result;
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_Framework_nativeGetSelectedRouteOption(JNIEnv *, jclass)
{
  return static_cast<jint>(frm()->GetRoutingManager().RoutingSession().GetSelectedRouteOption());
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeSelectRouteOption(JNIEnv *, jclass, jint index)
{
  if (index < 0)
    return JNI_FALSE;
  return frm()->GetRoutingManager().RoutingSession().SelectRouteOption(static_cast<size_t>(index)) ? JNI_TRUE
                                                                                                    : JNI_FALSE;
}

// PiMaps: the user is dragging the phone's route cards (the automatic choice of the fastest waits).
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetRouteOptionsHeld(JNIEnv *, jclass, jboolean held)
{
  frm()->GetRoutingManager().RoutingSession().SetRouteOptionsHeld(held == JNI_TRUE);
}

// lat,lon pairs of option |index|'s line, every |step|-th point plus the last one (for the Google request).
JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRouteOptionPoints(JNIEnv * env, jclass,
                                                                                         jint index)
{
  auto const & options = frm()->GetRoutingManager().RoutingSession().GetRouteOptions();
  std::vector<jdouble> values;
  if (index >= 0 && static_cast<size_t>(index) < options.size())
  {
    auto const & points = options[static_cast<size_t>(index)].m_route->GetPoly().GetPoints();
    for (auto const & p : points)
    {
      auto const ll = mercator::ToLatLon(p);
      values.push_back(ll.m_lat);
      values.push_back(ll.m_lon);
    }
  }
  jdoubleArray result = env->NewDoubleArray(static_cast<jsize>(values.size()));
  if (!values.empty())
    env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
  return result;
}

// Google's traffic for option |index|, same arrays as nativeSetExternalTraffic.
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetRouteOptionTraffic(JNIEnv * env, jclass,
                                                                                   jint index, jdoubleArray latLons,
                                                                                   jintArray counts,
                                                                                   jintArray groups)
{
  if (index < 0)
    return;
  jsize const n = env->GetArrayLength(counts);
  if (env->GetArrayLength(groups) != n)
    return;
  jsize const coords = env->GetArrayLength(latLons);
  std::vector<jint> c(n), g(n);
  std::vector<jdouble> ll(coords);
  if (n > 0)
  {
    env->GetIntArrayRegion(counts, 0, n, c.data());
    env->GetIntArrayRegion(groups, 0, n, g.data());
  }
  if (coords > 0)
    env->GetDoubleArrayRegion(latLons, 0, coords, ll.data());
  std::vector<routing::RoutingSession::ExternalTrafficSpan> spans;
  size_t pos = 0;
  for (jsize i = 0; i < n; ++i)
  {
    if (c[i] < 0 || pos + 2 * static_cast<size_t>(c[i]) > ll.size())
      return;
    if (g[i] < 0 || g[i] > static_cast<jint>(traffic::SpeedGroup::TempBlock))
    {
      pos += 2 * static_cast<size_t>(c[i]);
      continue;
    }
    routing::RoutingSession::ExternalTrafficSpan span;
    span.m_group = static_cast<traffic::SpeedGroup>(g[i]);
    for (jint k = 0; k < c[i]; ++k, pos += 2)
      span.m_points.push_back(mercator::FromLatLon(ll[pos], ll[pos + 1]));
    spans.push_back(std::move(span));
  }
  frm()->GetRoutingManager().RoutingSession().SetRouteOptionTraffic(static_cast<size_t>(index), std::move(spans));
}

// |listener| is a Runnable, run on the gui thread when the options change.
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetRouteOptionsListener(JNIEnv * env, jclass,
                                                                                    jobject listener)
{
  if (listener == nullptr)
  {
    frm()->GetRoutingManager().SetRouteOptionsListener(nullptr);
    return;
  }
  auto const ref = jni::make_global_ref(listener);
  frm()->GetRoutingManager().SetRouteOptionsListener([ref]()
  {
    JNIEnv * env = jni::GetEnv();
    jmethodID const run = jni::GetMethodID(env, *ref, "run", "()V");
    env->CallVoidMethod(*ref, run);
  });
}

// PiMaps: incident marks (TomTom + own reports). kinds[] use pimaps::IncidentKind values.
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetIncidents(JNIEnv * env, jclass, jdoubleArray lats,
                                                                          jdoubleArray lons, jintArray kinds,
                                                                          jintArray magnitudes)
{
  jsize const n = env->GetArrayLength(kinds);
  if (env->GetArrayLength(lats) != n || env->GetArrayLength(lons) != n || env->GetArrayLength(magnitudes) != n)
    return;
  std::vector<jdouble> la(n), lo(n);
  std::vector<jint> k(n), mag(n);
  if (n > 0)
  {
    env->GetDoubleArrayRegion(lats, 0, n, la.data());
    env->GetDoubleArrayRegion(lons, 0, n, lo.data());
    env->GetIntArrayRegion(kinds, 0, n, k.data());
    env->GetIntArrayRegion(magnitudes, 0, n, mag.data());
  }
  std::vector<pimaps::Incident> incidents;
  incidents.reserve(n);
  for (jsize i = 0; i < n; ++i)
    incidents.push_back({mercator::FromLatLon(la[i], lo[i]), static_cast<pimaps::IncidentKind>(k[i])});
  pimaps::SetIncidents(frm()->GetBookmarkManager(), incidents);
  // PiMaps (A6): queues next to closures, accidents and serious roadworks (TomTom magnitudeOfDelay, -1 unknown)
  // last: routing keeps their full weight.
  std::vector<m2::PointD> lasting;
  for (jsize i = 0; i < n; ++i)
  {
    auto const & incident = incidents[i];
    bool const roadworks = incident.m_kind == pimaps::IncidentKind::Roadworks;
    if ((roadworks || incident.m_kind == pimaps::IncidentKind::Accident ||
         incident.m_kind == pimaps::IncidentKind::Closed) &&
        routing::IsLastingIncident(roadworks, mag[i]))
      lasting.push_back(incident.m_point);
  }
  frm()->GetTrafficManager().SetPersistentIncidents(std::move(lasting));
}

// PiMaps: police / speed-camera warnings are forbidden in the country at (lat, lon).
JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeIsEnforcementAlertProhibited(JNIEnv *, jclass,
                                                                                              jdouble lat, jdouble lon)
{
  auto const regionId = frm()->GetCountryInfoGetter().GetRegionCountryId(mercator::FromLatLon(lat, lon));
  return static_cast<jboolean>(pimaps::IsEnforcementAlertProhibited(regionId));
}

// PiMaps: metres along the active route to (lat, lon), or -1 if it is not within maxOffsetM of the road ahead.
JNIEXPORT jdouble JNICALL Java_app_organicmaps_sdk_Framework_nativeGetDistanceAheadOnRoute(JNIEnv *, jclass,
                                                                                        jdouble lat, jdouble lon,
                                                                                        jdouble headingDeg,
                                                                                        jdouble maxOffsetM,
                                                                                        jdouble maxAheadM)
{
  return frm()->GetRoutingManager().RoutingSession().GetDistanceAheadOnRoute(mercator::FromLatLon(lat, lon),
                                                                             maxOffsetM, headingDeg, maxAheadM);
}

// PiMaps: an incident line on the road ahead? points holds lat, lon, heading (-1 unknown), metres from the start
// for each point. Returns {metres along the route to its start or -1, points found on the route}.
JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetIncidentLineAheadOnRoute(
    JNIEnv * env, jclass, jdoubleArray points, jdouble maxAheadM)
{
  jsize const n = env->GetArrayLength(points);
  std::vector<jdouble> v(n);
  if (n > 0)
    env->GetDoubleArrayRegion(points, 0, n, v.data());
  std::vector<routing::RoutingSession::IncidentLinePoint> line;
  for (jsize i = 0; i + 3 < n; i += 4)
    line.push_back({mercator::FromLatLon(v[i], v[i + 1]), v[i + 2], v[i + 3]});
  size_t matched = 0;
  double const along =
      frm()->GetRoutingManager().RoutingSession().GetIncidentLineAheadOnRoute(line, maxAheadM, matched);
  jdouble const out[2] = {along, static_cast<jdouble>(matched)};
  jdoubleArray result = env->NewDoubleArray(2);
  env->SetDoubleArrayRegion(result, 0, 2, out);
  return result;
}

// PiMaps (tunnels): expected speed on the road ahead from traffic, m/s, or -1.
JNIEXPORT jdouble JNICALL Java_app_organicmaps_sdk_Framework_nativeGetExpectedSpeedAhead(JNIEnv *, jclass)
{
  return frm()->GetRoutingManager().RoutingSession().GetExpectedSpeedAheadMps();
}

// PiMaps (tunnels): speed limit of the route at or ahead of the position, m/s, -1 when unknown.
JNIEXPORT jdouble JNICALL Java_app_organicmaps_sdk_Framework_nativeGetSpeedLimitAhead(JNIEnv *, jclass,
                                                                                    jdouble maxAheadM)
{
  return frm()->GetRoutingManager().RoutingSession().GetSpeedLimitAheadMps(maxAheadM);
}

// PiMaps (tunnels): first real fix after a dead-reckoning estimate.
JNIEXPORT jdouble JNICALL Java_app_organicmaps_sdk_Framework_nativeOnTunnelExit(JNIEnv *, jclass, jdouble lat,
                                                                             jdouble lon, jfloat accuracy,
                                                                             jfloat speed, jfloat bearing,
                                                                             jdouble estimatedM)
{
  location::GpsInfo info;
  info.m_source = location::EAndroidNative;
  info.m_latitude = lat;
  info.m_longitude = lon;
  if (accuracy > 0.0f)
    info.m_horizontalAccuracy = accuracy;
  if (speed > 0.0f)
    info.m_speed = speed;
  if (bearing > 0.0f)
    info.m_bearing = bearing;
  return frm()->GetRoutingManager().RoutingSession().OnTunnelExit(info, estimatedM);
}

// PiMaps: the driver agreed to look for a faster way around traffic.
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeRebuildRouteForTraffic(JNIEnv *, jclass)
{
  frm()->GetRoutingManager().RoutingSession().RebuildRouteForTraffic();
}

// PiMaps (A4): looks once for a faster route from here (nothing changes; the answer comes as an offer).
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeCheckFasterRoute(JNIEnv *, jclass)
{
  frm()->GetRoutingManager().RoutingSession().CheckFasterRoute();
}

// PiMaps (A4): {id, gain s, length of the queue avoided m} of the pending faster-route question, or null.
JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetFasterRouteOffer(JNIEnv * env, jclass)
{
  auto const & offer = frm()->GetRoutingManager().RoutingSession().GetFasterRouteOffer();
  if (!offer)
    return nullptr;
  jdouble const values[] = {static_cast<jdouble>(offer->m_id), offer->m_gainSec, offer->m_jamLengthM};
  jdoubleArray result = env->NewDoubleArray(3);
  env->SetDoubleArrayRegion(result, 0, 3, values);
  return result;
}

// PiMaps (A4): the road of the queue the faster route avoids (ref, else name), "" when unknown.
JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_Framework_nativeGetFasterRouteRoad(JNIEnv * env, jclass)
{
  auto const & offer = frm()->GetRoutingManager().RoutingSession().GetFasterRouteOffer();
  return jni::ToJavaString(env, offer ? offer->m_road : std::string());
}

// PiMaps (A4): the driver's answer to the faster-route question (no answer counts as no).
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeAnswerFasterRoute(JNIEnv *, jclass, jboolean accept)
{
  frm()->GetRoutingManager().RoutingSession().AnswerFasterRoute(accept == JNI_TRUE);
}

// PiMaps (closures): the driver chose to avoid an uncertain closure; re-plan now, whatever the last rebuild.
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeRebuildRouteAvoidingClosure(JNIEnv *, jclass)
{
  frm()->GetRoutingManager().RoutingSession().RebuildRouteForTraffic(false /* throttled */);
}

// PiMaps: the next turns as "distanceMetres|carDirectionOrdinal|exitNumber|street" strings, nearest first.
JNIEXPORT jobjectArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetUpcomingTurns(JNIEnv * env, jclass,
                                                                                        jint maxCount)
{
  auto const turns =
      frm()->GetRoutingManager().RoutingSession().GetUpcomingTurns(static_cast<size_t>(std::max(0, maxCount)));
  jobjectArray result = env->NewObjectArray(static_cast<jsize>(turns.size()), jni::GetStringClass(env), nullptr);
  for (size_t i = 0; i < turns.size(); ++i)
  {
    auto const & t = turns[i];
    std::string const row = std::to_string(static_cast<long>(t.m_distM + 0.5)) + "|" +
                            std::to_string(static_cast<int>(t.m_direction)) + "|" + std::to_string(t.m_exitNum) + "|" +
                            t.m_street;
    jni::TScopedLocalRef jRow(env, jni::ToJavaString(env, row));
    env->SetObjectArrayElement(result, static_cast<jsize>(i), jRow.get());
  }
  return result;
}

// PiMaps: seconds lost to traffic up to the next intermediate stop (or the destination).
JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_Framework_nativeGetTrafficDelaySecondsToNextStop(JNIEnv *, jclass)
{
  return static_cast<jint>(frm()->GetRoutingManager().RoutingSession().GetTrafficDelayToNextStopSec() + 0.5);
}

// PiMaps (tunnels): {startM, endM, currentM} of the next tunnel within maxAheadM (or the one we are in), all
// measured from the start of the route; null when there is none.
JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetTunnelAhead(JNIEnv * env, jclass,
                                                                                      jdouble maxAheadM)
{
  auto const tunnel = frm()->GetRoutingManager().RoutingSession().GetTunnelAhead(maxAheadM);
  if (!tunnel)
    return nullptr;
  jdouble const values[] = {tunnel->m_startM, tunnel->m_endM, tunnel->m_currentM};
  jdoubleArray result = env->NewDoubleArray(3);
  env->SetDoubleArrayRegion(result, 0, 3, values);
  return result;
}

// PiMaps (closures): {distanceM, id} of the next uncertain closure within maxAheadM, or null.
JNIEXPORT jlongArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetUncertainClosureAhead(JNIEnv * env, jclass,
                                                                                               jdouble maxAheadM)
{
  auto const closure = frm()->GetRoutingManager().RoutingSession().GetUncertainClosureAhead(maxAheadM);
  if (!closure)
    return nullptr;
  jlong const values[] = {static_cast<jlong>(closure->m_distanceM + 0.5), static_cast<jlong>(closure->m_id)};
  jlongArray result = env->NewLongArray(2);
  env->SetLongArrayRegion(result, 0, 2, values);
  return result;
}

// PiMaps (closures): positions are estimated without GPS (tunnel) from now until the next real fix.
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetEstimatedPosition(JNIEnv *, jclass,
                                                                                      jboolean estimated)
{
  frm()->GetRoutingManager().RoutingSession().SetEstimatedPosition(static_cast<bool>(estimated));
}

// PiMaps (closures): "Keep route" on an uncertain closure: open for the rest of the trip, also for the router.
JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeKeepUncertainClosure(JNIEnv *, jclass, jlong id)
{
  return static_cast<jboolean>(
      frm()->GetRoutingManager().RoutingSession().KeepUncertainClosure(static_cast<uint64_t>(id)));
}

// PiMaps (closures): {distanceM, id} of the next kept closure that now looks real and was not asked again, or null.
JNIEXPORT jlongArray JNICALL Java_app_organicmaps_sdk_Framework_nativeGetConfirmedKeptClosureAhead(JNIEnv * env,
                                                                                                   jclass,
                                                                                                   jdouble maxAheadM)
{
  auto const closure = frm()->GetRoutingManager().RoutingSession().GetConfirmedKeptClosureAhead(maxAheadM);
  if (!closure)
    return nullptr;
  jlong const values[] = {static_cast<jlong>(closure->m_distanceM + 0.5), static_cast<jlong>(closure->m_id)};
  jlongArray result = env->NewLongArray(2);
  env->SetLongArrayRegion(result, 0, 2, values);
  return result;
}

// PiMaps (closures): answer to "the closure seems confirmed"; avoid = closed again (the caller re-plans).
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeAnswerConfirmedKeptClosure(JNIEnv *, jclass, jlong id,
                                                                                           jboolean avoid)
{
  frm()->GetRoutingManager().RoutingSession().AnswerConfirmedKeptClosure(static_cast<uint64_t>(id),
                                                                         static_cast<bool>(avoid));
}

// PiMaps: metres left along the active route, -1 without one.
JNIEXPORT jdouble JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRemainingRouteMeters(JNIEnv *, jclass)
{
  return frm()->GetRoutingManager().RoutingSession().GetRemainingRouteMeters();
}

// PiMaps: seconds lost to traffic on the rest of the active route.
JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_Framework_nativeGetTrafficDelaySeconds(JNIEnv * env, jclass)
{
  return static_cast<jint>(frm()->GetRoutingManager().RoutingSession().GetRemainingTrafficDelaySec() + 0.5);
}

// PiMaps (tunnels): {lat, lon, bearing, metres from the route start to the point, to the fix it counts from}
// |distance| metres ahead of the last fix on the followed route, or null.
JNIEXPORT jdoubleArray JNICALL Java_app_organicmaps_sdk_Framework_nativePredictPositionOnRoute(JNIEnv * env, jclass,
                                                                                              jdouble distance)
{
  m2::PointD point;
  double bearing = 0.0;
  double pointM = 0.0;
  double fixM = 0.0;
  if (!frm()->GetRoutingManager().RoutingSession().GetPointAheadOnRoute(distance, point, bearing, &pointM, &fixM))
    return nullptr;
  auto const ll = mercator::ToLatLon(point);
  jdouble const values[] = {ll.m_lat, ll.m_lon, bearing, pointM, fixM};
  jdoubleArray result = env->NewDoubleArray(5);
  env->SetDoubleArrayRegion(result, 0, 5, values);
  return result;
}

// PiMaps (tunnels): metres from the route start to the current position on it, -1 without a route.
JNIEXPORT jdouble JNICALL Java_app_organicmaps_sdk_Framework_nativeGetRoutePositionM(JNIEnv *, jclass)
{
  return frm()->GetRoutingManager().RoutingSession().GetCurrentDistanceFromBeginMeters();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeRunFirstLaunchAnimation(JNIEnv * env, jclass)
{
  frm()->RunFirstLaunchAnimation();
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_Framework_nativeOpenRoutePointsTransaction(JNIEnv * env, jclass)
{
  return frm()->GetRoutingManager().OpenRoutePointsTransaction();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeApplyRoutePointsTransaction(JNIEnv * env, jclass,
                                                                                            jint transactionId)
{
  frm()->GetRoutingManager().ApplyRoutePointsTransaction(transactionId);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeCancelRoutePointsTransaction(JNIEnv * env, jclass,
                                                                                             jint transactionId)
{
  frm()->GetRoutingManager().CancelRoutePointsTransaction(transactionId);
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_Framework_nativeInvalidRoutePointsTransactionId(JNIEnv * env, jclass)
{
  return frm()->GetRoutingManager().InvalidRoutePointsTransactionId();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeHasSavedRoutePoints(JNIEnv *, jclass)
{
  return frm()->GetRoutingManager().HasSavedRoutePoints();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeLoadRoutePoints(JNIEnv *, jclass)
{
  frm()->GetRoutingManager().LoadRoutePoints(g_loadRouteHandler);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSaveRoutePoints(JNIEnv *, jclass)
{
  frm()->GetRoutingManager().SaveRoutePoints();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeDeleteSavedRoutePoints(JNIEnv *, jclass)
{
  frm()->GetRoutingManager().DeleteSavedRoutePoints();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeShowFeature(JNIEnv * env, jclass, jobject featureId)
{
  auto const f = g_framework->BuildFeatureId(env, featureId);

  if (f.IsValid())
    frm()->ShowFeature(f);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeMakeCrash(JNIEnv * env, jclass type)
{
  CHECK(false, ("Diagnostic native crash!"));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetPowerManagerFacility(JNIEnv *, jclass,
                                                                                        jint facilityType,
                                                                                        jboolean state)
{
  frm()->GetPowerManager().SetFacility(static_cast<power_management::Facility>(facilityType), static_cast<bool>(state));
}

JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_Framework_nativeGetPowerManagerScheme(JNIEnv *, jclass)
{
  return static_cast<jint>(frm()->GetPowerManager().GetScheme());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetPowerManagerScheme(JNIEnv *, jclass, jint schemeType)
{
  frm()->GetPowerManager().SetScheme(static_cast<power_management::Scheme>(schemeType));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetViewportCenter(JNIEnv *, jclass, jdouble lat,
                                                                                  jdouble lon, jint zoom)
{
  // isAnim = true because of previous nativeSetChoosePositionMode animations.
  frm()->SetViewportCenter(mercator::FromLatLon(lat, lon), static_cast<int>(zoom), true /* isAnim */);
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeStopLocationFollow(JNIEnv *, jclass)
{
  frm()->StopLocationFollow();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetSearchViewport(JNIEnv *, jclass, jdouble lat,
                                                                                  jdouble lon, jint zoom)
{
  auto const center = mercator::FromLatLon(static_cast<double>(lat), static_cast<double>(lon));
  auto const rect = df::GetRectForDrawScale(static_cast<int>(zoom), center);
  frm()->GetSearchAPI().OnViewportChanged(rect);
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeHasPlacePageInfo(JNIEnv *, jclass)
{
  return static_cast<jboolean>(frm()->HasPlacePageInfo());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeMemoryWarning(JNIEnv *, jclass)
{
  return frm()->MemoryWarning();
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_Framework_nativeSetShowBookmarkLabels(JNIEnv *, jclass,
                                                                                       jboolean show)
{
  frm()->SetShowBookmarkLabels(show);
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_Framework_nativeGetShowBookmarkLabels(JNIEnv *, jclass)
{
  return Framework::GetShowBookmarkLabels();
}
}  // extern "C"
