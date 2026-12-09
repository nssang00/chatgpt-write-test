#!/usr/bin/env bash
set -euo pipefail
mkdir -p evidence
trap 'adb logcat -d > evidence/logcat.txt || true; adb exec-out screencap -p > evidence/final.png || true' EXIT
adb install -r apk/app-debug.apk
adb shell pm grant kr.local.ontongfinder android.permission.ACCESS_COARSE_LOCATION
adb shell pm grant kr.local.ontongfinder android.permission.ACCESS_FINE_LOCATION
adb emu geo fix 127.38 36.35
adb logcat -c
adb shell am start -W -n kr.local.ontongfinder/.MainActivity
dump() {
  adb shell uiautomator dump /sdcard/ontong.xml >/dev/null
  adb pull /sdcard/ontong.xml "$1" >/dev/null
}
for i in $(seq 1 10); do
  dump evidence/start.xml || true
  if grep -q '가상 매장' evidence/start.xml 2>/dev/null; then break; fi
  sleep 3
done
adb exec-out screencap -p > evidence/start.png
grep -q '테스트 전용' evidence/start.xml
if ! grep -q '가상 매장' evidence/start.xml; then
  python - <<'PY'
import xml.etree.ElementTree as E,re,subprocess
for e in E.parse('evidence/start.xml').iter('node'):
    if e.get('text','')=='지도 숨기기/보기':
        a,b,c,d=map(int,re.findall(r'\d+',e.get('bounds')))
        subprocess.check_call(['adb','shell','input','tap',str((a+c)//2),str((b+d)//2)])
        break
PY
  sleep 2
  dump evidence/start.xml
fi
grep -q '가상 매장' evidence/start.xml
adb shell am start -W -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT nonexistentXYZ -n kr.local.ontongfinder/.MainActivity
sleep 3
dump evidence/share.xml
grep -q 'nonexistentXYZ' evidence/share.xml
grep -q '일치하는 등록 정보가 없습니다' evidence/share.xml
adb exec-out screencap -p > evidence/share.png
adb logcat -d > evidence/logcat.txt
if grep -A 4 'FATAL EXCEPTION' evidence/logcat.txt | grep -q 'kr.local.ontongfinder'; then exit 1; fi
