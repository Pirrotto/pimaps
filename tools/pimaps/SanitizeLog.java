import app.organicmaps.sdk.util.log.LogSanitizer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * PiMaps: writes a log file cleaned by LogSanitizer (positions, keys, tile coordinates), for CI artifacts.
 * Usage: java -cp <classes> SanitizeLog <in> <out>
 */
public final class SanitizeLog
{
  public static void main(String[] args) throws Exception
  {
    final String text = new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8);
    Files.write(Paths.get(args[1]), LogSanitizer.clean(text).getBytes(StandardCharsets.UTF_8));
  }
}
