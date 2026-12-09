package app.organicmaps.car.util;

import static android.Manifest.permission.ACCESS_FINE_LOCATION;

import android.location.Location;
import androidx.annotation.NonNull;
import androidx.annotation.RequiresPermission;
import androidx.car.app.CarContext;
import androidx.car.app.hardware.CarHardwareManager;
import androidx.car.app.hardware.common.CarValue;
import androidx.car.app.hardware.common.OnCarDataAvailableListener;
import androidx.car.app.hardware.info.CarHardwareLocation;
import androidx.car.app.hardware.info.CarSensors;
import androidx.car.app.hardware.info.Compass;
import androidx.core.content.ContextCompat;
import app.organicmaps.MwmApplication;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.location.SensorListener;
import app.organicmaps.sdk.util.log.Logger;
import java.util.List;
import java.util.concurrent.Executor;

public class CarSensorsManager
{
  private static final String TAG = CarSensorsManager.class.getSimpleName();

  @NonNull
  private final CarContext mCarContext;
  @NonNull
  private final CarSensors mCarSensors;

  private boolean mIsCarCompassUsed = true;
  private boolean mIsCarLocationUsed = true;
  // PiMaps: the car's speed for tunnels.
  @NonNull
  private final PiMapsCarSpeed mCarSpeed;

  // PiMaps: one listener object each, so remove...() takes away exactly what add...() put in.
  // A new method reference (this::...) is a new object every time: removing it did nothing, and
  // after a stop/start of the car screen the car GPS was delivered twice.
  @NonNull
  private final OnCarDataAvailableListener<CarHardwareLocation> mCarLocationListener = this::onCarLocationDataAvailable;
  @NonNull
  private final OnCarDataAvailableListener<Compass> mCarCompassListener = this::onCarCompassDataAvailable;
  @NonNull
  private final SensorListener mPhoneCompassListener = this::onCompassUpdated;
  private boolean mCarLocationRegistered;
  private boolean mCarCompassRegistered;
  private boolean mPhoneCompassRegistered;
  // PiMaps: last car fix passed on, to drop the same fix delivered again.
  private long mLastCarFixTime = -1;
  private double mLastCarFixLat;
  private double mLastCarFixLon;

  public CarSensorsManager(@NonNull final CarContext context)
  {
    mCarContext = context;
    mCarSensors = mCarContext.getCarService(CarHardwareManager.class).getCarSensors();
    mCarSpeed = new PiMapsCarSpeed(context);
  }

  @RequiresPermission(ACCESS_FINE_LOCATION)
  public void onStart()
  {
    final Executor executor = ContextCompat.getMainExecutor(mCarContext);

    if (mIsCarCompassUsed)
    {
      if (!mCarCompassRegistered)
      {
        mCarSensors.addCompassListener(CarSensors.UPDATE_RATE_NORMAL, executor, mCarCompassListener);
        mCarCompassRegistered = true;
      }
    }
    else
      addPhoneCompass();

    if (!MwmApplication.from(mCarContext).getLocationHelper().isActive())
      MwmApplication.from(mCarContext).getLocationHelper().start();

    if (mIsCarLocationUsed && !mCarLocationRegistered)
    {
      mCarSensors.addCarHardwareLocationListener(CarSensors.UPDATE_RATE_FASTEST, executor, mCarLocationListener);
      mCarLocationRegistered = true;
    }
    mCarSpeed.onStart();
  }

  public void onStop()
  {
    mCarSpeed.onStop();
    removeCarCompass();
    removePhoneCompass();
    removeCarLocation();
  }

  private void addPhoneCompass()
  {
    if (mPhoneCompassRegistered)
      return;
    MwmApplication.from(mCarContext).getSensorHelper().addListener(mPhoneCompassListener);
    mPhoneCompassRegistered = true;
  }

  private void removePhoneCompass()
  {
    if (!mPhoneCompassRegistered)
      return;
    MwmApplication.from(mCarContext).getSensorHelper().removeListener(mPhoneCompassListener);
    mPhoneCompassRegistered = false;
  }

  private void removeCarCompass()
  {
    if (!mCarCompassRegistered)
      return;
    mCarSensors.removeCompassListener(mCarCompassListener);
    mCarCompassRegistered = false;
  }

  private void removeCarLocation()
  {
    if (!mCarLocationRegistered)
      return;
    mCarSensors.removeCarHardwareLocationListener(mCarLocationListener);
    mCarLocationRegistered = false;
  }

  private void onCarCompassDataAvailable(@NonNull final Compass compass)
  {
    final CarValue<List<Float>> data = compass.getOrientations();
    if (data.getStatus() == CarValue.STATUS_UNIMPLEMENTED)
      onCarCompassUnsupported();
    else if (data.getStatus() == CarValue.STATUS_SUCCESS)
    {
      final List<Float> orientations = compass.getOrientations().getValue();
      if (orientations == null)
        return;
      final float azimuth = orientations.get(0);
      Map.onCompassUpdated(Math.toRadians(azimuth), true);
    }
  }

  private void onCompassUpdated(double north)
  {
    Map.onCompassUpdated(north, true);
  }

  private void onCarLocationDataAvailable(@NonNull final CarHardwareLocation hardwareLocation)
  {
    final CarValue<Location> location = hardwareLocation.getLocation();
    if (location.getStatus() == CarValue.STATUS_UNIMPLEMENTED)
      onCarLocationUnsupported();
    else if (location.getStatus() == CarValue.STATUS_SUCCESS)
    {
      final Location loc = location.getValue();
      if (loc == null)
        return;
      // PiMaps: the same car fix again (same time and place) is not a new position.
      if (loc.getTime() == mLastCarFixTime && loc.getLatitude() == mLastCarFixLat
          && loc.getLongitude() == mLastCarFixLon)
        return;
      mLastCarFixTime = loc.getTime();
      mLastCarFixLat = loc.getLatitude();
      mLastCarFixLon = loc.getLongitude();
      MwmApplication.from(mCarContext).getLocationHelper().onLocationChanged(loc);
    }
  }

  private void onCarLocationUnsupported()
  {
    Logger.d(TAG);
    mIsCarLocationUsed = false;
    removeCarLocation();
  }

  private void onCarCompassUnsupported()
  {
    Logger.d(TAG);
    mIsCarCompassUsed = false;
    removeCarCompass();
    addPhoneCompass();
  }
}
