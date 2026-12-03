#!/usr/bin/env bash
set -euo pipefail
SDK="${ANDROID_HOME:?Android SDK missing}"
IMAGE='system-images;android-37.0;google_apis;x86_64'
SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
if [ ! -x "$SDKMANAGER" ]; then
  SDKMANAGER=$(find "$SDK/cmdline-tools" -type f -name sdkmanager -print | sort -V | tail -1)
fi
test -x "$SDKMANAGER"
export PATH="$(dirname "$SDKMANAGER"):$SDK/platform-tools:$PATH"
"$SDKMANAGER" --install "platform-tools" "emulator" "$IMAGE"
printf 'no\n' | avdmanager create avd --force --name phantom37 --package "$IMAGE" --device pixel_7
adb start-server
"$SDK/emulator/emulator" -avd phantom37 -no-window -gpu swiftshader_indirect -no-snapshot -no-audio -no-boot-anim -camera-back none -camera-front none -no-metrics -memory 4096 > "$RUNNER_TEMP/emulator.log" 2>&1 &
EMU_PID=$!
cleanup() {
  RESULT=$?
  if (( RESULT != 0 )); then
    tail -100 "$RUNNER_TEMP/emulator.log" || true
    adb logcat -d -t 300 || true
  fi
  adb emu kill || kill "$EMU_PID" || true
}
trap cleanup EXIT
timeout 360 adb wait-for-device
# API 37 reports boot_completed before input and PackageManager services are ready.
READY=0
for i in $(seq 1 150); do
  if [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] &&
     adb shell cmd package list packages >/dev/null 2>&1 &&
     adb shell service check input 2>/dev/null | grep -q ': found'; then
     READY=$((READY+1))
     if (( READY >= 3 )); then break; fi
  else READY=0
  fi
  sleep 3
done
test "$READY" -ge 3
for i in $(seq 1 10); do
  if adb shell input keyevent 82; then break; fi
  sleep 4
done
adb shell getprop ro.build.version.sdk
adb shell getprop ro.build.version.release
bash tests/emulator-release.sh
