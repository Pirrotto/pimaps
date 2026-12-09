package app.organicmaps.sdk.util.log;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PiMaps: removes personal data from log text before it is written to the log file and again when the logs are
 * exported (logcat included). Positions become "[pos]", keys and secrets "***", personal texts "[testo]", IP and
 * MAC addresses "[ip]". Accuracy, speed, bearing, altitude and timestamps stay: they are needed for debugging.
 * <p>
 * Plain Java on purpose (no Android classes), so it is tested on the JVM by LogSanitizerTest.
 */
public final class LogSanitizer
{
  private static final String POS = "[pos]";
  private static final String SECRET = "***";
  private static final String TEXT = "[testo]";
  private static final String IP = "[ip]";

  private static final class Rule
  {
    final Pattern pattern;
    final String replacement;

    Rule(String regex, String replacement)
    {
      this.pattern = Pattern.compile(regex);
      this.replacement = replacement;
    }
  }

  private static final String NUM = "-?\\d{1,3}\\.\\d+";
  private static final String NUM3 = "-?\\d{1,3}\\.\\d{3,}";

  private static final Rule[] RULES = {
      // ---- keys and secrets
      // Header lines: everything after the name is the secret.
      new Rule("(?i)\\b(TomTom-Api-Key|Authorization|Proxy-Authorization|Set-Cookie|Cookie)(\\s*[:=]\\s*)[^\\n]+",
               "$1$2" + SECRET),
      new Rule("(?i)\\bBearer\\s+[A-Za-z0-9._~+/-]+=*", "Bearer " + SECRET),
      // JSON fields.
      new Rule("(?i)(\"(?:access_token|refresh_token|id_token|token|api_key|apikey|key|code|client_secret|password)"
                   + "\"\\s*:\\s*\")[^\"]*\"",
               "$1" + SECRET + "\""),
      // URL and form parameters, "name=value" pairs.
      new Rule("(?i)\\b(key|api_key|apikey|access_token|refresh_token|id_token|token|oauth_token|oauth_verifier"
                   + "|code|client_secret|password|secret)=([^&\\s\"',;)\\]]+)",
               "$1=" + SECRET),

      // ---- personal texts (also removed at the source where the app or the core logs them)
      new Rule("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}", TEXT),
      // Core debug fields ("RoadNameInfo { m_name = Via Roma, m_destination = Centro }"): value up to the next "," or
      // "}"; an empty field stays empty.
      new Rule("\\b(m_(?:name|ref|junction_ref|destination_ref|destination|street|house(?:number)?|address|title))"
                   + "(\\s*=\\s*)(?=[^\\s,}])[^,}]+?(\\s*)(?=[,}]|$)",
               "$1$2" + TEXT + "$3"),
      new Rule("(?i)\\b(query|search query|address|title|bookmark|bookmarks|destination|display_name|user ?name"
                   + "|username|user|email|(?<!router )(?<!Flavor )(?<!type )name)(\\s*[:=]\\s*)(\"[^\"]*\"|'[^']*'|[^,;)\\[\\]\\n]+)",
               "$1$2" + TEXT),

      // ---- IP and MAC addresses (before positions: "192.168.1.20" is not a coordinate)
      new Rule("(?i)\\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\\b", IP),
      new Rule("\\b(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\b", IP),
      new Rule("(?i)\\b(?:[0-9a-f]{1,4}:){7}[0-9a-f]{1,4}\\b", IP),
      new Rule("(?i)\\b(?:[0-9a-f]{1,4}:){1,6}:(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4})*)?\\b(?![:.\\w])", IP),

      // ---- positions
      // Map tile coordinates in URLs ("/tile/13/4293/2868", "/{z}/{x}/{y}.pbf"): x and y locate a ~3 km area; the zoom
      // stays for debugging.
      new Rule("(https?://[^\\s?#\"']*/)(\\d{1,2})/\\d+/\\d+(?=[./?#\\s\"']|$)", "$1$2/x/y"),
      // Android Location.toString(): "Location[gps 47.123456,8.123456 hAcc=...": keep provider and the rest.
      new Rule("(Location\\[\\S+ )" + NUM + "\\s*,\\s*" + NUM, "$1" + POS),
      // "lat=47.1, lon=8.5" (any number of decimals) as one position.
      new Rule("(?i)\\blat(?:itude)?\\s*[=:]\\s*" + NUM + "\\s*[,;]?\\s*(?:lon|lng|longitude)\\s*[=:]\\s*" + NUM, POS),
      new Rule("(?i)\\b(lat|latitude|lon|lng|longitude)(\\s*[=:]\\s*)" + NUM3, "$1$2" + POS),
      // "lat 47.3769" with spaces only.
      new Rule("(?i)\\b(lat|latitude|lon|lng|longitude)(\\s+)" + NUM3, "$1$2" + POS),
      // Google directions parameters: "!3d47.3769!4d8.5417".
      new Rule("!\\d+d" + NUM3, "!" + POS),
      // Any pair of decimals with 3+ digits: "47.1234, 8.5678", "(x, y)", "LatLon(…)", PointD, mercator.
      new Rule(NUM3 + "\\s*[,; ]\\s*" + NUM3, POS),
  };

  private LogSanitizer() {}

  /** The same text without positions, secrets, personal texts and addresses. Null stays null. */
  public static String clean(String text)
  {
    if (text == null || text.isEmpty())
      return text;
    String result = text;
    for (Rule rule : RULES)
    {
      final Matcher m = rule.pattern.matcher(result);
      if (m.find())
        result = m.replaceAll(rule.replacement);
    }
    return result;
  }
}
