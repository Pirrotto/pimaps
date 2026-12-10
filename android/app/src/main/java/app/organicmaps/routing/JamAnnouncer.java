package app.organicmaps.routing;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * PiMaps: which traffic jams have been announced in this trip, as road segments (keys from the core), so a jam is
 * recognised whatever the distances: inside a long jam the first slow stretch ahead moves with the car, and after a
 * re-plan the distances along the route start again. Plain Java (no Android): JamAnnouncerTest runs on the JVM.
 * <ul>
 *   <li>Not announced if more than {@link #SAME_JAM_SHARE} of its length is on a jam already announced.</li>
 *   <li>Not announced while the car is on a jam already announced.</li>
 *   <li>A jam already announced is announced again only if its delay grew by {@link #REGROW_SEC} or more.</li>
 *   <li>{@link #reset()} at a new trip, not at re-plans.</li>
 * </ul>
 */
public final class JamAnnouncer
{
  public static final double SAME_JAM_SHARE = 0.3;
  public static final double REGROW_SEC = 5 * 60;

  private static final class Announced
  {
    final Map<Long, Double> mSegments = new HashMap<>();
    double mDelaySec;
  }

  private final List<Announced> mAnnounced = new ArrayList<>();

  /**
   * @param keys the jam's segments
   * @param lengthsM their lengths (same order)
   * @param currentKey the segment the car is on
   * @param delaySec the jam's delay now
   */
  public boolean shouldAnnounce(long[] keys, double[] lengthsM, long currentKey, double delaySec)
  {
    for (Announced a : mAnnounced)
      if (a.mSegments.containsKey(currentKey))
        return false;
    final Announced same = sameJam(keys, lengthsM);
    return same == null || delaySec >= same.mDelaySec + REGROW_SEC;
  }

  /** The jam was announced: remembered (merged into the one it repeats, if any) with its delay. */
  public void announced(long[] keys, double[] lengthsM, double delaySec)
  {
    Announced a = sameJam(keys, lengthsM);
    if (a == null)
    {
      a = new Announced();
      mAnnounced.add(a);
    }
    for (int i = 0; i < keys.length; ++i)
      a.mSegments.put(keys[i], lengthsM[i]);
    a.mDelaySec = delaySec;
  }

  public void reset()
  {
    mAnnounced.clear();
  }

  private Announced sameJam(long[] keys, double[] lengthsM)
  {
    double total = 0;
    for (double l : lengthsM)
      total += l;
    if (total <= 0)
      return null;
    for (Announced a : mAnnounced)
    {
      double shared = 0;
      for (int i = 0; i < keys.length; ++i)
        if (a.mSegments.containsKey(keys[i]))
          shared += lengthsM[i];
      if (shared / total > SAME_JAM_SHARE)
        return a;
    }
    return null;
  }
}
