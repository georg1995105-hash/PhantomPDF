#!/usr/bin/env bash
set -euo pipefail
# Exercise the actual app on Android 17 in phone and tablet dimensions.
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
run_tests() {
  local log="$RUNNER_TEMP/device-$1.log"
  if bash gradlew --console=plain --no-daemon :app:connectedDebugAndroidTest > "$log" 2>&1; then
    grep -E 'Starting [0-9]+ tests|Finished [0-9]+ tests|BUILD SUCCESSFUL' "$log" | tail -20
  else
    grep -E 'Starting [0-9]+ tests|FAILED|ErrorName|Message:|AssertionError|What went wrong|Exception occurred|e: file' "$log" | tail -50 || true
    tail -50 "$log"
    return 1
  fi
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
curl -fsSL --retry 3 'https://raw.githubusercontent.com/georg1995105-hash/PhantomPDF/main/releases/Phantom-PDF-2.0.2.apk' -o "$RUNNER_TEMP/old-2.0.2.apk"
echo '4d90742ff6fad82d5641e9b92067295bf4ce5369675ea320f82d951fc79d4088  '"$RUNNER_TEMP/old-2.0.2.apk" | sha256sum -c -
adb install "$RUNNER_TEMP/old-2.0.2.apk"
adb shell am start -W -n pro.veor.phantompdf/.MainActivity
sleep 2
adb shell pidof pro.veor.phantompdf
adb install -r "$APK"
adb shell dumpsys package pro.veor.phantompdf | grep -F 'versionCode=10'
adb shell am start -W -n pro.veor.phantompdf/.MainActivity
sleep 3
adb shell pidof pro.veor.phantompdf
echo "PASS: signed 2.0.2 -> 2.1.0 upgrade and startup on Android 17"
