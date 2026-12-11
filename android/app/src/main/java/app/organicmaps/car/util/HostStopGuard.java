package app.organicmaps.car.util;

/**
 * PiMaps (Android Auto): whether the host's "stop navigation" is ignored. dev-41: a stop added with the Google
 * Assistant re-planned the route and restarted navigation; 77 ms after the new start the host stopped navigation and
 * the route was gone. A stop that comes this soon after the route changed is a side effect of the change, not the
 * driver's; later ones are kept (Android Auto must be able to stop navigation, e.g. when another navigation app
 * starts).
 * Plain Java (no Android): HostStopGuardTest runs on the JVM.
 */
public final class HostStopGuard
{
  public static final long WINDOW_MS = 2000;

  private HostStopGuard() {}

  /**
   * @param nowMs now (elapsed realtime)
   * @param routeChangeAtMs when navigation last started or was re-planned for a stop, negative if never
   */
  public static boolean ignore(long nowMs, long routeChangeAtMs)
  {
    if (routeChangeAtMs < 0)
      return false;
    final long since = nowMs - routeChangeAtMs;
    return since >= 0 && since < WINDOW_MS;
  }
}
