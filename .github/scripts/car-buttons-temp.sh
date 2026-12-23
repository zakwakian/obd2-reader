#!/bin/bash
# TEMPORARY, for PR #93: only the Android Auto button check of install-test.sh. Remove before merging.
set -u
PKG=com.obdreader.app
adb wait-for-device; sleep 20
for i in 1 2 3 4 5; do adb install OBD2Reader.apk && break; sleep 15; done
timeout 60 adb shell am start -W -n $PKG/.MainActivity > /dev/null; sleep 8
adb logcat -c
adb shell am start -n $PKG/.HomeActivity --ez car_tiles true
for i in $(seq 1 40); do adb logcat -d -s OBD2CarTiles:V | grep -q "buttons" && break; sleep 3; done
echo "RESULT-LOG"; adb logcat -d -s OBD2CarTiles:V AndroidRuntime:E
adb logcat -d -s OBD2CarTiles:V | grep -q "buttons: [0-9]* states OK" && echo "RESULT: buttons OK" || { echo "RESULT: buttons NOT OK"; exit 1; }
