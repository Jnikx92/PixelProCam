#!/usr/bin/env bash
# Prepara la macchina di GitHub, poi crea e avvia un telefono Android emulato.
# Uso: emulatore.sh API [profilo] [fotocamera posteriore] [variante immagine]
set -euo pipefail
API="$1"; PROFILE="${2:-pixel_7_pro}"; CAM="${3:-emulated}"; TAG="${4:-google_apis}"
if [ "${GITHUB_ACTIONS:-}" = "true" ]; then
  # Accesso alla virtualizzazione, strumenti per le prove e spazio su disco (Android 17 da solo occupa molti GB)
  echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules >/dev/null
  sudo udevadm control --reload-rules; sudo udevadm trigger --name-match=kvm
  (sudo timeout 150 apt-get install -y -qq ffmpeg || (sudo timeout 90 apt-get update -qq; sudo timeout 200 apt-get install -y -qq ffmpeg)) >/dev/null 2>&1 || true
  pip install --quiet numpy pillow --break-system-packages || pip install --quiet numpy pillow
  sudo rm -rf /usr/share/dotnet /opt/ghc /usr/local/.ghcup /usr/local/share/powershell /usr/local/lib/android/sdk/ndk /usr/share/swift /opt/hostedtoolcache/CodeQL
  echo "$ANDROID_HOME/platform-tools" >> "$GITHUB_PATH"
fi
# Da Android 16 il disegnatore solito del telefono emulato si chiude da solo quando si applica uno stile
case "$API" in 36*|37*) GPU=swangle_indirect ;; *) GPU=swiftshader_indirect ;; esac
BIN="$ANDROID_HOME/cmdline-tools/latest/bin"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"
IMG="system-images;android-$API;$TAG;x86_64"
yes | "$BIN/sdkmanager" --licenses >/dev/null 2>&1 || true
# Ogni tanto lo scaricamento si interrompe a metà: si riprova
for volta in 1 2 3; do
  "$BIN/sdkmanager" --install "emulator" "platform-tools" "$IMG" >/dev/null && break
  [ "$volta" = 3 ] && exit 1
  sleep 10
done
echo no | "$BIN/avdmanager" create avd --force -n tel -k "$IMG" -d "$PROFILE" >/dev/null
INI="$ANDROID_AVD_HOME/tel.avd/config.ini"
# Stesso schermo in dp ma con un quarto dei pixel: qui disegna il processore e a piena risoluzione va a 2 fotogrammi al secondo
sed -i -E '/^(hw\.lcd\.|hw\.ramSize|hw\.cpu\.ncore|hw\.camera|hw\.keyboard|vm\.heapSize|disk\.dataPartition|skin\.|showDeviceFrame)/d' "$INI"
{
  echo "hw.lcd.width=${SCHERMO_L:-720}"; echo "hw.lcd.height=${SCHERMO_A:-1560}"; echo "hw.lcd.density=280"; echo "skin.name=${SCHERMO_L:-720}x${SCHERMO_A:-1560}"; echo "skin.path=_no_skin"
  echo "hw.ramSize=3584"; echo "hw.cpu.ncore=$(nproc)"; echo "disk.dataPartition.size=4G"
  echo "hw.camera.back=$CAM"; echo "hw.camera.front=emulated"; echo "hw.keyboard=yes"; echo "vm.heapSize=512"
} >> "$INI"
nohup "$ANDROID_HOME/emulator/emulator" -avd tel -no-window -no-snapshot -no-boot-anim -gpu "$GPU" \
  -camera-back "$CAM" -camera-front emulated -memory 3584 -no-metrics ${EMU_EXTRA:-} > "${RUNNER_TEMP:-/tmp}/emulatore.log" 2>&1 &
EMU=$!
for _ in $(seq 1 200); do
  adb get-state 2>/dev/null | grep -q device && break
  kill -0 $EMU 2>/dev/null || { cat "${RUNNER_TEMP:-/tmp}/emulatore.log"; exit 1; }
  sleep 2
done
for _ in $(seq 1 240); do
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
adb shell 'settings put global window_animation_scale 0; settings put global transition_animation_scale 0' || true
# Lettore dello schermo per collaudo.py
TMP="${RUNNER_TEMP:-/tmp}/schermo"
mkdir -p "$TMP"
JAR=$(ls -d "$ANDROID_HOME"/platforms/android-*/android.jar | sort -V | tail -1)
D8=$(ls -d "$ANDROID_HOME"/build-tools/*/d8 | sort -V | tail -1)
javac -nowarn -source 11 -target 11 -cp "$JAR" -d "$TMP" "$(dirname "$0")/Schermo.java" &&
  "$D8" --min-api 29 --output "${RUNNER_TEMP:-/tmp}/schermo.jar" "$TMP"/Schermo*.class && ls -l "${RUNNER_TEMP:-/tmp}/schermo.jar" || echo "lettore veloce non compilato: si usa uiautomator"
