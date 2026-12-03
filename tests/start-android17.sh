#!/usr/bin/env bash
set -euo pipefail
SDK="${ANDROID_HOME:?Android SDK missing}"
IMAGE="${ANDROID_TEST_IMAGE:-system-images;android-37.0;aosp_atd;x86_64}"
SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
if [ ! -x "$SDKMANAGER" ]; then
  SDKMANAGER=$(find "$SDK/cmdline-tools" -type f -name sdkmanager -print | sort -V | tail -1)
fi
test -x "$SDKMANAGER"
export PATH="$(dirname "$SDKMANAGER"):$SDK/platform-tools:$PATH"
"$SDKMANAGER" --install "platform-tools" "emulator" "$IMAGE"
# Use the same explicit AVD location for both tools; runners may define different Android homes.
export ANDROID_USER_HOME="$RUNNER_TEMP/phantom-android"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
printf 'no\n' | avdmanager create avd --force --name phantom37 --package "$IMAGE" --device pixel_7 --path "$ANDROID_AVD_HOME/phantom37.avd"
if [ ! -f "$ANDROID_AVD_HOME/phantom37.ini" ]; then
  # avdmanager can write the registration ini to its legacy Android home.
  LEGACY="$HOME/.android/avd/phantom37.ini"
  if [ -f "$LEGACY" ]; then cp "$LEGACY" "$ANDROID_AVD_HOME/phantom37.ini"; fi
fi
test -f "$ANDROID_AVD_HOME/phantom37.ini"
CONFIG="$ANDROID_AVD_HOME/phantom37.avd/config.ini"
test -f "$CONFIG"
sed -i '/^disk.dataPartition.size=/d' "$CONFIG"
printf '\ndisk.dataPartition.size=8192M\n' >> "$CONFIG"
"$SDK/emulator/emulator" -list-avds | grep -Fx phantom37
adb start-server
CAMERA=none
if [[ "${SCREENSHOTS_ONLY:-0}" == 1 ]]; then CAMERA=virtualscene; fi
"$SDK/emulator/emulator" -avd phantom37 -no-window -gpu swiftshader_indirect -no-snapshot -no-audio -no-boot-anim -camera-back "$CAMERA" -camera-front none -no-metrics -memory 3072 -cores 2 -partition-size 8192 > "$RUNNER_TEMP/emulator.log" 2>&1 &
EMU_PID=$!
cleanup() {
  RESULT=$?
  if (( RESULT != 0 )); then
    tail -100 "$RUNNER_TEMP/emulator.log" || true
    timeout 15 adb logcat -d -t 300 || true
  fi
  timeout 10 adb emu kill || kill "$EMU_PID" || true
}
trap cleanup EXIT
sleep 5
kill -0 "$EMU_PID"
timeout 180 adb wait-for-device
# API 37 reports boot_completed before input and PackageManager services are ready.
READY=0
LAST_PID=""
for i in $(seq 1 150); do
  PID=$(timeout 10 adb shell pidof system_server 2>/dev/null | tr -d '\r' || true)
  if [ "$(timeout 10 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] &&
     timeout 10 adb shell cmd package list packages >/dev/null 2>&1 &&
     timeout 10 adb shell service check input 2>/dev/null | grep -q ': found'; then
    if [ -n "$PID" ] && [ "$PID" = "$LAST_PID" ]; then
      READY=$((READY+1))
    else
      READY=1
    fi
    LAST_PID="$PID"
    echo "Android system_server $PID stable check $READY/10"
    if (( READY >= 10 )); then break; fi
  else
    READY=0
    LAST_PID=""
  fi
  kill -0 "$EMU_PID"
  sleep 3
done
test "$READY" -ge 10
for i in $(seq 1 10); do
  if adb shell input keyevent 82; then break; fi
  sleep 4
done
adb shell getprop ro.build.version.sdk
adb shell getprop ro.build.version.release
adb shell df -h /data
FREE_KB=$(adb shell df -k /data | tail -1 | awk '{print $4}' | tr -d '\r')
test "$FREE_KB" -ge 1048576
bash tests/emulator-release.sh
