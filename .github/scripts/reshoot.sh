#!/bin/bash
# Re-shoot for the design gate (wip only, not in the PR): HIGH and N/A shots of two layouts.
set -u
OUT=reports/api-36; mkdir -p $OUT; PKG=com.obdreader.app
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
for ID in atomic fieldunit2; do
  SLUG=$([ $ID = atomic ] && echo atomic-gauges || echo field-unit-mk-ii)
  adb shell am force-stop $PKG; sleep 1
  timeout 60 adb shell am start -W -n $PKG/.HomeActivity --es demo_style $ID --ez demo_hot true --ez demo_no_fuel true > /dev/null 2>&1; sleep 6
  tap_text "Wait" > /dev/null; tap_text "Later" > /dev/null; tap_text "Not now" > /dev/null
  if tap_text "Demo car"; then sleep 2; tap_text "Allow" > /dev/null; sleep 16; shot "5h-$SLUG-high-na"; log "high and N/A: shot on $ID"
  else shot "5h-$SLUG-no-demo"; log "high and N/A: FAILED (no Demo car on $ID)"; fi
  adb shell pidof $PKG > /dev/null && log "$ID: still running" || log "$ID: FAILED (app stopped)"
done
adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime" > $OUT/crash.txt; [ -s $OUT/crash.txt ] && log "crashes: FOUND" || log "crashes: none"
