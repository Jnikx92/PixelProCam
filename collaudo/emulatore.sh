#!/usr/bin/env bash
# Crea e avvia un telefono Android emulato. Uso: emulatore.sh API [profilo] [fotocamera posteriore] [variante immagine]
set -euo pipefail
API="$1"; PROFILE="${2:-pixel_7_pro}"; CAM="${3:-emulated}"; TAG="${4:-google_apis}"
BIN="$ANDROID_HOME/cmdline-tools/latest/bin"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
IMG="system-images;android-$API;$TAG;x86_64"
yes | "$BIN/sdkmanager" --licenses >/dev/null 2>&1 || true
"$BIN/sdkmanager" --install "emulator" "platform-tools" "$IMG" >/dev/null
echo no | "$BIN/avdmanager" create avd --force -n tel -k "$IMG" -d "$PROFILE" >/dev/null
INI="$HOME/.android/avd/tel.avd/config.ini"
[ -f "$INI" ] || INI="$HOME/.config/.android/avd/tel.avd/config.ini"
{
  echo "hw.ramSize=3584"; echo "hw.cpu.ncore=$(nproc)"; echo "disk.dataPartition.size=6G"
  echo "hw.camera.back=$CAM"; echo "hw.camera.front=emulated"; echo "hw.keyboard=yes"; echo "vm.heapSize=512"
} >> "$INI"
nohup "$ANDROID_HOME/emulator/emulator" -avd tel -no-window -no-snapshot -no-boot-anim -gpu swiftshader_indirect \
  -camera-back "$CAM" -camera-front emulated -memory 3584 -no-metrics ${EMU_EXTRA:-} > "${RUNNER_TEMP:-/tmp}/emulatore.log" 2>&1 &
timeout 420 adb wait-for-device
for _ in $(seq 1 150); do
  [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && break
  sleep 2
done
[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ] || { tail -40 "${RUNNER_TEMP:-/tmp}/emulatore.log"; exit 1; }
sleep 6
adb root >/dev/null 2>&1 || true
sleep 3
adb wait-for-device
adb shell 'input keyevent 82; wm dismiss-keyguard' || true
adb shell getprop ro.build.fingerprint
