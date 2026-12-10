#include "Framework.hpp"

#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include "app/organicmaps/sdk/platform/AndroidPlatform.hpp"

extern "C"
{
static void TrafficStateChanged(TrafficManager::TrafficState state, std::shared_ptr<jobject> const & listener)
{
  JNIEnv * env = jni::GetEnv();
  env->CallVoidMethod(*listener, jni::GetMethodID(env, *listener, "onTrafficStateChanged", "(I)V"),
                      static_cast<jint>(state));
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_maplayer_traffic_TrafficState_nativeSetListener(JNIEnv * env,
                                                                                                jclass clazz,
                                                                                                jobject listener)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  g_framework->SetTrafficStateListener(
      std::bind(&TrafficStateChanged, std::placeholders::_1, jni::make_global_ref(listener)));
  // PiMaps: the core's TomTom requests go to the persistent daily counter (TrafficManager.countRequests).
  static jclass const managerClass = jni::GetGlobalClassRef(env, "app/organicmaps/sdk/maplayer/traffic/TrafficManager");
  static jmethodID const onRequests = jni::GetStaticMethodID(env, managerClass, "onNativeRequests", "(I)V");
  g_framework->NativeFramework()->GetTrafficManager().SetRequestsCountedFn([](int n)
  {
    JNIEnv * e = jni::GetEnv();
    e->CallStaticVoidMethod(managerClass, onRequests, static_cast<jint>(n));
    jni::HandleJavaException(e);
  });
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_maplayer_traffic_TrafficState_nativeRemoveListener(JNIEnv * env,
                                                                                                   jclass clazz)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  g_framework->SetTrafficStateListener(TrafficManager::TrafficStateChangedFn());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_maplayer_traffic_TrafficState_nativeEnable(JNIEnv * env, jclass clazz)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  g_framework->EnableTraffic();
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_maplayer_traffic_TrafficState_nativeIsEnabled(JNIEnv * env,
                                                                                                  jclass clazz)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  return static_cast<jboolean>(g_framework->IsTrafficEnabled());
}

JNIEXPORT void JNICALL Java_app_organicmaps_sdk_maplayer_traffic_TrafficState_nativeDisable(JNIEnv * env, jclass clazz)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  g_framework->DisableTraffic();
}
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_maplayer_traffic_TrafficState_nativeSetApiKey(JNIEnv * env,
                                                                                               jclass clazz,
                                                                                               jstring key)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  g_framework->NativeFramework()->GetTrafficManager().SetApiKey(jni::ToNativeString(env, key));
}

// PiMaps: key left in settings.ini by older versions (removed from there), or "".
JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_maplayer_traffic_TrafficState_nativeTakeLegacyApiKey(JNIEnv * env,
                                                                                                        jclass)
{
  return jni::ToJavaString(env, TrafficManager::TakeLegacyApiKey());
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_maplayer_traffic_TrafficState_nativeGetApiKey(JNIEnv * env,
                                                                                                 jclass clazz)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  return jni::ToJavaString(env, g_framework->NativeFramework()->GetTrafficManager().GetApiKey());
}
// PiMaps: TomTom tile requests made today.
JNIEXPORT jint JNICALL Java_app_organicmaps_sdk_maplayer_traffic_TrafficState_nativeGetRequestsToday(JNIEnv *, jclass)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  return static_cast<jint>(g_framework->NativeFramework()->GetTrafficManager().GetRequestsToday());
}

JNIEXPORT jstring JNICALL Java_app_organicmaps_sdk_maplayer_traffic_TrafficState_nativeGetDiagnostics(JNIEnv * env,
                                                                                                      jclass clazz)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  return jni::ToJavaString(env, g_framework->NativeFramework()->GetTrafficManager().GetDiagnostics());
}

// PiMaps: "traffic only while navigating".
JNIEXPORT void JNICALL Java_app_organicmaps_sdk_maplayer_traffic_TrafficState_nativeSetOnlyInNavigation(
    JNIEnv *, jclass, jboolean onlyInNavigation)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  g_framework->NativeFramework()->GetTrafficManager().SetOnlyInNavigation(static_cast<bool>(onlyInNavigation));
}

JNIEXPORT jboolean JNICALL Java_app_organicmaps_sdk_maplayer_traffic_TrafficState_nativeIsOnlyInNavigation(JNIEnv *,
                                                                                                         jclass)
{
  CHECK(g_framework, ("Framework isn't created yet!"));
  return static_cast<jboolean>(g_framework->NativeFramework()->GetTrafficManager().IsOnlyInNavigation());
}
}  // extern "C"
