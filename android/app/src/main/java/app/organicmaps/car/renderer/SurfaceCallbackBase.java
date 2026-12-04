package app.organicmaps.car.renderer;

import android.graphics.Rect;
import androidx.annotation.CallSuper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.car.app.CarContext;
import androidx.car.app.SurfaceCallback;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.organicmaps.sdk.util.log.Logger;

public abstract class SurfaceCallbackBase implements SurfaceCallback
{
  // PiMaps: on wide car screens the host may report the whole map as visible even though the routing
  // cards cover its left part. During navigation keep the car and route in the free right-hand part.
  private static final float WIDE_SCREEN_RATIO = 1.7f;
  private static final float NAV_CARDS_FRACTION = 0.42f;
  @Nullable
  private static SurfaceCallbackBase sCurrent;
  @NonNull
  private Rect mStableArea = new Rect();

  @NonNull
  private final String TAG;

  @NonNull
  protected final CarContext mCarContext;

  @NonNull
  protected Rect mVisibleArea = new Rect();

  public SurfaceCallbackBase(@NonNull CarContext carContext)
  {
    TAG = getClass().getSimpleName();
    mCarContext = carContext;
  }

  @CallSuper
  @Override
  public void onVisibleAreaChanged(@NonNull Rect visibleArea)
  {
    Logger.d(TAG, "Visible area changed. visibleArea: " + visibleArea);
    mVisibleArea = visibleArea;
    sCurrent = this;
    applyVisibleRect();
  }

  /** PiMaps: re-apply the visible rect, e.g. when navigation starts or stops. */
  public static void refreshNavigationLayout()
  {
    if (sCurrent != null)
      sCurrent.applyVisibleRect();
  }

  private void applyVisibleRect()
  {
    UiThread.runLater(() -> {
      final Rect r = new Rect(!mVisibleArea.isEmpty() ? mVisibleArea : mStableArea);
      if (r.isEmpty())
        return;
      if (RoutingController.get().isNavigating() && r.width() > r.height() * WIDE_SCREEN_RATIO)
        r.left += Math.round(r.width() * NAV_CARDS_FRACTION);
      Framework.nativeSetVisibleRect(r.left, r.top, r.right, r.bottom);
    });
  }

  @CallSuper
  @Override
  public void onStableAreaChanged(@NonNull Rect stableArea)
  {
    Logger.d(TAG, "Stable area changed. stableArea: " + stableArea);
    mStableArea = stableArea;
    sCurrent = this;
    applyVisibleRect();
  }

  @Override
  public void onScroll(float distanceX, float distanceY)
  {
    Logger.d(TAG, "distanceX: " + distanceX + ", distanceY: " + distanceY);
    Map.onScroll(distanceX, distanceY);
  }

  @Override
  public void onFling(float velocityX, float velocityY)
  {
    Logger.d(TAG, "velocityX: " + velocityX + ", velocityY: " + velocityY);
    // TODO: Implement fling in the native code.
  }

  @Override
  public void onScale(float focusX, float focusY, float scaleFactor)
  {
    Logger.d(TAG, "focusX: " + focusX + ", focusY: " + focusY + ", scaleFactor: " + scaleFactor);
    float x = focusX;
    float y = focusY;

    if (!mVisibleArea.isEmpty())
    {
      // If a focal point value is negative, use the center point of the visible area.
      if (x < 0)
        x = mVisibleArea.centerX();
      if (y < 0)
        y = mVisibleArea.centerY();
    }

    final boolean animated = Float.compare(scaleFactor, 2f) == 0;

    Map.onScale(scaleFactor, x, y, animated);
  }
}
