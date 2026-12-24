import sys
s=open('.github/scripts/install-test.sh',encoding='utf-8').read()
def r(a,b):
    global s
    assert s.count(a)==1,(s.count(a),a); s=s.replace(a,b)
import re
n=len(re.findall(r'^for STYLE in "Endurance".*; do$',s,flags=re.M)); assert n==1
s=re.sub(r'^for STYLE in "Endurance".*; do$','for STYLE in "Asphalt"; do',s,flags=re.M)
r('  gearbox_unconfirmed "DS,2020,DS7"\n','  gearbox_unconfirmed "DS,2020,DS7"\n  log "graph and gearbox steps: done"; cat "$OUT/result.txt"; exit 0\n')
r('  enhanced_unconfirmed "Pit lane"; subaru_cvt_live "Pit lane"; enhanced_unconfirmed "Asphalt"; subaru_cvt_live "Asphalt"\n','  subaru_cvt_live "Pit lane"; subaru_cvt_live "Asphalt"\n')
# With the sheet open: what a screen dump says, and (the first time) every screen event in 12 seconds.
r('  tap_scrolled "+ Add a graph" || return 2\n  sleep 2\n','''  tap_scrolled "+ Add a graph" || return 2
  sleep 2
  echo "== sheet open: screen dump says"; for k in 1 2; do adb shell uiautomator dump /sdcard/ui.xml 2>&1 | tail -1; done
  if [ ! -e "$OUT/events.txt" ]; then
    echo "== sheet open: screen events in 12 seconds"
    timeout 12 adb shell uiautomator events > "$OUT/events.txt" 2>&1
    adb shell "pkill -f '[u]iautomator'" > /dev/null 2>&1; sleep 2
    grep -o "EventType: [A-Z_]*" "$OUT/events.txt" | sort | uniq -c
    grep EventType "$OUT/events.txt" | cut -c1-14 | sort | uniq -c | head -14
    grep EventType "$OUT/events.txt" | tail -2 | cut -c1-600
  fi
''')
open('.github/scripts/tour-focus.sh','w',encoding='utf-8').write(s)
