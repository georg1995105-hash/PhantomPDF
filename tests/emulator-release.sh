#!/usr/bin/env bash
set -euo pipefail
# Exercise the actual app on Android 17 in phone and tablet dimensions.
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
install_checked() {
  for attempt in 1 2 3; do
    if timeout 180 adb install --no-streaming -r -t "$1"; then return 0; fi
    sleep 15
    timeout 10 adb shell cmd package list packages >/dev/null
  done
  return 1
}
install_checked app/build/outputs/apk/debug/app-debug.apk
install_checked app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
run_tests() {
  local log="$RUNNER_TEMP/device-$1.log"
  timeout 300 adb shell am instrument -w -r pro.veor.phantompdf.test/androidx.test.runner.AndroidJUnitRunner > "$log" 2>&1 || { tail -100 "$log"; return 1; }
  tail -100 "$log"
  grep -E 'OK \(5 tests\)' "$log"
  ! grep -E 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$log"
}
run_tests phone
adb shell wm size 1600x2560
adb shell wm density 240
adb shell am force-stop pro.veor.phantompdf
run_tests tablet
adb shell wm size reset
adb shell wm density reset
# A real update in place, using the existing production certificate and package.
adb uninstall pro.veor.phantompdf || true
adb uninstall pro.veor.phantompdf.test || true
curl -fsSL --retry 3 'https://raw.githubusercontent.com/georg1995105-hash/PhantomPDF/main/releases/Phantom-PDF-2.1.0.apk' -o "$RUNNER_TEMP/old-2.1.0.apk"
echo '903044a09e7d4c2ed780e6068c7d9fdac2f7e8b0f2d8c8e1ffccef2168c21179  '"$RUNNER_TEMP/old-2.1.0.apk" | sha256sum -c -
install_checked "$RUNNER_TEMP/old-2.1.0.apk"
adb shell am start -W -n pro.veor.phantompdf/.MainActivity
sleep 2
adb shell pidof pro.veor.phantompdf
install_checked "$APK"
adb shell dumpsys package pro.veor.phantompdf | grep -F 'versionCode=11'
adb shell am start -W -n pro.veor.phantompdf/.MainActivity
sleep 3
adb shell pidof pro.veor.phantompdf
echo "PASS: signed 2.1.0 -> 2.1.1 upgrade and startup on Android 17"
