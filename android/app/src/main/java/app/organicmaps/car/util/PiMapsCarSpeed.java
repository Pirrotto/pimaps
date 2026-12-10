package app.organicmaps.car.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.car.app.CarContext;
import androidx.car.app.hardware.CarHardwareManager;
import androidx.car.app.hardware.common.CarValue;
import androidx.car.app.hardware.common.OnCarDataAvailableListener;
import androidx.car.app.hardware.info.Accelerometer;
import androidx.car.app.hardware.info.CarInfo;
import androidx.car.app.hardware.info.CarSensors;
import androidx.car.app.hardware.info.Gyroscope;
import androidx.car.app.hardware.info.Mileage;
import androidx.car.app.hardware.info.Speed;
import androidx.car.app.versioning.CarAppApiLevels;
import androidx.core.content.ContextCompat;
import app.organicmaps.MwmApplication;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.log.Logger;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * PiMaps: the car's own speed (wheel sensors) from Android Auto, for the arrow in tunnels where neither the car's
 * nor the phone's GPS sees the sky. It is passed to LocationHelper, which uses it while it is fresh.
 * Once per session it also writes to the log which other car sensors answer (odometer, gyroscope,
 * accelerometer), to know what a later turn detection in tunnels can count on. Availability depends on the car.
 */
public final class PiMapsCarSpeed
{
  private static final String TAG = PiMapsCarSpeed.class.getSimpleName();
  public static final String PERMISSION_SPEED = "com.google.android.gms.permission.CAR_SPEED";
  public static final String PERMISSION_MILEAGE = "com.google.android.gms.permission.CAR_MILEAGE";
  private static final String PREFS = "pimaps_car";
  private static final String KEY_ASKED = "speed_permission_asked";

  @NonNull
  private final CarContext mCarContext;
  @Nullable
  private CarInfo mCarInfo;
  @Nullable
  private CarSensors mCarSensors;
  private boolean mSpeedListening;
  private boolean mSpeedLogged;
  private boolean mSpeedValueLogged;
  private boolean mProbed;

  private final OnCarDataAvailableListener<Speed> mSpeedListener = this::onSpeed;
  private final OnCarDataAvailableListener<Mileage> mMileageProbe = this::onMileageProbe;
  private final OnCarDataAvailableListener<Gyroscope> mGyroProbe = this::onGyroscopeProbe;
  private final OnCarDataAvailableListener<Accelerometer> mAccelProbe = this::onAccelerometerProbe;

  /** The phone holds the car speed permission (it is granted on the phone, for Android Auto). */
  public static boolean isGranted(@NonNull Context context)
  {
    return ContextCompat.checkSelfPermission(context, PERMISSION_SPEED) == PackageManager.PERMISSION_GRANTED;
  }

  /** Ask again at the next Android Auto connection (never during navigation). */
  public static void askAgain(@NonNull Context context)
  {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ASKED, false).apply();
    Logger.i(TAG, "Car speed: permission will be asked at the next Android Auto connection");
  }

  public PiMapsCarSpeed(@NonNull CarContext carContext)
  {
    mCarContext = carContext;
  }

  public void onStart()
  {
    if (mCarContext.getCarAppApiLevel() < CarAppApiLevels.LEVEL_3)
    {
      Logger.i(TAG, "Car sensors: Android Auto API level " + mCarContext.getCarAppApiLevel() + ", no car speed");
      return;
    }
    try
    {
      final CarHardwareManager hardware = mCarContext.getCarService(CarHardwareManager.class);
      mCarInfo = hardware.getCarInfo();
      mCarSensors = hardware.getCarSensors();
    }
    catch (RuntimeException e)
    {
      Logger.w(TAG, "Car sensors: not available (" + e + ")");
      return;
    }
    if (granted(PERMISSION_SPEED))
      startSpeed();
    else
      askOnce();
    probe();
  }

  public void onStop()
  {
    final CarInfo info = mCarInfo;
    if (info != null && mSpeedListening)
    {
      info.removeSpeedListener(mSpeedListener);
      mSpeedListening = false;
    }
    stopProbes();
  }

  private boolean granted(@NonNull String permission)
  {
    return ContextCompat.checkSelfPermission(mCarContext, permission) == PackageManager.PERMISSION_GRANTED;
  }

  private void startSpeed()
  {
    final CarInfo info = mCarInfo;
    if (info == null || mSpeedListening)
      return;
    try
    {
      info.addSpeedListener(ContextCompat.getMainExecutor(mCarContext), mSpeedListener);
      mSpeedListening = true;
    }
    catch (SecurityException e)
    {
      Logger.w(TAG, "Car speed: permission refused (" + e.getMessage() + ")");
    }
  }

  /**
   * The speed permission is asked once, and never during navigation: Android Auto shows the request on the phone.
   */
  private void askOnce()
  {
    final SharedPreferences prefs = mCarContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    if (prefs.getBoolean(KEY_ASKED, false))
    {
      Logger.i(TAG, "Car speed: permission not granted (asked before)");
      return;
    }
    if (RoutingController.get().isNavigating())
    {
      Logger.i(TAG, "Car speed: permission not granted, asking after navigation");
      return;
    }
    Logger.i(TAG, "Car speed: asking for the permission");
    mCarContext.requestPermissions(Arrays.asList(PERMISSION_SPEED, PERMISSION_MILEAGE), (grantedList, rejected) -> {
      // PiMaps: "asked" only once there is an answer. On dev-34 the request was lost (no answer ever came)
      // and it was never shown again.
      prefs.edit().putBoolean(KEY_ASKED, true).apply();
      Logger.i(TAG, "Car speed permission: granted " + grantedList + ", refused " + rejected);
      if (grantedList.contains(PERMISSION_SPEED))
        startSpeed();
    });
  }

  private void onSpeed(@NonNull Speed speed)
  {
    final CarValue<Float> raw = speed.getRawSpeedMetersPerSecond();
    final CarValue<Float> display = speed.getDisplaySpeedMetersPerSecond();
    if (!mSpeedLogged)
    {
      mSpeedLogged = true;
      Logger.i(TAG, "Car speed: raw " + status(raw.getStatus()) + ", display " + status(display.getStatus()));
    }
    // PiMaps: the raw wheel speed is best. dev-35 on the Octavia: raw "not provided by this car", so the speed
    // shown on the dashboard is the fallback (a few % above the real speed on most cars).
    Float value = raw.getStatus() == CarValue.STATUS_SUCCESS ? raw.getValue() : null;
    if (value == null && display.getStatus() == CarValue.STATUS_SUCCESS)
      value = display.getValue();
    if (value != null && value >= 0f)
    {
      if (!mSpeedValueLogged)
      {
        mSpeedValueLogged = true;
        Logger.i(TAG, "Car speed: first value received ("
                          + (raw.getStatus() == CarValue.STATUS_SUCCESS ? "raw" : "display") + ")");
      }
      MwmApplication.from(mCarContext).getLocationHelper().setCarSpeed(value);
    }
  }

  /** One reading of each sensor, logged with its status, then the listener is removed. */
  private void probe()
  {
    if (mProbed)
      return;
    mProbed = true;
    final Executor executor = ContextCompat.getMainExecutor(mCarContext);
    try
    {
      if (mCarInfo != null && granted(PERMISSION_MILEAGE))
        mCarInfo.addMileageListener(executor, mMileageProbe);
      else
        Logger.i(TAG, "Car odometer: permission not granted");
      if (mCarSensors != null)
      {
        mCarSensors.addGyroscopeListener(CarSensors.UPDATE_RATE_NORMAL, executor, mGyroProbe);
        mCarSensors.addAccelerometerListener(CarSensors.UPDATE_RATE_NORMAL, executor, mAccelProbe);
      }
    }
    catch (RuntimeException e)
    {
      Logger.w(TAG, "Car sensors probe failed: " + e);
    }
  }

  private void stopProbes()
  {
    try
    {
      if (mCarInfo != null)
        mCarInfo.removeMileageListener(mMileageProbe);
      if (mCarSensors != null)
      {
        mCarSensors.removeGyroscopeListener(mGyroProbe);
        mCarSensors.removeAccelerometerListener(mAccelProbe);
      }
    }
    catch (RuntimeException e)
    {
      Logger.w(TAG, "Car sensors probe stop failed: " + e);
    }
  }

  private void onMileageProbe(@NonNull Mileage mileage)
  {
    Logger.i(TAG, "Car odometer: " + status(mileage.getOdometerMeters().getStatus()));
    if (mCarInfo != null)
      mCarInfo.removeMileageListener(mMileageProbe);
  }

  private void onGyroscopeProbe(@NonNull Gyroscope gyroscope)
  {
    final CarValue<List<Float>> v = gyroscope.getRotations();
    Logger.i(TAG, "Car gyroscope: " + status(v.getStatus()) + values(v));
    if (mCarSensors != null)
      mCarSensors.removeGyroscopeListener(mGyroProbe);
  }

  private void onAccelerometerProbe(@NonNull Accelerometer accelerometer)
  {
    final CarValue<List<Float>> v = accelerometer.getForces();
    Logger.i(TAG, "Car accelerometer: " + status(v.getStatus()) + values(v));
    if (mCarSensors != null)
      mCarSensors.removeAccelerometerListener(mAccelProbe);
  }

  @NonNull
  private static String values(@NonNull CarValue<List<Float>> v)
  {
    final List<Float> list = v.getValue();
    return v.getStatus() == CarValue.STATUS_SUCCESS ? " (" + (list == null ? Collections.emptyList() : list).size()
                                                          + " axes)"
                                                    : "";
  }

  @NonNull
  private static String status(int status)
  {
    switch (status)
    {
    case CarValue.STATUS_SUCCESS: return "available";
    case CarValue.STATUS_UNIMPLEMENTED: return "not provided by this car";
    case CarValue.STATUS_UNAVAILABLE: return "temporarily unavailable";
    case CarValue.STATUS_UNKNOWN: return "unknown";
    default: return "status " + status;
    }
  }
}
