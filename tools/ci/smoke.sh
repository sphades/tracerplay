#!/usr/bin/env bash
# Install an APK on the attached emulator, open the app, and fail if it crashes.
# Usage: tools/ci/smoke.sh <apk>    (set ANDROID_SERIAL when several devices are attached)
set -euo pipefail

apk=$1
pkg=com.tracerplay.next

adb install -r "$apk"
adb logcat -b crash -c
started=$(adb shell am start -W -n "$pkg/com.tracerplay.MainActivity")
echo "$started"
grep -q "Status: ok" <<<"$started" || { echo "FAIL: $pkg did not finish launching"; exit 1; }
sleep 10

crashes=$(adb logcat -b crash -d)
pid=$(adb shell pidof "$pkg" || true)
if [ -z "$pid" ] || grep -qF "$pkg" <<<"$crashes"; then
  echo "$crashes"
  echo "FAIL: $pkg crashed or is not running 10 s after launch"
  exit 1
fi
echo "PASS: $pkg is running (pid $pid), no crash logged"
