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
if [[ "${SCREENSHOTS_ONLY:-0}" == 1 ]]; then
  adb shell wm size 1080x1920
  adb shell wm density 420
  adb shell settings put global sysui_demo_allowed 1
  adb shell am broadcast -a com.android.systemui.demo -e command enter || true
  adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 0941 || true
  adb shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false || true
  adb shell am force-stop pro.veor.phantompdf
  timeout 240 adb shell am instrument -w -r -e class pro.veor.phantompdf.StoreScreenshotDeviceTest -e storeScreenshots true pro.veor.phantompdf.test/androidx.test.runner.AndroidJUnitRunner > "$RUNNER_TEMP/store-screenshots.log" 2>&1
  cat "$RUNNER_TEMP/store-screenshots.log"
  grep -E 'OK \(1 test\)' "$RUNNER_TEMP/store-screenshots.log"
  mkdir -p "$RUNNER_TEMP/store-screenshots"
  adb pull /sdcard/Android/data/pro.veor.phantompdf/files/store-screenshots/. "$RUNNER_TEMP/store-screenshots/"
  test "$(find "$RUNNER_TEMP/store-screenshots" -type f -name '*.png' | wc -l)" -eq 6
  test "$(find "$RUNNER_TEMP/store-screenshots" -type f -name '*.png' -exec sha256sum {} + | cut -d' ' -f1 | sort -u | wc -l)" -eq 6
  adb shell wm size reset
  adb shell wm density reset
  echo "PASS: 6 distinct, rendered RuStore screenshots"
  exit 0
fi
run_tests() {
  local log="$RUNNER_TEMP/device-$1.log"
  timeout 300 adb shell am instrument -w -r pro.veor.phantompdf.test/androidx.test.runner.AndroidJUnitRunner > "$log" 2>&1 || { tail -100 "$log"; return 1; }
  tail -100 "$log"
  grep -E 'OK \([1-9][0-9]* tests?\)' "$log"
  ! grep -E 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$log"
}
run_tests phone
adb shell wm size 1600x2560
adb shell wm density 240
adb shell am force-stop pro.veor.phantompdf
run_tests tablet
adb shell wm size reset
adb shell wm density reset
if [[ "${SKIP_SIGNED_UPGRADE:-0}" == 1 ]]; then
  echo "PASS: Android 17 phone and tablet instrumentation"
  exit 0
fi
# A real update in place, using the existing production certificate and package.
adb uninstall pro.veor.phantompdf || true
adb uninstall pro.veor.phantompdf.test || true
curl -fsSL --retry 3 'https://raw.githubusercontent.com/georg1995105-hash/PhantomPDF/main/releases/Phantom-PDF-2.1.2.apk' -o "$RUNNER_TEMP/old-2.1.2.apk"
echo '1ab745ba865e7c7fcd37bd92302f9a026bfff3c8a065cbe7b2b9ad1798a6aaf7  '"$RUNNER_TEMP/old-2.1.2.apk" | sha256sum -c -
install_checked "$RUNNER_TEMP/old-2.1.2.apk"
adb shell am start -W -n pro.veor.phantompdf/.MainActivity
sleep 2
adb shell pidof pro.veor.phantompdf
install_checked "$APK"
adb shell dumpsys package pro.veor.phantompdf | grep -F "versionCode=${VERSION_CODE:?Missing target versionCode} "
adb shell am start -W -n pro.veor.phantompdf/.MainActivity
sleep 3
adb shell pidof pro.veor.phantompdf
echo "PASS: signed 2.1.2 -> $VERSION upgrade and startup on Android 17"

if [[ -n "${RUSTORE_CANDIDATE:-}" ]]; then
  install_checked "$RUSTORE_CANDIDATE"
  adb shell dumpsys package pro.veor.phantompdf | grep -F "versionCode=${VERSION_CODE} "
  adb shell am start -W -n pro.veor.phantompdf/.MainActivity
  sleep 3
  adb shell pidof pro.veor.phantompdf
  echo "PASS: signed RuStore variant startup"
fi
