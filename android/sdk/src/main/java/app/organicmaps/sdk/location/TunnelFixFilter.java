package app.organicmaps.sdk.location;

/**
 * PiMaps (tunnels): whether a fix from another source than the last good one may be used near or inside a tunnel.
 * Plain Java (no Android): TunnelFixFilterTest runs on the JVM.
 * <p>
 * dev-40, in a tunnel queue at 16 km/h: the car GPS got a bit worse (14 m), so fused fixes of 52-72 m saying
 * 26-32 m/s were taken (a false re-plan); then a fused fix of 1 m but with no usable direction ended the estimate,
 * and 400-500 m fixes followed (a second re-plan).
 */
public final class TunnelFixFilter
{
  /** The last good fix (this precise or better) decides which source is trusted near a tunnel. */
  public static final float GOOD_ACCURACY_M = 10f;
  /** ...for this long. */
  public static final long GOOD_FIX_MAX_AGE_MS = 60_000;
  /** Speed of the fix against the car's own: this far off, or this share. */
  public static final float SPEED_TOLERANCE_MPS = 5f;
  public static final float SPEED_TOLERANCE_SHARE = 0.3f;
  /** A fix that ends an estimate must know its direction this well. */
  public static final float MAX_BEARING_ACCURACY_DEG = 90f;

  private TunnelFixFilter() {}

  /**
   * @param carSpeedMps the car's own speed when fresh, otherwise negative (then speed is not checked)
   */
  public static boolean speedCoherent(boolean hasSpeed, float speedMps, float carSpeedMps)
  {
    if (carSpeedMps < 0)
      return true;
    if (!hasSpeed)
      return false;
    return Math.abs(speedMps - carSpeedMps) <= Math.max(SPEED_TOLERANCE_MPS, SPEED_TOLERANCE_SHARE * carSpeedMps);
  }

  /** A fix of another source than the last good one, near or in a tunnel: precise and with a plausible speed. */
  public static boolean acceptOtherSource(float accuracyM, boolean hasSpeed, float speedMps, float carSpeedMps)
  {
    return accuracyM <= GOOD_ACCURACY_M && speedCoherent(hasSpeed, speedMps, carSpeedMps);
  }

  /** During an estimate, a fix of another source ends it only with a known direction and a plausible speed. */
  public static boolean closesEstimate(boolean hasBearingAccuracy, float bearingAccuracyDeg, boolean hasSpeed,
                                       float speedMps, float carSpeedMps)
  {
    return hasBearingAccuracy && bearingAccuracyDeg < MAX_BEARING_ACCURACY_DEG
        && speedCoherent(hasSpeed, speedMps, carSpeedMps);
  }
}
