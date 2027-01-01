#!/usr/bin/env bash
# Mette nell'APK di prova l'elenco del codice da preparare già durante l'installazione (baseline-prof.txt).
# Il Play Store lo manda al telefono insieme all'app; un APK scaricato no, e finché il telefono non lo prepara da solo, di notte,
# i primi gesti girano a freddo. Uso: profilo_dentro.sh app.apk cartella_baselineProfiles
set -euo pipefail
APK="$(realpath "$1")"
DM="$(find "$2" -path '*/0/*.dm' 2>/dev/null | head -1)"
[ -n "$DM" ] || { echo "nessun profilo in $2"; find "$(dirname "$2")" -maxdepth 3 | head -20; exit 1; }
DM="$(realpath "$DM")"
TOOLS="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)"
KEY="$(realpath app/prova.keystore)"
WORK="$(mktemp -d)"
cd "$WORK"
unzip -qo "$DM" primary.prof
mkdir -p assets/art-profile
mv primary.prof assets/art-profile/baseline.prof
cp "$APK" dentro.apk
zip -q -0 dentro.apk assets/art-profile/baseline.prof
"$TOOLS/zipalign" -f -P 16 4 dentro.apk pronto.apk
"$TOOLS/apksigner" sign --ks "$KEY" --ks-key-alias prova --ks-pass pass:android --key-pass pass:android pronto.apk
"$TOOLS/apksigner" verify pronto.apk
mv pronto.apk "$APK"
echo "profilo nell'APK: $(stat -c %s assets/art-profile/baseline.prof) byte"
