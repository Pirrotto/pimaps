package app.pimaps.next;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;

// Deliberately no API for arbitrary text, locations, exception messages or URLs.
final class EventLog {
    enum Event {
        AREA_MS, AREA_COUNT, AREA_INCOMPLETE, AREA_ERROR, ESTIMATE_START, ESTIMATE_END, CAR_SPEED_READY, VOICE_START, VOICE_DONE, NOTICE_SENT, NOTICE_BLOCKED, BACKGROUND_GUIDE, BACKGROUND_UNAVAILABLE, GPS_READY, GPS_WEAK, SEARCH_MS, ROUTE_MS, ROUTE_COUNT, CAR_START, CAR_STOP, CAR_MAP_ERROR, GUIDE_START, GUIDE_PAUSE, GUIDE_RESUME, GUIDE_STOP, START, ENABLED, FOREGROUND, BACKGROUND, GPS, NETWORK_LOCATION, LOST_FIX,
        LOCATION_DENIED, LOCATION_DISABLED, STYLE_READY, MAP_READY, MAP_FAILED,
        MAP_TIMEOUT, ONLINE, OFFLINE, MEMORY_PRESSURE, ROUTE_READY, ROUTE_FAILED, REROUTE, ARRIVAL, SEARCH_FAILED, VOICE_FAILED, GPS_INTERVAL, SATELLITES, FIRST_FIX, FPS, PSS, NETWORK_KB,
        // Previous PiMaps: counts and sizes only, never names or coordinates.
        LEGACY_BOOKMARKS, LEGACY_MAPS_MB, LEGACY_DELETED_MB, LEGACY_FILES, LEGACY_PLACEMARKS, LEGACY_ROLES,
        LEGACY_UNREADABLE, LEGACY_HOMEWORK
    }

    private final File active, previous;
    private final long start = System.nanoTime();
    private static final int LIMIT = 64 * 1024;

    EventLog(File directory) {
        active = new File(directory, "events.txt");
        previous = new File(directory, "previous.txt");
    }

    synchronized void record(Event event, long value, long heapMb, long nativeMb) throws IOException {
        String detail;
        switch (event) {
            case AREA_MS: case SEARCH_MS: case ROUTE_MS: case GPS_INTERVAL: case FIRST_FIX: detail = " ms=" + value; break;
            case SATELLITES: detail = " visible=" + (value / 1000) + " used=" + (value % 1000); break;
            case AREA_COUNT: case ROUTE_COUNT: case FPS: case PSS: case NETWORK_KB:
            case LEGACY_BOOKMARKS: case LEGACY_MAPS_MB: case LEGACY_DELETED_MB: case LEGACY_FILES:
            case LEGACY_PLACEMARKS: case LEGACY_ROLES: case LEGACY_UNREADABLE: case LEGACY_HOMEWORK:
                detail = " value=" + value; break;
            case GPS: case NETWORK_LOCATION: detail = " accuratezza_m=" + value; break;
            case MAP_READY: case STYLE_READY: case MAP_TIMEOUT: case MAP_FAILED:
                detail = " durata_ms=" + value; break;
            default: detail = "";
        }
        append(event.name() + detail + " heap_MiB=" + heapMb + " native_MiB=" + nativeMb);
    }

    synchronized void crash(Throwable error) throws IOException {
        StringBuilder line = new StringBuilder("CRASH ");
        String type = error.getClass().getName();
        line.append(type.matches("(java|android|kotlin|org[.]maplibre)[.][A-Za-z0-9_.$]+") ? type : "Other");
        int remaining = 8;
        for (StackTraceElement frame : error.getStackTrace()) {
            String src = frame.getFileName();
            if ("MainActivity.kt".equals(src) || "MapScreen.kt".equals(src) ||
                "Diagnostics.kt".equals(src) || "EventLog.java".equals(src)) {
                line.append(" ").append(src).append("#").append(frame.getLineNumber());
                if (--remaining == 0) break;
            }
        }
        append(line.toString());
    }

    private void append(String line) throws IOException {
        if (active.length() >= LIMIT) {
            Files.deleteIfExists(previous.toPath());
            Files.move(active.toPath(), previous.toPath());
        }
        String entry = "+" + (System.nanoTime() - start) / 1_000_000 + "ms " + line + "\n";
        Files.write(active.toPath(), entry.getBytes(StandardCharsets.UTF_8),
            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    synchronized void exportTo(OutputStream stream) throws IOException {
        if (previous.isFile()) Files.copy(previous.toPath(), stream);
        if (active.isFile()) Files.copy(active.toPath(), stream);
    }

    synchronized void clear() throws IOException {
        Files.deleteIfExists(active.toPath());
        Files.deleteIfExists(previous.toPath());
    }
}
