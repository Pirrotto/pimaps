#!/bin/bash
# Start the release APK on an emulator and walk the main flow: map, search, route.
# Fails only on what the app itself does wrong: install error, crash, ANR, a class or method
# removed by R8, or a user interface that never appears. A UI step that the script cannot
# find is reported as a warning with the last screen, because layouts may change.
# Usage: smoke.sh APK OUTPUT_DIR
set -u
APK=$1
OUT=$2
PKG=app.pimaps.dev
mkdir -p "$OUT"
touch "$OUT/.started"
STEPS=""

note() { echo "SMOKE $*"; STEPS="$STEPS\n$*"; }
fail() {
  note "ERRORE: $*"
  adb exec-out screencap -p > "$OUT/last-screen.png" 2>/dev/null
  adb logcat -d > "$OUT/logcat-raw.txt" 2>/dev/null
  printf "%b\n" "$STEPS" > "$OUT/steps.txt"
  exit 1
}
crashes() {
  adb logcat -d -b crash,main 2>/dev/null | grep -E "FATAL EXCEPTION|ANR in $PKG|ClassNotFoundException|NoSuchMethodError|NoSuchFieldError|NoClassDefFoundError|AbstractMethodError|IncompatibleClassChangeError|VerifyError" \
    | grep -v "^--------- beginning" | head -20
}
check() {
  local found
  found=$(crashes)
  [ -n "$found" ] && { echo "$found"; fail "errore dell'app ($1)"; }
  adb shell pidof $PKG > /dev/null || fail "processo terminato ($1)"
}
dump() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb shell cat /sdcard/ui.xml 2>/dev/null > "$OUT/ui.xml"
}
# Centre of the first node whose text or content-desc contains $1.
where() {
  python3 - "$OUT/ui.xml" "$1" <<'EOF'
import re, sys, xml.etree.ElementTree as ET
try:
    root = ET.parse(sys.argv[1]).getroot()
except Exception:
    sys.exit(1)
for n in root.iter('node'):
    if sys.argv[2] in (n.get('text') or '') or sys.argv[2] in (n.get('content-desc') or ''):
        x1, y1, x2, y2 = map(int, re.findall(r'\d+', n.get('bounds')))
        print((x1 + x2) // 2, (y1 + y2) // 2)
        sys.exit(0)
sys.exit(1)
EOF
}
# Wait up to $2 seconds for $1 on screen.
wait_text() {
  for _ in $(seq 1 "$2"); do
    dump
    where "$1" > /dev/null && return 0
    sleep 1
  done
  return 1
}
# Swipe up until $1 is on screen (at most five times).
scroll_to() {
  local size w h
  size=$(adb shell wm size | sed -n 's/.*: \([0-9]*x[0-9]*\).*/\1/p' | tail -1)
  w=${size%x*}; h=${size#*x}
  for _ in 1 2 3 4 5; do
    dump
    where "$1" > /dev/null && return 0
    adb shell input swipe $((w/2)) $((h*3/4)) $((w/2)) $((h/3)) 400
    sleep 1
  done
  dump
  where "$1" > /dev/null && return 0
  note "avviso: \"$1\" non trovato scorrendo"; screen
  return 1
}
# Visible texts and descriptions, to understand a step that failed.
screen() {
  python3 - "$OUT/ui.xml" <<'PY'
import sys, xml.etree.ElementTree as ET
try:
    root = ET.parse(sys.argv[1]).getroot()
except Exception:
    print("SMOKE   (schermo non leggibile)"); sys.exit(0)
seen = []
for n in root.iter('node'):
    for key in ('text', 'content-desc'):
        v = (n.get(key) or '').strip().replace('\n', ' ')
        if v and v not in seen:
            seen.append(v)
print("SMOKE   sullo schermo: " + " | ".join(x[:40] for x in seen[:40]))
PY
}
tap() {
  local xy
  wait_text "$1" "${2:-10}" || { note "avviso: \"$1\" non trovato"; screen; return 1; }
  xy=$(where "$1")
  adb shell input tap $xy
  sleep 2
  check "dopo \"$1\""
  return 0
}

adb wait-for-device
adb shell 'while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 2; done'
adb install -r -g "$APK" > "$OUT/install.txt" 2>&1 || { cat "$OUT/install.txt"; fail "installazione"; }
adb shell cmd location set-location-enabled true 2>/dev/null
adb emu geo fix 8.7205 47.3473 450 > /dev/null 2>&1
adb logcat -c
adb shell am start -W -n $PKG/app.pimaps.next.MainActivity > /dev/null || fail "avvio"
for _ in 1 2 3; do adb emu geo fix 8.7205 47.3473 450 > /dev/null 2>&1; sleep 2; done
wait_text "Dove andiamo?" 60 || fail "la schermata principale non compare"
check "avvio"
note "avvio e schermata principale: ok"
sleep 15
check "caricamento mappa"
adb exec-out screencap -p > "$OUT/map.png"
note "mappa: 15 s senza errori"

# Search without consent opens the settings: enable search and routes there.
if tap "Dove andiamo?"; then
  adb shell input text Uster
  adb shell input keyevent 66
  sleep 3
  check "ricerca"
  if wait_text "Cerca nelle impostazioni" 8; then
    tap "Navigazione" 5 && tap "Percorsi online" 8 && note "consenso percorsi attivato"
    adb shell input keyevent 4; sleep 2
    wait_text "Cerca nelle impostazioni" 5 || { note "avviso: indietro non torna all'elenco"; screen; }
    scroll_to "Ricerca" && tap "Ricerca" 3 && tap "Ricerca online" 8 && note "consenso ricerca attivato"
    adb shell input keyevent 4; sleep 2
    tap "Fine" 5
  else
    note "avviso: le impostazioni non si sono aperte"; screen
  fi
  check "impostazioni"
  dump
  screen
  if ! where "Uster" > /dev/null; then
    tap "Dove andiamo?" 5 && adb shell input text Uster
  fi
  adb shell input keyevent 66
  sleep 6
  check "risultati di ricerca"
  if wait_text "●  Uster" 20; then
    note "ricerca: risultati ricevuti"
    xy=$(where "●  Uster")
    adb shell input tap $xy
    sleep 3
    check "scheda luogo"
    tap "Calcola percorso" 10 || tap "Indicazioni" 3
    if wait_text "Avvia" 40; then
      note "percorso: calcolato, pulsante Avvia presente"
      tap "Avvia" 5
      sleep 10
      check "guida"
      note "guida avviata per 10 s senza errori"
    else
      note "avviso: percorso non arrivato al pulsante Avvia"; screen
    fi
  else
    note "avviso: nessun risultato di ricerca visibile"; screen
  fi
fi
check "fine"
adb exec-out screencap -p > "$OUT/last-screen.png"
adb logcat -d > "$OUT/logcat-raw.txt"
note "nessun crash, ANR o classe mancante"
printf "%b\n" "$STEPS" > "$OUT/steps.txt"
