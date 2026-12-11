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
 *   <li>Not announced if it ends at most {@link #MERGE_GAP_M} along the route before a jam already announced: the
 *   queue grew back towards the car (dev-40: the same queue announced again 1 km earlier).</li>
 *   <li>Not announced while the car is on a jam already announced.</li>
 *   <li>A jam already announced is announced again only if its delay grew by {@link #REGROW_SEC} or more.</li>
 *   <li>{@link #reset()} at a new trip, not at re-plans.</li>
 * </ul>
 */
public final class JamAnnouncer
{
  public static final double SAME_JAM_SHARE = 0.3;
  public static final double REGROW_SEC = 5 * 60;
  public static final double MERGE_GAP_M = 500;

  /** How a jam matches one already announced: share of its length on it, and road between them (0 if shared). */
  public static final class Match
  {
    public final double share;
    public final double gapM;

    /** Which announced jam it matched (stable for the trip). */
    public final int jamId;

    Match(double share, double gapM, int jamId)
    {
      this.share = share;
      this.gapM = gapM;
      this.jamId = jamId;
    }
  }

  /** PiMaps: the share last logged for each announced jam (see matchWorthLogging). */
  public static final double LOG_SHARE_STEP = 0.10;
  private final Map<Integer, Double> mLoggedShare = new HashMap<>();
  private int mNextJamId;

  /**
   * PiMaps (dev-41: 14 lines in 3 minutes, one per 1% change): a match is logged the first time a jam is recognised,
   * then only when its share changes by at least LOG_SHARE_STEP or its delay grew.
   */
  public boolean matchWorthLogging(Match match, boolean delayGrew)
  {
    final Double last = mLoggedShare.get(match.jamId);
    if (last != null && !delayGrew && Math.abs(match.share - last) < LOG_SHARE_STEP - 1e-9)
      return false;
    mLoggedShare.put(match.jamId, match.share);
    return true;
  }

  private static final long[] NO_KEYS = new long[0];
  private static final double[] NO_LENGTHS = new double[0];
  private Match mLastMatch;

  private static final class Announced
  {
    final Map<Long, Double> mSegments = new HashMap<>();
    double mDelaySec;
    int mId;
  }

  private final List<Announced> mAnnounced = new ArrayList<>();

  /** As below, without the road after the jam. */
  public boolean shouldAnnounce(long[] keys, double[] lengthsM, long currentKey, double delaySec)
  {
    return shouldAnnounce(keys, lengthsM, NO_KEYS, NO_LENGTHS, currentKey, delaySec);
  }

  /**
   * @param keys the jam's segments
   * @param lengthsM their lengths (same order)
   * @param afterKeys the segments of the road after the jam's end, up to {@link #MERGE_GAP_M}
   * @param afterGapsM how far each of them starts after the jam's end (same order)
   * @param currentKey the segment the car is on
   * @param delaySec the jam's delay now
   */
  public boolean shouldAnnounce(long[] keys, double[] lengthsM, long[] afterKeys, double[] afterGapsM,
                                long currentKey, double delaySec)
  {
    mLastMatch = null;
    for (Announced a : mAnnounced)
      if (a.mSegments.containsKey(currentKey))
        return false;
    final Announced same = sameJam(keys, lengthsM, afterKeys, afterGapsM);
    return same == null || delaySec >= same.mDelaySec + REGROW_SEC;
  }

  /** How the jam last passed to shouldAnnounce matched an announced one, or null if it did not. */
  public Match lastMatch()
  {
    return mLastMatch;
  }

  /** As below, without the road after the jam. */
  public void announced(long[] keys, double[] lengthsM, double delaySec)
  {
    announced(keys, lengthsM, NO_KEYS, NO_LENGTHS, delaySec);
  }

  /** The jam was announced: remembered (merged into the one it repeats, if any) with its delay. */
  public void announced(long[] keys, double[] lengthsM, long[] afterKeys, double[] afterGapsM, double delaySec)
  {
    Announced a = sameJam(keys, lengthsM, afterKeys, afterGapsM);
    if (a == null)
    {
      a = new Announced();
      a.mId = mNextJamId++;
      mAnnounced.add(a);
    }
    for (int i = 0; i < keys.length; ++i)
      a.mSegments.put(keys[i], lengthsM[i]);
    a.mDelaySec = delaySec;
  }

  public void reset()
  {
    mAnnounced.clear();
    mLoggedShare.clear();
  }

  private Announced sameJam(long[] keys, double[] lengthsM, long[] afterKeys, double[] afterGapsM)
  {
    mLastMatch = null;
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
      final double share = shared / total;
      if (share > SAME_JAM_SHARE)
      {
        mLastMatch = new Match(share, 0, a.mId);
        return a;
      }
      // The jam ends just before this announced one: the same queue, grown towards the car.
      for (int i = 0; i < afterKeys.length && i < afterGapsM.length; ++i)
        if (afterGapsM[i] <= MERGE_GAP_M && a.mSegments.containsKey(afterKeys[i]))
        {
          mLastMatch = new Match(share, afterGapsM[i], a.mId);
          return a;
        }
    }
    return null;
  }
}
