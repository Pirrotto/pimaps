#!/usr/bin/env bash
# PiMaps: smoke test of a built APK on a running Android emulator (used by .github/workflows/build-android.yml).
# Starts the app, searches "Zurich HB", builds a car route with alternatives, starts navigation along simulated
# positions, stops, cold-starts the app again. Fails if the app process dies (FATAL EXCEPTION, CHECK failed, Abort
# message, process gone) or an ANR shows up. Leaves the raw logcat and the last screen in $OUT.
#
# Usage: smoke_test.sh <apk> <out dir>
# Env: PIMAPS_TOMTOM_TEST_KEY (optional; without it traffic stays off), MAP_FILE (Switzerland_Zurich.mwm on the
#      runner), MAP_VERSION (folder name the app expects: "v" of data/countries.txt).
set -uo pipefail

APK="$1"
OUT="$2"
mkdir -p "$OUT"
touch "$OUT/.started"  # the emulator is up: from here a failure is the app's, not the infrastructure's

log() { echo "[smoke $(date +%H:%M:%S)] $*"; }
fail() { echo "::error::$*"; FAILED=1; }
FAILED=0

AAPT=$(ls -d "$ANDROID_HOME"/build-tools/*/ | sort -V | tail -1)aapt2
PKG=$("$AAPT" dump packagename "$APK" 2>/dev/null || true)
if [ -z "$PKG" ]; then
  PKG=$("$(ls -d "$ANDROID_HOME"/build-tools/*/ | sort -V | tail -1)aapt" dump badging "$APK" | sed -n "s/package: name='\([^']*\)'.*/\1/p")
fi
log "package $PKG"

adb wait-for-device
adb root >/dev/null 2>&1 && adb wait-for-device || log "adb root not available (traffic key cannot be preset)"
adb logcat -c

log "install"
if ! adb install -r -g "$APK" > "$OUT/install.txt" 2>&1; then
  cat "$OUT/install.txt"
  fail "APK not installed (see install.txt; INSTALL_FAILED_NO_MATCHING_ABIS means the emulator cannot translate arm64)"
  exit 1
fi
for p in android.permission.ACCESS_FINE_LOCATION android.permission.ACCESS_COARSE_LOCATION \
         android.permission.POST_NOTIFICATIONS; do
  adb shell pm grant "$PKG" "$p" >/dev/null 2>&1 || true
done

# Zurich, a little east of the main station.
geo() { adb emu geo fix "$2" "$1" >/dev/null; }  # lat lon
START_LAT=47.3666; START_LON=8.5487
DEST_LAT=47.3779; DEST_LON=8.5403
geo $START_LAT $START_LON

alive() { [ -n "$(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r')" ]; }

# Taps the first visible node whose text or description is one of the given words (onboarding, dialogs, Start).
tap_text() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || return 1
  adb shell cat /sdcard/ui.xml > "$OUT/ui.xml" 2>/dev/null || return 1
  local word bounds
  for word in "$@"; do
    bounds=$(grep -o "<node[^>]*\(text\|content-desc\)=\"$word\"[^>]*clickable=\"true\"[^>]*bounds=\"[^\"]*\"" "$OUT/ui.xml" \
             | head -1 | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
    if [ -z "$bounds" ]; then
      bounds=$(grep -o "<node[^>]*\(text\|content-desc\)=\"$word\"[^>]*bounds=\"[^\"]*\"" "$OUT/ui.xml" \
               | head -1 | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
    fi
    if [ -n "$bounds" ]; then
      set -- $bounds
      adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
      log "tapped \"$word\""
      return 0
    fi
  done
  return 1
}
dismiss_dialogs() {
  for _ in 1 2 3 4 5 6; do
    tap_text "Accept" "Agree" "Continue" "Got it" "OK" "Allow" "While using the app" "Only this time" "Skip" \
             "Not now" "Later" "Close" "Next" "Done" || break
    sleep 2
  done
}

log "first start (creates the app folders)"
adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 15
dismiss_dialogs
alive || fail "app died at the first start"

# The Zurich map, put where the app keeps its maps (version folder of data/countries.txt).
if [ -n "${MAP_FILE:-}" ] && [ -f "$MAP_FILE" ]; then
  DIR="/sdcard/Android/data/$PKG/files/$MAP_VERSION"
  adb shell mkdir -p "$DIR"
  adb push "$MAP_FILE" "$DIR/" >/dev/null && log "Zurich map pushed to $DIR"
else
  log "no Zurich map available: route steps will fail to build a route (not a crash)"
fi

# Traffic: with the test key, preset the key and turn traffic on for driving; without it, traffic stays off.
adb shell am force-stop "$PKG"
if [ -n "${PIMAPS_TOMTOM_TEST_KEY:-}" ] && adb shell id 2>/dev/null | grep -q "uid=0"; then
  PREFS="/data/data/$PKG/shared_prefs/pimaps_private.xml"
  adb shell "mkdir -p /data/data/$PKG/shared_prefs"
  printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n    <string name="tomtom_api_key">%s</string>\n</map>\n' \
    "$PIMAPS_TOMTOM_TEST_KEY" | adb shell "cat > $PREFS"
  OWNER=$(adb shell stat -c %U "/data/data/$PKG" | tr -d '\r')
  adb shell chown "$OWNER:$OWNER" "$PREFS"
  SETTINGS=$(adb shell "find /data/data/$PKG /sdcard/Android/data/$PKG -name settings.ini 2>/dev/null" | head -1 | tr -d '\r')
  if [ -n "$SETTINGS" ]; then
    adb shell "grep -q '^DrivingModeHasTraffic=' $SETTINGS && sed -i 's/^DrivingModeHasTraffic=.*/DrivingModeHasTraffic=true/' $SETTINGS || echo DrivingModeHasTraffic=true >> $SETTINGS"
  fi
  log "traffic ON (test key preset)"
else
  log "traffic OFF: no PIMAPS_TOMTOM_TEST_KEY secret (or no root): the scenario runs without traffic"
fi

log "start with traffic settings"
adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 12
dismiss_dialogs
alive || fail "app died at start"

log "search Zurich HB"
adb shell am start -a android.intent.action.VIEW -d "cm://search?query=Zurich%20HB\&locale=en" "$PKG" >/dev/null 2>&1
sleep 8
alive || fail "app died while searching"
adb shell input keyevent KEYCODE_BACK
sleep 2

log "route to Zurich HB, preview with alternatives for 10 s"
adb shell am start -a android.intent.action.VIEW \
  -d "cm://route?sll=$START_LAT,$START_LON\&saddr=Start\&dll=$DEST_LAT,$DEST_LON\&daddr=Zurich%20HB\&type=vehicle" \
  "$PKG" >/dev/null 2>&1
sleep 10
dismiss_dialogs
alive || fail "app died during the route preview"

log "start navigation"
tap_text "Start" "Go" "Drive" || log "no Start button found (no route?): positions are simulated anyway"
sleep 3
log "30 s of navigation along simulated positions"
for i in $(seq 0 29); do
  LAT=$(awk -v a=$START_LAT -v b=$DEST_LAT -v i=$i 'BEGIN{printf "%.6f", a + (b - a) * i / 29}')
  LON=$(awk -v a=$START_LON -v b=$DEST_LON -v i=$i 'BEGIN{printf "%.6f", a + (b - a) * i / 29}')
  geo "$LAT" "$LON"
  sleep 1
done
alive || fail "app died during navigation"

log "stop navigation"
tap_text "Stop" "End" "Exit" || adb shell input keyevent KEYCODE_BACK
sleep 3
alive || fail "app died when stopping navigation"

log "cold start, 10 s"
adb shell am force-stop "$PKG"
sleep 2
adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 10
alive || fail "app died after the cold start"

adb exec-out screencap -p > "$OUT/last-screen.png" 2>/dev/null || true
adb logcat -d > "$OUT/logcat-raw.txt" 2>/dev/null || true

if grep -E "FATAL EXCEPTION|CHECK failed|CHECK\(.*\) failed|Abort message" "$OUT/logcat-raw.txt" | grep -q .; then
  grep -n -E -A3 "FATAL EXCEPTION|CHECK failed|CHECK\(.*\) failed|Abort message" "$OUT/logcat-raw.txt" | head -40
  fail "crash in the log"
fi
if grep -E "ANR in $PKG|Application Not Responding: $PKG" "$OUT/logcat-raw.txt" | grep -q .; then
  fail "ANR in the log"
fi

if [ "$FAILED" != "0" ]; then
  echo "SMOKE TEST FAILED"
  exit 1
fi
echo "SMOKE TEST PASSED"
