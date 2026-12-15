#!/bin/bash
# TEMPORARY, removed before the pull request: screenshots of the new layouts and the Style list.
set -u
OUT=preview-shots; rm -rf $OUT; mkdir -p $OUT; PKG=com.obdreader.app
log() { echo "$*" | tee -a "$OUT/result.txt"; }
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
tap_text() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb shell cat /sdcard/ui.xml > "$OUT/ui.xml"
  local b=$(python3 - "$1" "$OUT/ui.xml" <<'PY'
import re, sys
want, path = sys.argv[1].lower(), sys.argv[2]
xml = open(path, encoding='utf-8', errors='ignore').read()
for m in re.finditer(r'<node [^>]*>', xml):
    n = m.group(0)
    t = (re.search(r' text="([^"]*)"', n) or [None, ''])[1].lower()
    d = (re.search(r'content-desc="([^"]*)"', n) or [None, ''])[1].lower()
    if t == want or d == want:
        x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n).groups())
        print((x1 + x2) // 2, (y1 + y2) // 2); break
PY
)
  if [ -n "$b" ]; then adb shell input tap $b; sleep 1; return 0; fi
  return 1
}
adb wait-for-device
adb shell settings put global hide_error_dialogs 1
sleep 20
for i in $(seq 1 60); do
  [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && adb shell pm path android > /dev/null 2>&1 && break
  sleep 5
done
adb shell input keyevent KEYCODE_HOME; sleep 5
adb install OBD2Reader.apk > /dev/null 2>&1 && log "install: OK" || { log "install: FAILED"; exit 1; }
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS > /dev/null 2>&1
adb shell settings put system accelerometer_rotation 0
adb logcat -c
adb shell setprop debug.obd.waste "${VARIANT:-0}"; log "variant ${VARIANT:-0}: $(adb shell getprop debug.obd.waste)"
(adb logcat -v time > "$OUT/logcat-live.txt" 2>/dev/null &)
(while sleep 2; do echo "$(date +%T) $(free -m | awk '/Mem:/{print "used",$3,"free",$4}') $(ps -eo rss,comm --sort=-rss | head -2 | tail -1)"; done > "$OUT/host-mem.txt" 2>&1 &)
tap_id() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb shell cat /sdcard/ui.xml > "$OUT/ui.xml"
  local b=$(python3 - "$PKG:id/$1" "$OUT/ui.xml" <<'PY'
import re, sys
want, xml = sys.argv[1], open(sys.argv[2], encoding='utf-8', errors='ignore').read()
for n in re.findall(r'<node [^>]*>', xml):
    if f'resource-id="{want}"' in n:
        x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n).groups())
        print((x1 + x2) // 2, (y1 + y2) // 2); break
PY
)
  if [ -n "$b" ]; then adb shell input tap $b; sleep 1; return 0; fi
  return 1
}
# First launch: the car picker. "Not listed" closes it (scrolling down if it's below the screen).
# A car given up front (demo_car) skips the picker; "Wait" clears a launcher not-responding box.
tap_text "Wait" > /dev/null
timeout 60 adb shell am start -W -n $PKG/.HomeActivity --es demo_car Subaru,2018,Forester > /dev/null 2>&1; sleep 8
tap_text "Wait" > /dev/null; tap_text "Later" > /dev/null
for i in 1 2 3; do tap_text "Not listed" && break; tap_text "Wait" > /dev/null || break; sleep 2; done
sleep 2
open_style() {   # $1 style id: opens the app afresh in it, with the demo car at a steady 94 km/h
  adb shell am force-stop $PKG; sleep 1
  timeout 60 adb shell am start -W -n $PKG/.HomeActivity --es demo_style "$1" --ei demo_speed 94 > /dev/null 2>&1; sleep 6
  tap_text "Wait" > /dev/null; tap_text "Later" > /dev/null; tap_text "Not now" > /dev/null
}
for ID in atomic; do
  open_style $ID
  shot "$ID-0-disconnected"; log "$ID: opened $(date +%T)"
  log "$ID: demo car $(date +%T)"
  if tap_text "Demo car"; then sleep 2; tap_text "Allow" > /dev/null; sleep 10; else log "$ID: no Demo car button"; fi
  shot "$ID-1-portrait"; log "$ID: driving shot $(date +%T)"
  adb shell input swipe 540 1700 540 700 400; sleep 2; shot "$ID-2-scrolled"
  adb shell input swipe 540 700 540 1900 300; sleep 1
  log "$ID: rotating $(date +%T)"; adb shell settings put system user_rotation 1
  for k in 1 2 3 4 5 6 7 8; do log "mem $(date +%T.%N | cut -c1-12) $(timeout 3 adb shell dumpsys meminfo com.obdreader.app 2>/dev/null | grep -E 'Native Heap:|Graphics:|TOTAL PSS:|Java Heap:' | tr -s ' ' | tr '\n' '|')"; sleep 0.5; done
  sleep 2; shot "$ID-3-landscape"
  adb shell settings put system user_rotation 0; sleep 4
  adb get-state > /dev/null 2>&1 || { log "$ID: EMULATOR LOST"; sleep 5; exit 0; }
  adb shell pidof $PKG > /dev/null && log "$ID: OK" || log "$ID: FAILED (app stopped)"
done
# The Style list, from a dark and a light style, at the top and scrolled.
for ID in; do
  open_style $ID
  if tap_id themeButton; then sleep 2; shot "list-$ID-1"; adb shell input swipe 540 1800 540 600 400; sleep 2; shot "list-$ID-2"
    adb shell input swipe 540 1800 540 600 400; sleep 2; shot "list-$ID-3"
    # Pick a new layout: the list should open again on its colours.
    adb shell input swipe 540 600 540 1800 300; sleep 1
    if tap_text "Race telemetry"; then sleep 6; shot "list-$ID-4-after-layout-tap"; fi
    adb shell input keyevent KEYCODE_BACK; sleep 1
  else log "list $ID: no Style button"; fi
done
adb logcat -d -b crash > "$OUT/crash.txt" 2>/dev/null
[ -s "$OUT/crash.txt" ] && log "crashes: see crash.txt" || log "crashes: none"
rm -f "$OUT/ui.xml"
