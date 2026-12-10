package app.organicmaps.settings;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import androidx.appcompat.app.AlertDialog;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.maplayer.traffic.TrafficManager;
import app.organicmaps.sdk.util.log.Logger;
import app.organicmaps.util.Utils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * PiMaps: guided screen for the TomTom key. Without a key it shows three steps (create the free account, copy the
 * key, paste it) with a "Paste from clipboard" button. On save the key is trimmed, reduced to letters and digits
 * and tried with one flow tile at zoom 10 (around the current position, or Zurich without one); the result is told
 * in plain words. It also shows today's request count. Without a key the app works as usual.
 */
public final class PiMapsTomTomKeyDialog
{
  private static final String TAG = PiMapsTomTomKeyDialog.class.getSimpleName();
  private static final String REGISTER_URL = "https://developer.tomtom.com/user/register";
  private static final String ORBIS_URL = "https://api.tomtom.com/maps/orbis/traffic/flow/vector/tile/";
  private static final String LEGACY_URL = "https://api.tomtom.com/traffic/map/4/tile/flow/relative/";
  private static final double ZURICH_LAT = 47.3769;
  private static final double ZURICH_LON = 8.5417;
  private static final int TEST_ZOOM = 10;
  private static final int TIMEOUT_MS = 10000;

  /** Outcome of the test request. */
  enum TestResult
  {
    VALID,
    INVALID,
    QUOTA,
    NO_CONNECTION
  }

  private static final ExecutorService sExecutor = Executors.newSingleThreadExecutor();

  private PiMapsTomTomKeyDialog() {}

  /** Letters and digits only, after trimming: what a TomTom key is made of. */
  @NonNull
  static String sanitize(@Nullable CharSequence raw)
  {
    if (raw == null)
      return "";
    final StringBuilder sb = new StringBuilder();
    final String trimmed = raw.toString().trim();
    for (int i = 0; i < trimmed.length(); i++)
    {
      final char c = trimmed.charAt(i);
      if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9'))
        sb.append(c);
    }
    return sb.toString();
  }

  /** Shows the screen; {@code onChanged} runs on the main thread after the key was saved or removed. */
  public static void show(@NonNull Context context, @NonNull Runnable onChanged)
  {
    final View view = LayoutInflater.from(context).inflate(R.layout.pimaps_tomtom_key_dialog, null, false);
    final String current = TrafficManager.INSTANCE.getApiKey();
    final EditText input = view.findViewById(R.id.pimaps_key_input);
    final TextView result = view.findViewById(R.id.pimaps_key_result);
    final TextView requests = view.findViewById(R.id.pimaps_key_requests);
    view.findViewById(R.id.pimaps_key_steps).setVisibility(current.isEmpty() ? View.VISIBLE : View.GONE);
    input.setText(current);
    input.setSelection(input.getText().length());
    requests.setText(context.getString(R.string.pimaps_key_requests_today, TrafficManager.INSTANCE.getRequestsToday()));
    view.findViewById(R.id.pimaps_key_register).setOnClickListener(v -> Utils.openUrl(context, REGISTER_URL));
    view.findViewById(R.id.pimaps_key_paste).setOnClickListener(v -> {
      final ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
      final ClipData clip = cm == null ? null : cm.getPrimaryClip();
      if (clip == null || clip.getItemCount() == 0 || clip.getItemAt(0).coerceToText(context) == null)
      {
        showResult(result, context.getString(R.string.pimaps_key_clipboard_empty));
        return;
      }
      final String pasted = sanitize(clip.getItemAt(0).coerceToText(context));
      input.setText(pasted);
      input.setSelection(pasted.length());
    });

    final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(context)
                                                   .setTitle(R.string.pimaps_traffic_key_title)
                                                   .setView(view)
                                                   .setPositiveButton(R.string.save, null)
                                                   .setNegativeButton(R.string.cancel, null);
    if (!current.isEmpty())
      builder.setNeutralButton(R.string.pimaps_key_remove, (d, w) -> {
        TrafficManager.INSTANCE.setApiKey("");
        onChanged.run();
      });
    final AlertDialog dialog = builder.create();
    dialog.setOnShowListener(d -> {
      final Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
      save.setOnClickListener(v -> {
        final String key = sanitize(input.getText());
        input.setText(key);
        if (key.isEmpty())
        {
          showResult(result, context.getString(R.string.pimaps_key_empty));
          return;
        }
        save.setEnabled(false);
        showResult(result, context.getString(R.string.pimaps_key_testing));
        final double[] where = testPosition(context);
        final Handler main = new Handler(Looper.getMainLooper());
        sExecutor.execute(() -> {
          final TestResult r = test(key, where[0], where[1]);
          main.post(() -> {
            save.setEnabled(true);
            showResult(result, context.getString(messageFor(r)));
            // A valid key, or one that only ran out of quota today, is kept.
            if (r == TestResult.VALID || r == TestResult.QUOTA)
            {
              TrafficManager.INSTANCE.setApiKey(key);
              onChanged.run();
              if (r == TestResult.VALID)
                main.postDelayed(dialog::dismiss, 1200);
            }
            else if (r == TestResult.NO_CONNECTION)
            {
              // Cannot check now: keep it, TomTom will tell later.
              TrafficManager.INSTANCE.setApiKey(key);
              onChanged.run();
            }
          });
        });
      });
    });
    dialog.show();
  }

  private static void showResult(@NonNull TextView view, @NonNull String text)
  {
    view.setText(text);
    view.setVisibility(View.VISIBLE);
  }

  private static int messageFor(@NonNull TestResult r)
  {
    return switch (r)
    {
      case VALID -> R.string.pimaps_key_valid;
      case INVALID -> R.string.pimaps_key_invalid;
      case QUOTA -> R.string.pimaps_key_quota;
      case NO_CONNECTION -> R.string.pimaps_key_no_connection;
    };
  }

  /** Current position, or Zurich when none is known. */
  @NonNull
  private static double[] testPosition(@NonNull Context context)
  {
    try
    {
      final Location l = MwmApplication.from(context).getLocationHelper().getSavedLocation();
      if (l != null)
        return new double[] {l.getLatitude(), l.getLongitude()};
    }
    catch (Throwable e)
    {
      // No location helper yet.
    }
    return new double[] {ZURICH_LAT, ZURICH_LON};
  }

  /** One flow tile at zoom 10: the Orbis API first, then the older Traffic API v4 like the core does. */
  @WorkerThread
  @NonNull
  static TestResult test(@NonNull String key, double lat, double lon)
  {
    final int n = 1 << TEST_ZOOM;
    final int x = (int) Math.floor((lon + 180.0) / 360.0 * n);
    final double latRad = Math.toRadians(lat);
    final int y = (int) Math.floor((1.0 - Math.log(Math.tan(latRad) + 1.0 / Math.cos(latRad)) / Math.PI) / 2.0 * n);
    final String tile = TEST_ZOOM + "/" + x + "/" + y;
    try
    {
      final int orbis = request(ORBIS_URL + tile + "?apiVersion=2", key);
      if (orbis == 200)
        return TestResult.VALID;
      if (orbis == 429)
        return TestResult.QUOTA;
      final int legacy = request(LEGACY_URL + tile + ".pbf?key=" + key, null);
      if (legacy == 200)
        return TestResult.VALID;
      if (legacy == 429)
        return TestResult.QUOTA;
      Logger.i(TAG, "Key test: HTTP " + orbis + " / " + legacy);
      return TestResult.INVALID;
    }
    catch (IOException e)
    {
      Logger.i(TAG, "Key test: no connection (" + e.getClass().getSimpleName() + ")");
      return TestResult.NO_CONNECTION;
    }
  }

  @WorkerThread
  private static int request(@NonNull String url, @Nullable String headerKey) throws IOException
  {
    // PiMaps: a key test is a TomTom request too.
    TrafficManager.INSTANCE.countRequests(1);
    final HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
    try
    {
      c.setConnectTimeout(TIMEOUT_MS);
      c.setReadTimeout(TIMEOUT_MS);
      if (headerKey != null)
      {
        c.setRequestProperty("TomTom-Api-Key", headerKey);
        c.setRequestProperty("TomTom-Api-Version", "2");
      }
      return c.getResponseCode();
    }
    finally
    {
      c.disconnect();
    }
  }
}
