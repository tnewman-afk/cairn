#!/usr/bin/env bash
set -euo pipefail
mkdir -p app/build/emulator-qa
collect() {
  adb pull /sdcard/Android/data/app.cairn.notes/files/ui-checks/. app/build/emulator-qa/ || true
  adb logcat -d > app/build/emulator-logcat.txt || true
}
trap collect EXIT
# This is a fresh AOSP test emulator containing only the fixtures in EmulatorChecks.
adb root || true # adbd can close its connection while restarting as root.
adb wait-for-device
for attempt in 1 2 3; do
  if [ "$(adb shell id -u | tr -d '\r')" = 0 ]; then break; fi
  adb root || true
  adb wait-for-device
  sleep 2
done
test "$(adb shell id -u | tr -d '\r')" = 0
adb shell wm size 1080x2400
adb shell wm density 420
adb shell settings put secure show_ime_with_hard_keyboard 1
adb shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural
# First-boot overlay/resource updates arrive asynchronously and recreate activities.
# Let the emulator configuration settle before starting the user-flow session.
sleep 20
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# Clear any first-boot Launcher3 ANR before the app takes focus.
adb shell am force-stop com.android.launcher3
adb shell am instrument -w -r app.cairn.notes.test/app.cairn.notes.EmulatorChecks | tee app/build/emulator-results.txt
grep -q 'status=passed' app/build/emulator-results.txt
