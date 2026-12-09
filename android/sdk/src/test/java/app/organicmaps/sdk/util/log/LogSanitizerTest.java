package app.organicmaps.sdk.util.log;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * PiMaps: JVM test for {@link LogSanitizer}, run by the "Quick Java/resources check" workflow with plain javac/java
 * (no JUnit needed): {@code java app.organicmaps.sdk.util.log.LogSanitizerTest}. Exit code 1 on failure.
 * <p>
 * The lines copy the format of real CoMaps/PiMaps log lines; positions, keys, names and addresses are invented.
 */
public final class LogSanitizerTest
{
  /** A raw line, the fragments that must be gone after cleaning and the ones that must stay. */
  private static final class Case
  {
    final String raw;
    final String[] gone;
    final String[] kept;

    Case(String raw, String[] gone, String[] kept)
    {
      this.raw = raw;
      this.gone = gone;
      this.kept = kept;
    }
  }

  private static String[] of(String... values)
  {
    return values;
  }

  static final List<Case> CASES = new ArrayList<>();
  static
  {
    // LocationHelper onLocationChanged (Android Location.toString).
    CASES.add(new Case("12-05 19:59:11.243 (main) D/LocationState: LocationHelper.java:235 onLocationChanged(): provider"
                           + " = GoogleFusedLocationProvider location = Location[Car-GPS 46.512345,7.654321 hAcc=2.44"
                           + " et=+13h25m27s832ms alt=489.0 vel=8.9800005 bear=3.4]",
                       of("46.512345", "7.654321"),
                       of("Location[Car-GPS [pos]", "hAcc=2.44", "alt=489.0", "vel=8.9800005", "bear=3.4",
                          "19:59:11.243")));
    CASES.add(new Case("12-05 19:59:11.250 (main) D/LocationState: LocationHelper.java:248 onLocationChanged(): Rejected"
                           + " exact duplicate: Location[fused 46.5123,7.6543 hAcc=200.0 et=+1h2m3s alt=0.0 vel=0.0]",
                       of("46.5123", "7.6543"), of("hAcc=200.0", "Rejected exact duplicate")));
    // Tunnel estimate.
    CASES.add(new Case("12-05 20:03:12.010 (main) I/LocationHelper: LocationHelper.java:330 onTunnelTick(): Tunnel"
                           + " estimate: lat=46.501122, lon=7.661987 step 22.5 m, speed 22.2 m/s, limit 1400 m",
                       of("46.501122", "7.661987"), of("[pos]", "speed 22.2 m/s", "step 22.5 m", "limit 1400 m")));
    // Core route checkpoints (ms::LatLon) and mercator points.
    CASES.add(new Case("12-05 20:19:10.012 (Thread-7) I/OMcore: routing/async_router.cpp:324 CalculateRoute(): Calculating"
                           + " the route of direct length 60.6861 m. checkpoints: Checkpoints(ms::LatLon(46.418728,"
                           + " 7.3925988); ms::LatLon(46.4189296, 7.39185021); passed: 0)",
                       of("46.418728", "7.3925988", "46.4189296", "7.39185021"), of("60.6861 m", "passed: 0")));
    CASES.add(new Case("12-05 20:19:10.300 (Thread-7) D/OMcore: routing/routing_session.cpp:512 MarkDrivenClosures():"
                           + " PiMaps: closure driven through at (7.65432101, 52.1234567) seg 12",
                       of("7.65432101", "52.1234567"), of("seg 12")));
    // TomTom traffic tiles: tile coordinates go, the zoom stays.
    CASES.add(new Case("12-09 07:01:46.466 (Thread-8) D/HttpClient: HttpClient.java:67 run(): Connecting to"
                           + " https://api.tomtom.com/maps/orbis/traffic/flow/vector/tile/13/4293/2868?apiVersion=2",
                       of("4293", "2868"), of("/tile/13/x/y?apiVersion=2", "HttpClient.java:67")));
    CASES.add(new Case("12-09 07:01:47.000 (Thread-8) D/HttpClient: Received HTTP 200 for request ="
                           + " https://tiles.example.org/vector/12/2145/1433.pbf",
                       of("2145", "1433"), of("/vector/12/x/y.pbf", "HTTP 200")));
    // TrafficManager with the TomTom key in a URL and a header.
    CASES.add(new Case("12-05 20:21:12.400 (Thread-9) D/HttpClient: HttpClient.java:99 run(): Connecting to"
                           + " https://api.tomtom.com/traffic/flow/tile/10/535/360?key=AbCdEf123456GhIj&apiVersion=1",
                       of("AbCdEf123456GhIj"), of("key=***", "apiVersion=1", "api.tomtom.com")));
    CASES.add(new Case("12-05 20:21:12.401 (Thread-9) D/TrafficManager: traffic_manager.cpp:410 RequestTile(): header"
                           + " TomTom-Api-Key: AbCdEf123456GhIj",
                       of("AbCdEf123456GhIj"), of("TomTom-Api-Key: ***")));
    // PiMapsIncidents around the user.
    CASES.add(new Case("12-05 20:03:00.166 (pool-5-thread-1) I/PiMapsIncidents: PiMapsIncidents.java:366 fetchTomTom():"
                           + " TomTom incidents: 80 around 46.5011;7.6619 radius 25 km",
                       of("46.5011", "7.6619"), of("TomTom incidents: 80", "radius 25 km")));
    // Google directions request with cookies.
    CASES.add(new Case("12-05 20:05:00.100 (pool-7-thread-1) D/PiMapsGoogleTraffic: request"
                           + " /maps/preview/directions?pb=!1m4!3m2!3d46.5011!4d7.6619!1m4!3m2!3d46.4189!4d7.3918"
                           + " Cookie: SOCS=CAESHAgBEhIaAB; NID=511=abcdef",
                       of("46.5011", "7.6619", "46.4189", "7.3918", "NID=511", "CAESHAgBEhIaAB"),
                       of("/maps/preview/directions", "Cookie: ***")));
    // Search query and result name.
    CASES.add(new Case("12-05 20:10:00.000 (main) D/OMcore: search/processor.cpp:239 SetQuery(): query: via roma 12"
                           + " isCategorial: 0",
                       of("via roma 12"), of("query: [testo]")));
    CASES.add(new Case("12-05 20:10:01.000 (main) I/RoutingController: destination = \"Casa della Nonna\", 12 km",
                       of("Casa della Nonna"), of("destination = [testo]", "12 km")));
    // OSM login: user, email and OAuth code/token.
    CASES.add(new Case("12-05 20:12:00.000 (main) I/OsmOAuth: login ok user=mario.rossi email: mario.rossi@example.org"
                           + " redirect pimaps://oauth2/osm/callback?code=XyZ987abc&state=1",
                       of("mario.rossi@example.org", "XyZ987abc", "user=mario.rossi"),
                       of("code=***", "pimaps://oauth2/osm/callback")));
    CASES.add(new Case("12-05 20:12:01.000 (Thread-3) D/OMcore: editor/server_api.cpp:80 Token(): {\"access_token\":"
                           + "\"tok_123456789\",\"token_type\":\"Bearer\"} Authorization: Bearer tok_123456789",
                       of("tok_123456789"), of("\"access_token\":\"***\"", "Authorization: ***")));
    // Network: IP and MAC addresses.
    CASES.add(new Case("12-05 20:21:22.700 I/ConnectivityService( 812): LinkAddresses: [ 192.168.1.37/24"
                           + " fe80::1c2d:3eff:fe4f:5a6b/64 ] Wifi bssid 3c:84:6a:12:34:56",
                       of("192.168.1.37", "fe80::1c2d:3eff:fe4f:5a6b", "3c:84:6a:12:34:56"), of("LinkAddresses")));
    // Core road name info from route debug output.
    CASES.add(new Case("12-06 14:03:12.000 (Thread-7) D/OMcore: RoadNameInfo { m_name = Radackerstrasse, m_ref = ,"
                           + " m_junction_ref = 3, m_destination_ref = , m_destination = Zürich-Altstetten, m_isLink = 0 }",
                       of("Radackerstrasse", "Zürich-Altstetten"), of("m_isLink = 0", "m_ref = ,")));
    CASES.add(new Case("12-06 14:03:12.100 (Thread-7) D/OMcore: Point (8.5416940, 54.1234567) lat 47.3769",
                       of("8.5416940", "54.1234567", "47.3769"), of("Point")));
    CASES.add(new Case("12-06 14:03:12.200 (main) I/LocationHelper: onLocationChanged location = Location[fused"
                           + " 47.376912,8.541694 hAcc=12.5 et=+1d2h vel=13.2]",
                       of("47.376912", "8.541694"), of("hAcc=12.5", "vel=13.2")));
    // Bookmark name.
    CASES.add(new Case("12-05 20:30:00.000 (main) E/BookmarksSharingHelper: Failed to share bookmark: \"Studio dentista\""
                           + ", error code: 3",
                       of("Studio dentista"), of("error code: 3")));
  }

  /** Lines that must come out unchanged: nothing personal in them. */
  static final String[] UNCHANGED = {
      "12-05 20:21:12.245 (main) D/TrafficManager: TrafficManager.java:162 onTrafficStateChanged(): current state ="
          + " DISABLED new value = ENABLED",
      "12-05 20:03:35.745 (main) I/PiMapsIncidents: PiMapsIncidents.java:611 checkAhead(): Incident alert: Attenzione:"
          + " Strada chiusa tra 800 metri",
      "12-05 19:59:11.243 (main) D/LocationState: vel=8.9800005 bear=3.4 hAcc=2.44 vAcc=1.123 sAcc=0.456 alt=489.0",
      // Technical names that help debugging stay.
      "12-06 13:51:28.092 (Thread-7) I/OMcore: routing/async_router.cpp:324 CalculateRoute(): passed: 0 router name:"
          + " vehicle",
      "12-06 13:35:31.917 (main) I/OMcore: platform/platform.cpp:12 Initialize(): Flavor name: web",
      "12-06 13:35:31.918 (main) I/OMcore: platform/platform.cpp:13 Initialize(): Build type name: beta",
  };

  /** A short simulated navigation (invented data), as it would be written to the log file: 20 lines. */
  static String[] simulatedNavigationLog()
  {
    return new String[] {
        "12-06 08:00:00.100 (main) I/RoutingController: destination = \"Via Esempio 7, Paese\", searching route",
        "12-06 08:00:00.120 (main) D/OMcore: search/processor.cpp:239 SetQuery(): query: via esempio 7 isCategorial: 0",
        "12-06 08:00:01.000 (Thread-7) I/OMcore: routing/async_router.cpp:324 CalculateRoute(): Calculating the route of"
            + " direct length 4211.5 m. checkpoints: Checkpoints(ms::LatLon(46.100123, 7.200456); ms::LatLon(46.130789,"
            + " 7.240112); passed: 0)",
        "12-06 08:00:01.900 (Thread-7) I/OMcore: routing/async_router.cpp:402 operator()(): Route found, length 5.3 km",
        "12-06 08:00:02.000 (main) I/RoutingController: Navigation started",
        "12-06 08:00:02.500 (Thread-9) D/HttpClient: HttpClient.java:99 run(): Connecting to"
            + " https://api.tomtom.com/traffic/map/4/tile/flow/relative/10/533/362.pbf?key=Zz9Yy8Xx7Ww6Vv5",
        "12-06 08:00:02.510 (Thread-9) D/TrafficManager: header TomTom-Api-Key: Zz9Yy8Xx7Ww6Vv5",
        "12-06 08:00:03.000 (main) D/LocationState: LocationHelper.java:235 onLocationChanged(): provider ="
            + " GoogleFusedLocationProvider location = Location[gps 46.100150,7.200480 hAcc=3.9 et=+1h0m1s alt=612.0"
            + " vel=8.4 bear=41.0]",
        "12-06 08:00:04.000 (main) D/LocationState: LocationHelper.java:235 onLocationChanged(): provider ="
            + " GoogleFusedLocationProvider location = Location[gps 46.100210,7.200560 hAcc=3.8 et=+1h0m2s alt=612.5"
            + " vel=9.1 bear=42.3]",
        "12-06 08:00:05.200 (pool-7-thread-1) D/PiMapsGoogleTraffic: request /maps/preview/directions?pb=!3m2"
            + "!3d46.1002!4d7.2006!3m2!3d46.1308!4d7.2401 Cookie: SOCS=CAESHAgBEhIaAB; NID=999=demo",
        "12-06 08:00:05.900 (pool-7-thread-1) I/PiMapsGoogleTraffic: HTTP 200, 14 spans, delay 120 s",
        "12-06 08:00:06.000 (pool-5-thread-1) I/PiMapsIncidents: fetchTomTom(): TomTom incidents: 3 around"
            + " 46.1002;7.2006 radius 25 km",
        "12-06 08:01:10.000 (main) I/LocationHelper: onTunnelTick(): Tunnel estimate: lat=46.112345, lon=7.215678"
            + " step 22.5 m, speed 20.1 m/s, limit 900 m",
        "12-06 08:01:40.000 (main) I/LocationHelper: Tunnel estimate ended after 880 m",
        "12-06 08:02:00.000 (Thread-7) D/OMcore: routing/routing_session.cpp:512 MarkDrivenClosures(): PiMaps: closure"
            + " driven through at (7.22001234, 54.1100123) seg 41",
        "12-06 08:03:00.000 I/ConnectivityService( 812): LinkAddresses: [ 10.0.0.23/24 ] gateway 10.0.0.1",
        "12-06 08:04:00.000 (main) I/PiMapsArrivalWatch: 140 m left, slow for 20 s: arrived",
        "12-06 08:04:00.050 (main) I/PiMapsAlertGate: speak (priority 3): Sei arrivato!",
        "12-06 08:04:01.000 (main) E/BookmarksSharingHelper: Failed to share bookmark: \"Casa\", error code: 3",
        "12-06 08:04:02.000 (main) I/OsmOAuth: user=demo.utente email: demo@example.org token=abc123def456",
    };
  }

  public static void main(String[] args)
  {
    if (args.length > 0 && args[0].equals("--demo"))
    {
      for (String line : simulatedNavigationLog())
        System.out.println(LogSanitizer.clean(line));
      return;
    }
    int failures = 0;
    for (Case c : CASES)
    {
      final String out = LogSanitizer.clean(c.raw);
      for (String g : c.gone)
        if (out.contains(g))
        {
          System.out.println("LEFT \"" + g + "\" in: " + out);
          failures++;
        }
      for (String k : c.kept)
        if (!out.contains(k))
        {
          System.out.println("LOST \"" + k + "\" in: " + out);
          failures++;
        }
    }
    for (String line : UNCHANGED)
    {
      final String out = LogSanitizer.clean(line);
      if (!out.equals(line))
      {
        System.out.println("CHANGED: " + line + "\n     -> " + out);
        failures++;
      }
    }
    // No coordinate pair with 3+ decimals may survive anywhere.
    final Pattern pair = Pattern.compile("\\d+\\.\\d{3,}\\s*[,; ]\\s*-?\\d+\\.\\d{3,}");
    for (Case c : CASES)
      if (pair.matcher(LogSanitizer.clean(c.raw)).find())
      {
        System.out.println("PAIR LEFT in: " + LogSanitizer.clean(c.raw));
        failures++;
      }
    if (args.length > 0 && args[0].equals("--print"))
      for (Case c : CASES)
        System.out.println(LogSanitizer.clean(c.raw));
    System.out.println(CASES.size() + " lines, " + UNCHANGED.length + " unchanged lines, " + failures + " failures");
    if (failures > 0)
      System.exit(1);
  }
}
