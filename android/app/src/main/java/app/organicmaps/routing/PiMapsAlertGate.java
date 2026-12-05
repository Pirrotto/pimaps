package app.organicmaps.routing;

import android.os.SystemClock;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import app.organicmaps.sdk.sound.TtsPlayer;
import app.organicmaps.sdk.util.log.Logger;

/**
 * PiMaps: one place that decides which driving alerts get spoken, shared by the phone and Android Auto, so the driver
 * hears one message at a time and only the ones that matter. Turn instructions are not routed through here.
 * <p>
 * Order: road closed, accident, traffic jam, speed limit, everything else. A message waits at least
 * {@link #MIN_GAP_MS} after the previous one unless it is more important than it.
 */
public final class PiMapsAlertGate
{
  private static final String TAG = PiMapsAlertGate.class.getSimpleName();

  public static final int PRIORITY_CLOSED = 4;
  public static final int PRIORITY_ACCIDENT = 3;
  public static final int PRIORITY_JAM = 2;
  public static final int PRIORITY_SPEED = 1;
  public static final int PRIORITY_OTHER = 0;

  private static final long MIN_GAP_MS = 20_000;

  private static long sLastSpokenMs = -MIN_GAP_MS;
  private static int sLastPriority = -1;

  private PiMapsAlertGate() {}

  /** Speaks {@code text} if allowed now; returns whether it was spoken. */
  @MainThread
  public static boolean speak(@NonNull String text, int priority)
  {
    final long now = SystemClock.elapsedRealtime();
    if (now - sLastSpokenMs < MIN_GAP_MS && priority <= sLastPriority)
    {
      Logger.d(TAG, "Held back (priority " + priority + "): " + text);
      return false;
    }
    sLastSpokenMs = now;
    sLastPriority = priority;
    TtsPlayer.INSTANCE.playTurnNotifications(new String[] {text});
    return true;
  }

  /** Priority of an incident kind. */
  public static int priorityOf(int kind)
  {
    switch (kind)
    {
    case PiMapsIncidents.KIND_CLOSED: return PRIORITY_CLOSED;
    case PiMapsIncidents.KIND_ACCIDENT: return PRIORITY_ACCIDENT;
    case PiMapsIncidents.KIND_JAM: return PRIORITY_JAM;
    default: return PRIORITY_OTHER;
    }
  }

  /**
   * Whether an incident is worth interrupting the driver for. Closures, accidents and jams always are; the user's own
   * reports are, because they were made on purpose; minor hazards and roadworks from TomTom stay on the map only.
   * Police and cameras are decided by the caller (country rules and setting).
   */
  public static boolean isImportant(@NonNull PiMapsIncidents.Incident inc)
  {
    if (inc.mine)
      return true;
    switch (inc.kind)
    {
    case PiMapsIncidents.KIND_CLOSED:
    case PiMapsIncidents.KIND_ACCIDENT:
    case PiMapsIncidents.KIND_JAM:
    case PiMapsIncidents.KIND_POLICE:
    case PiMapsIncidents.KIND_CAMERA: return true;
    default: return false;
    }
  }
}
