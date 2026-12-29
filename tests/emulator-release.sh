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
  # Scope the locale to this synthetic installation; never change user/system locale.
  adb shell cmd locale set-app-locales pro.veor.phantompdf --user 0 --locales ru-RU
  adb shell am force-stop pro.veor.phantompdf
  timeout 240 adb shell am instrument -w -r -e class pro.veor.phantompdf.StoreScreenshotDeviceTest -e storeScreenshots true pro.veor.phantompdf.test/androidx.test.runner.AndroidJUnitRunner > "$RUNNER_TEMP/store-screenshots.log" 2>&1
  cat "$RUNNER_TEMP/store-screenshots.log"
  grep -E 'OK \(1 test\)' "$RUNNER_TEMP/store-screenshots.log"
  mkdir -p "$RUNNER_TEMP/store-screenshots"
  adb pull /sdcard/Android/data/pro.veor.phantompdf/files/store-screenshots/. "$RUNNER_TEMP/store-screenshots/"
  test "$(find "$RUNNER_TEMP/store-screenshots" -type f -name '*.png' | wc -l)" -eq 9
  test "$(find "$RUNNER_TEMP/store-screenshots" -type f -name '*.png' -exec sha256sum {} + | cut -d' ' -f1 | sort -u | wc -l)" -eq 9
  adb shell wm size reset
  adb shell wm density reset
  echo "PASS: 9 distinct, rendered RuStore screenshots"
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
BASE_MANIFEST="$RUNNER_TEMP/upgrade-base-ota.json"
if [ -f "$RUNNER_TEMP/previous-ota.json" ]; then
  # Release workflow captured main's stable metadata under the release lock.
  cp "$RUNNER_TEMP/previous-ota.json" "$BASE_MANIFEST"
else
  # Manual verification must use current production OTA, not the stale source copy.
  status=$(curl -sS --retry 3 --max-time 30 --max-filesize 65536 -H 'Cache-Control: no-cache' \
    "https://raw.githubusercontent.com/georg1995105-hash/PhantomPDF/main/ota-v2.json?run=$GITHUB_RUN_ID" -o "$BASE_MANIFEST" -w '%{http_code}')
  if [ "$status" = 404 ]; then
    curl -fsS --retry 3 --max-time 30 --max-filesize 65536 -H 'Cache-Control: no-cache' \
      "https://raw.githubusercontent.com/georg1995105-hash/PhantomPDF/main/ota.json?run=$GITHUB_RUN_ID" -o "$BASE_MANIFEST"
  else test "$status" = 200; fi
fi
python3 tests/select-upgrade-base.py "$BASE_MANIFEST" "$VERSION_CODE" "$VERSION" \
  > "$RUNNER_TEMP/upgrade-base.txt"
mapfile -t BASE < "$RUNNER_TEMP/upgrade-base.txt"
test "${#BASE[@]}" -eq 5
OLD_CODE="${BASE[0]}"
OLD_VERSION="${BASE[1]}"
OLD_URL="${BASE[2]}"
OLD_SHA="${BASE[3]}"
OLD_SIZE="${BASE[4]}"
OLD_APK="$RUNNER_TEMP/old-$OLD_VERSION.apk"
if [[ "$OLD_URL" == https://github.com/georg1995105-hash/PhantomPDF/releases/download/* ]]; then
  python3 scripts/pdf_release_v2.py fetch-baseline "$OLD_URL" "$OLD_SHA" "$OLD_SIZE" "$OLD_APK"
else
  curl -fsS --retry 3 --max-time 120 --max-filesize "$OLD_SIZE" "$OLD_URL" -o "$OLD_APK"
fi
test "$(stat -c %s "$OLD_APK")" -eq "$OLD_SIZE"
echo "$OLD_SHA  $OLD_APK" | sha256sum -c -
SDKBT="$ANDROID_HOME/build-tools/36.0.0"
"$SDKBT/apksigner" verify --print-certs "$OLD_APK" | grep -iF '651b9c853eda8e7f37f334a42b2a1946ef308a59f2c9de4f53664b03ab4c0521'
"$SDKBT/aapt" dump badging "$OLD_APK" | grep -F "package: name='pro.veor.phantompdf' versionCode='$OLD_CODE' versionName='$OLD_VERSION'"
install_checked "$OLD_APK"
adb shell am start -W -n pro.veor.phantompdf/.MainActivity
sleep 2
adb shell pidof pro.veor.phantompdf
# Seed the previous *signed* app through its normal Android share receiver.
# Only synthetic content in this isolated emulator, no data reset between installs.
export PDF_UPGRADE_FIXTURE="GraphiteNote${VERSION_CODE}"
adb shell am start -W -a android.intent.action.SEND -t text/plain -n pro.veor.phantompdf/.ShareToNotes --es android.intent.extra.TEXT "$PDF_UPGRADE_FIXTURE"
python3 tests/upgrade-note-ui.py seed
adb shell am force-stop pro.veor.phantompdf
install_checked "$APK"
adb shell dumpsys package pro.veor.phantompdf | grep -F "versionCode=${VERSION_CODE:?Missing target versionCode} "
adb shell am start -W -n pro.veor.phantompdf/.MainActivity
sleep 3
adb shell pidof pro.veor.phantompdf
python3 tests/upgrade-note-ui.py verify
echo "PASS: signed $OLD_VERSION -> $VERSION kept the original note and its pin on Android 17"

if [[ -n "${RUSTORE_CANDIDATE:-}" ]]; then
  install_checked "$RUSTORE_CANDIDATE"
  adb shell dumpsys package pro.veor.phantompdf | grep -F "versionCode=${VERSION_CODE} "
  adb shell am start -W -n pro.veor.phantompdf/.MainActivity
  sleep 3
  adb shell pidof pro.veor.phantompdf
  echo "PASS: signed RuStore variant startup"
fi
