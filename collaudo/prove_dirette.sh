#!/usr/bin/env bash
# Esegue nel telefono collegato le prove di app/src/androidTest. Uso: prove_dirette.sh app.apk prove.apk cartella
set -uo pipefail
OUT="$3"; mkdir -p "$OUT"
export PATH="$ANDROID_HOME/platform-tools:$PATH"
adb install -r "$1" && adb install -r "$2" || exit 1
adb logcat -c
P=com.nico.pixelprocam
T=com.nico.gcampro.test/androidx.test.runner.AndroidJUnitRunner
M=$P.ZoomViewfinderTest#miniatureFollowsThePhoneWithoutTouchingTheCamera
: > "$OUT/strumento.txt"
for giro in 1 2; do adb shell am instrument -w -r -e class $M $T >> "$OUT/strumento.txt"; done
adb shell am instrument -w -r -e class $P.FusionGlTest,$M $T >> "$OUT/strumento.txt"
adb shell am instrument -w -r -e class $P.PortraitTest,$M $T >> "$OUT/strumento.txt"
adb shell am instrument -w -r -e class $P.DirectCameraTest,$M $T >> "$OUT/strumento.txt"
adb logcat -d -v time > "$OUT/log.txt"
# Le immagini che le prove hanno lasciato da guardare
adb pull /sdcard/Android/data/com.nico.gcampro/files/prove "$OUT/" > /dev/null 2>&1 || true
python3 - "$OUT" <<'PY'
import os, re, sys
out = sys.argv[1]
text = open(f'{out}/strumento.txt').read()
rows, cur = [], {}
for block in re.split(r'INSTRUMENTATION_STATUS_CODE: (-?\d+)\n', text)[:-1]:
    if re.fullmatch(r'-?\d+', block):
        if block != '1' and cur.get('test'):
            state = {'0': 'ok', '-3': 'saltata', '-4': 'saltata'}.get(block, 'FALLITA')
            rows.append((cur['test'], state, cur.get('stack', '')[:300].replace('\n', ' ') if state != 'ok' else ''))
        cur = {}
    else:
        for m in re.finditer(r'INSTRUMENTATION_STATUS: (\w+)=(.*?)(?=\nINSTRUMENTATION_|\Z)', block, re.S):
            cur[m.group(1)] = m.group(2).strip()
bad = [r for r in rows if r[1] == 'FALLITA']
report = f"### Prove dirette della fotocamera: {sum(r[1] == 'ok' for r in rows)} su {len(rows)} superate\n\n| Prova | Esito | Nota |\n|---|---|---|\n"
report += '\n'.join('| ' + ' | '.join(r) + ' |' for r in rows) + '\n\n'
report += '\n'.join('- ' + x.split('): ', 1)[-1].strip() for x in open(f'{out}/log.txt', errors='replace') if 'GcamProTest' in x)
print(report)
if os.environ.get('GITHUB_STEP_SUMMARY'):
    open(os.environ['GITHUB_STEP_SUMMARY'], 'a').write(report + '\n')
sys.exit(1 if bad or not rows else 0)
PY
