#!/usr/bin/env python3
"""
Collaudo di GcamPro su un telefono (emulato o vero) collegato con adb.

Usa l'app dall'esterno, come farebbe una persona: tocca i pulsanti, scatta, registra, ruota, mette in pausa.
Dopo ogni prova controlla che il processo sia ancora vivo, che il mirino non sia nero e che i file salvati siano
validi. Non serve un APK speciale: prova lo stesso APK che si installa sul telefono.

  python3 collaudo.py --pkg com.nico.gcampro.prova --apk GcamPro.apk --out risultati [--solo foto,video] [--monkey 3000]
"""
import argparse
import io
import json
import os
import queue
import re
import struct
import subprocess
import sys
import threading
import time
import traceback
import xml.etree.ElementTree as ET

import numpy as np
from PIL import Image, ImageOps

ACTIVITY = "com.nico.pixelprocam.MainActivity"
PREFS = "gcampro_prefs"


# Tasti che non hanno un identificativo proprio: si trovano con le parole che dicono a chi usa TalkBack
SPOKEN = {
    "btnPrimaryPhoto": "Foto", "btnPrimaryVideo": "Video",
    "btnModeNight": "Modalità Notturna", "btnModePortrait": "Modalità Ritratto", "btnModePhotoStd": "Modalità Foto",
    "btnMacroAuto": "Macro: Auto", "btnMacroOn": "Macro: On", "btnMacroOff": "Macro: Off", "btnVideoNight": "Modalità Notturno", "btnVideoStd": "Modalità Video",
    "btnLens07x": "Zoom 0,7×", "btnLens05x": "Zoom 0,5×", "btnLens1x": "Zoom 1×", "btnLens14x": "Zoom 1,4×", "btnLens2x": "Zoom 2×",
    "btnLens5x": "Zoom 5×", "btnLens10x": "Zoom 10×",
    "btnCloseSettings": "Chiudi le impostazioni", "btnMore": "Altro", "btnManual": "Manuale",
    "btnRatio43": "Proporzioni: 4:3", "btnRatio169": "Proporzioni: 16:9",
    "btnSettingsTimer0": "Timer: Off", "btnSettingsTimer3": "Timer: 3",
    "btnSettingsFlashOn": "Flash: On", "btnSettingsFlashOff": "Flash: Off",
    "btnRes12Mp": "Dettaglio: 12 MP", "btnRes50Mp": "Dettaglio: 50 MP",
    "btnSettingsRawOn": "RAW: On", "btnSettingsRawOff": "RAW: Off",
    "btnSettingsVidFhd": "Risoluzione: FHD", "btnSettingsVid4k": "Risoluzione: 4K",
    "btnSettingsFps24": "f/s: 24", "btnSettingsFps30": "f/s: 30", "btnSettingsFps60": "f/s: 60",
    "btnSettingsHdrOn": "HDR: On", "btnSettingsHdrOff": "HDR: Off",
    "btnSettingsExportDiag": "Condividi", "switchUhdr": "Ultra HDR", "switchShadows": "Ombre aperte", "switchLevel": "Livella",
    "toolLight": "Luce", "toolShadows": "Ombre", "toolWhite": "Bianco", "toolFocus": "Fuoco", "toolTime": "Tempo", "toolIso": "ISO",
    "badgeManual": "Manuale: tocca per spegnere",
}
# Stanno nella pagina "Altro", non nel pannello
ON_MORE_PAGE = ("btnSettingsExportDiag", "switchUhdr", "switchShadows", "switchLevel")


class Fail(Exception):
    pass


class Skip(Exception):
    pass


def run(args, timeout=60, binary=False):
    p = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout)
    return p.stdout if binary else p.stdout.decode("utf-8", "replace")


class Row:
    """Un elemento dello schermo letto da Schermo.java, con gli stessi campi di quello di uiautomator."""

    def __init__(self, line):
        f = line.split("\t")
        self.id = f[0].split("/")[-1]
        self.text, self.desc, self.pkg, self.cls = f[1:5]
        self.enabled = f[5].startswith("1")
        self.selected = f[5].endswith("s")
        self.l, self.t, self.r, self.b = map(int, f[6:10])
        self.cx, self.cy = (self.l + self.r) // 2, (self.t + self.b) // 2
        self.w, self.h = self.r - self.l, self.b - self.t


class Node:
    def __init__(self, e):
        self.id = e.get("resource-id", "").split("/")[-1]
        self.text = e.get("text", "")
        self.desc = e.get("content-desc", "")
        self.pkg = e.get("package", "")
        self.cls = e.get("class", "")
        self.enabled = e.get("enabled") == "true"
        self.selected = e.get("selected") == "true"
        m = re.match(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", e.get("bounds", "[0,0][0,0]"))
        self.l, self.t, self.r, self.b = map(int, m.groups())

    @property
    def cx(self):
        return (self.l + self.r) // 2

    @property
    def cy(self):
        return (self.t + self.b) // 2

    @property
    def w(self):
        return self.r - self.l

    @property
    def h(self):
        return self.b - self.t


class FastScreen:
    """Lettura dello schermo in una frazione di secondo, con il piccolo programma Schermo.java che resta nel telefono."""

    def __init__(self, jar):
        run(["adb", "push", jar, "/data/local/tmp/schermo.jar"])
        self.proc = None

    def open(self):
        self.proc = subprocess.Popen(
            ["adb", "shell", "CLASSPATH=/data/local/tmp/schermo.jar app_process /system/bin Schermo"],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        self.lines = queue.Queue()

        def pump(out, q):
            for raw in iter(out.readline, b""):
                q.put(raw.decode("utf-8", "replace").rstrip("\r\n"))
            q.put(None)
        threading.Thread(target=pump, args=(self.proc.stdout, self.lines), daemon=True).start()

    def close(self):
        if self.proc:
            self.proc.kill()
            self.proc = None
        # Nel telefono resterebbe acceso, e Android accetta un lettore dello schermo alla volta
        run(["adb", "shell", "pkill -f Schermo"], 15)

    def read(self, timeout=30):
        if self.proc is None or self.proc.poll() is not None:
            self.open()
        self.proc.stdin.write(b"d\n")
        self.proc.stdin.flush()
        rows, end = [], time.time() + timeout
        while True:
            try:
                line = self.lines.get(timeout=max(0.1, end - time.time()))
            except queue.Empty:
                self.close()
                raise Fail("lettura dello schermo: nessuna risposta")
            if line is None:
                self.close()
                raise Fail("lettura dello schermo: " + " ".join(rows)[-300:])
            if line == "--fine--":
                return rows
            rows.append(line)


class Phone:
    fast = None

    def __init__(self, pkg, out):
        self.pkg = pkg
        self.out = out
        self.shots = 0
        self.api = int(self.sh("getprop ro.build.version.sdk").strip() or 0)

    # ---------- adb ----------
    def sh(self, cmd, timeout=60):
        return run(["adb", "shell", cmd], timeout)

    def pull(self, src, dst):
        run(["adb", "pull", src, dst], 120)
        return dst if os.path.exists(dst) else None

    def screen(self):
        for _ in range(3):
            raw = run(["adb", "exec-out", "screencap", "-p"], 60, binary=True)
            i = raw.find(b"\x89PNG")
            if i >= 0:
                try:
                    return Image.open(io.BytesIO(raw[i:])).convert("RGB")
                except Exception:
                    pass
            time.sleep(0.5)
        raise Fail("schermata non leggibile")

    def snap(self, name):
        self.shots += 1
        img = self.screen()
        img.thumbnail((620, 1400))
        img.save(os.path.join(self.out, f"{self.shots:03d}_{name}.jpg"), quality=80)

    def dump(self, tries=4):
        nodes = self.read_screen(tries)
        wait = next((n for n in nodes if n.id == "aerr_wait"), None)
        if wait and not any("GcamPro" in n.text for n in nodes):
            self.tap_xy(wait.cx, wait.cy)
            time.sleep(1.5)
            nodes = self.read_screen(tries)
        return nodes

    def read_screen(self, tries):
        last = ""
        end = time.time() + 25
        for k in range(40 if self.fast else 0):
            if k > 2 and time.time() > end:
                break
            try:
                # Con lo schermo che cambia, o un'app che si sta aprendo, può non esserci ancora niente da leggere
                rows = [Row(x) for x in self.fast.read() if x.count("\t") == 9]
                if rows:
                    return rows
                last = "schermo vuoto"
            except (Fail, OSError) as e:
                last = str(e)
            time.sleep(0.5)
        if self.fast:
            # Solo per questa volta: con uiautomator ogni lettura dura secondi, e tutte le prove dopo diventerebbero il doppio più lente
            print("  lettura veloce non riuscita, questa volta uso uiautomator:", last[:300], flush=True)
            self.fast.close()
        for _ in range(tries):
            last = self.sh("uiautomator dump /sdcard/ui.xml 2>&1; cat /sdcard/ui.xml", 60)
            i = last.find("<?xml")
            if i >= 0 and "ERROR" not in last[:i]:
                try:
                    root = ET.fromstring(last[i:last.rfind(">") + 1])
                    return [Node(e) for e in root.iter("node")]
                except ET.ParseError:
                    pass
            time.sleep(0.6)
        raise Fail("schermo non leggibile da uiautomator: " + last[:160].replace("\n", " "))

    def find(self, rid, nodes=None):
        """[rid]: l'identificativo di una vista, oppure un nome di SPOKEN (dalla 6.17 molti tasti sono disegni con una voce)."""
        said = SPOKEN.get(rid)
        for n in nodes if nodes is not None else self.dump():
            if (n.desc == said if said else n.id == rid) and n.w > 2 and n.h > 2:
                return n
        return None

    def wait_id(self, rid, sec=8):
        end = time.time() + sec
        while time.time() < end:
            n = self.find(rid)
            if n:
                return n
            time.sleep(0.4)
        raise Fail(f"'{rid}' non compare sullo schermo")

    def tap_xy(self, x, y):
        self.sh(f"input tap {int(x)} {int(y)}")

    def tap(self, rid, sec=8, settle=0.8):
        n = self.wait_id(rid, sec)
        self.tap_xy(n.cx, n.cy)
        time.sleep(settle)
        return n

    def swipe(self, x1, y1, x2, y2, ms):
        self.sh(f"input swipe {int(x1)} {int(y1)} {int(x2)} {int(y2)} {int(ms)}", 60 + ms // 1000)

    # ---------- app ----------
    def pid(self):
        return self.sh(f"pidof {self.pkg}").strip().split(" ")[0]

    def start(self, wait=4.0, extra=""):
        r = self.sh(f"am start -W -n {self.pkg}/{ACTIVITY} {extra}")
        time.sleep(wait)
        return r

    def stop(self):
        # Anche l'elenco delle app per condividere, se un tocco della prova precedente l'ha aperto: resterebbe davanti a tutto
        self.sh(f"am force-stop com.android.intentresolver; am force-stop {self.pkg}")
        time.sleep(0.8)

    # Il mirino a zoom fluido lo disegna la scheda grafica, che qui è il processore: ogni immagine costa cento volte più
    # che su un telefono e l'app risponde in ritardo. Lo si prova a parte (gruppo "zoom"); il resto usa quello classico
    fluid = True

    def fresh(self, clear=False):
        """Riparte da capo, con le impostazioni predefinite se [clear]."""
        self.stop()
        if clear:
            self.sh(f"pm clear {self.pkg}")
            self.grant()
            self.unusual()
        self.viewfinder_kind()
        self.start()
        self.vf = None
        if self.fluid and self.api >= 30:
            time.sleep(9)  # la prima volta la scheda grafica finta prepara i programmi per diversi secondi

    # Davanti i telefoni emulati hanno una lampada finta: senza, si prova il flash fatto con lo schermo
    front_lamp = True

    # Su un telefono emulato lento tra un tocco e l'altro passa anche mezzo minuto: gli stili si toglierebbero da soli a metà prova
    patient_styles = True

    def viewfinder_kind(self):
        """Scrive nelle impostazioni salvate le chiavi che servono solo alle prove. Serve adb root, che sull'emulatore c'è."""
        d = f"/data/data/{self.pkg}/shared_prefs"
        f = f"{d}/{PREFS}.xml"
        old = self.sh(f"cat {f} 2>/dev/null")
        lines = [f'<boolean name="collaudo_zoom_fluido" value="{str(self.fluid).lower()}" />',
                 f'<boolean name="collaudo_senza_lampada" value="{str(not self.front_lamp).lower()}" />',
                 f'<boolean name="collaudo_stili_pazienti" value="{str(self.patient_styles).lower()}" />']
        if all(x in old for x in lines):
            return
        body = re.sub(r'\s*<boolean name="collaudo_[^>]*/>', "", old) if "<map>" in old else \
            "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n</map>\n"
        body = body.replace("<map>", "<map>\n    " + "\n    ".join(lines), 1)
        tmp = os.path.join(self.out, "prefs.xml")
        with open(tmp, "w") as fh:
            fh.write(body)
        run(["adb", "push", tmp, "/data/local/tmp/prefs.xml"], 30)
        os.remove(tmp)
        self.sh(f"mkdir -p {d}; cp /data/local/tmp/prefs.xml {f}; U=$(stat -c %u /data/data/{self.pkg}); "
                f"chown $U:$U {d} {f}; chmod 771 {d}; chmod 660 {f}; restorecon -R {d}")

    def unusual(self):
        """
        Un telefono regolato in modo insolito, se chiesto: SENZA_ANIMAZIONI (voce "Rimuovi animazioni" dell'accessibilità) e LINGUA
        (per esempio ar-EG, che si scrive da destra a sinistra). Il 2/1/2027 con le animazioni spente l'app si chiudeva passando a Video.
        """
        if os.environ.get("SENZA_ANIMAZIONI"):
            for k in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
                self.sh(f"settings put global {k} 0")
        if os.environ.get("LINGUA"):
            self.sh(f"cmd locale set-app-locales {self.pkg} --locales {os.environ['LINGUA']}")

    def grant(self, names=("CAMERA", "RECORD_AUDIO")):
        """Concede i permessi come fa la pagina Impostazioni di Android."""
        for p in names:
            self.sh(f"pm grant {self.pkg} android.permission.{p}")
            # Su Android 10 un rifiuto resta scritto anche qui, per l'intero utente dell'app: "pm grant" da solo non lo toglie
            self.sh(f"appops set --uid {self.pkg} {p} allow; appops set {self.pkg} {p} allow")

    def threads(self, dst):
        """Che cosa sta facendo ogni filo dell'app adesso: se qualcosa è bloccato, si vede dove."""
        if self.pid():
            self.sh(f"kill -3 {self.pid()}")
            time.sleep(3)
            self.pull("/data/anr/" + self.sh("ls -t /data/anr | head -1").strip(), dst)

    def focused(self):
        w = self.sh("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'")
        return self.pkg in w

    vf = None

    def viewfinder(self):
        if self.vf is None:
            n, end = None, time.time() + 12
            while not n:
                nodes = self.dump()
                n = self.find("previewView", nodes) or self.find("viewfinderCard", nodes) or self.find("viewfinderContent", nodes)
                if not n and time.time() > end:
                    raise Fail("mirino non presente; sullo schermo: " + ", ".join(sorted({x.pkg for x in nodes}))[:120])
                if not n:
                    time.sleep(0.7)
            self.vf = (n.l, n.t, n.r, n.b)
        return self.vf

    def vf_stats(self):
        """Luce media, contrasto e quanto cambia tra due fotogrammi (0 = immagine ferma)."""
        l, t, r, b = self.viewfinder()
        mx, my = (r - l) // 5, (b - t) // 5
        box = (l + mx, t + my, r - mx, b - my)
        a = np.asarray(self.screen().crop(box).convert("L"), dtype=np.float32)
        time.sleep(0.35)
        c = np.asarray(self.screen().crop(box).convert("L"), dtype=np.float32)
        return float(c.mean()), float(c.std()), float(np.abs(a - c).mean())

    def check_live(self, what, sec=8, moving=False, flat=False):
        """Il mirino deve mostrare un'immagine entro [sec] secondi. [flat]: a zoom alto può essere una tinta sola."""
        end = time.time() + sec
        started = time.time()
        while True:
            m, s, d = self.vf_stats()
            if (s > 4.0 or flat and m > 12.0) and m > 4.0 and (not moving or d > 0.15):
                return f"{what}: mirino vivo (luce {m:.0f}, contrasto {s:.0f}, movimento {d:.1f}, {time.time() - started:.1f}s)"
            if time.time() > end:
                self.snap("mirino_nero")
                raise Fail(f"{what}: mirino NERO o fermo (luce {m:.1f}, contrasto {s:.1f}, movimento {d:.2f})")
            time.sleep(0.4)

    # ---------- galleria ----------
    def media(self, kind="images"):
        out = self.sh(
            f"content query --uri content://media/external/{kind}/media "
            "--projection _id:_display_name:_data:width:height:_size:is_pending:orientation"
            + (":duration" if kind == "video" else "") + " --sort _id"
        )
        rows = {}
        for line in out.splitlines():
            m = re.match(r"Row: \d+ (.*)", line)
            if not m:
                continue
            d = dict(re.findall(r"(\w+)=(.*?)(?:, (?=\w+=)|$)", m.group(1)))
            rows[int(d["_id"])] = d
        return rows

    def wait_new(self, before, kind="images", count=1, sec=25):
        end = time.time() + sec
        new = {}
        while time.time() < end:
            new = {k: v for k, v in self.media(kind).items() if k not in before and v.get("is_pending", "0") in ("0", "NULL")}
            # Un video si vede in galleria già mentre si registra: è finito quando se ne conosce la durata. Guardarlo prima fa
            # ricordare ad Android una misura del file vecchia, e la copia risulta monca
            done = [v for v in new.values() if kind != "video" or v.get("duration", "NULL") not in ("NULL", "0", "")]
            if len(done) >= count:
                return done
            time.sleep(0.5)
        return list(new.values())

    def shoot(self, count=1, sec=25, tap=True):
        before = self.media()
        if tap:
            self.tap("btnShutter", settle=0.1)
        got = self.wait_new(before, "images", count, sec)
        if len(got) < count:
            raise Fail(f"foto salvate: {len(got)} su {count} entro {sec}s")
        return got

    def fetch(self, row, sec=12, direct=False):
        """
        Scarica il file quando ha smesso di cambiare (la versione elaborata sostituisce la prima). [direct] = dal disco del
        telefono emulato e non dalla galleria, che di un file appena chiuso può ricordare una misura vecchia.
        """
        if direct and row.get("_data"):
            row = dict(row, _data=row["_data"].replace("/storage/emulated/0/", "/data/media/0/"))
        last = -1
        end = time.time() + sec
        while time.time() < end:
            size = int(self.sh(f"stat -c %s '{row['_data']}'").strip().split("\n")[-1] or 0) if row.get("_data") else 0
            if size == last and size > 0:
                break
            last = size
            time.sleep(1.2)
        # La galleria a volte resta ferma alla misura del file appena aperto, zero: il disco dice la verità
        if last == 0 and not direct:
            return self.fetch(row, sec, direct=True)
        name = re.sub(r"[^\w.-]", "_", row["_display_name"])
        dst = os.path.join(self.out, "file_" + name)
        if not self.pull(row["_data"], dst):
            raise Fail(f"file non scaricabile: {row['_data']}")
        return dst

    # ---------- richieste alla fotocamera ----------
    def camera_state(self):
        return self.sh("dumpsys media.camera", 60)

    def last_request(self, cam_dump=None):
        """Valori dell'ultima richiesta arrivata davvero alla fotocamera."""
        d = cam_dump or self.camera_state()
        vals = {}
        i = d.find("Latest request sent")
        if i < 0:
            i = d.find("Last request sent")
        if i < 0:
            return vals
        seg = d[i:i + 60000]
        j = seg.find("Latest captured result")
        if j < 0:
            j = seg.find("Last captured result")
        seg = seg[: j if j > 0 else len(seg)]
        for m in re.finditer(r"android\.([\w.]+) \([0-9a-f]+\): (\w+)\[(\d+)\]\s*\n\s*\[(.*?)\]", seg, re.S):
            vals[m.group(1)] = " ".join(m.group(4).split())
        return vals

    def crashes(self):
        log = run(["adb", "logcat", "-d", "-v", "time"], 60)
        out = []
        lines = log.splitlines()
        for i, line in enumerate(lines):
            if "FATAL EXCEPTION" in line or ("ANR in " + self.pkg) in line or ("Fatal signal" in line and self.pkg[:15] in log):
                block = [x for x in lines[i:i + 45]]
                txt = "\n".join(block)
                if self.pkg in txt or "pixelprocam" in txt:
                    out.append(txt)
        return out

    def breathless(self, found):
        """
        I blocchi [found] sono tutti della scheda grafica finta? Il telefono emulato disegna con il processore: registrando di notte con
        la frontale una sola schermata può volerci tre secondi, e Android dice che l'app non risponde. Su un telefono non può succedere:
        il filo principale è fermo ad aspettare che si disegni ciò che ha già chiesto, non fa niente di suo.
        """
        if not found or any("ANR in" not in x for x in found):
            return False
        last = self.sh("ls -t /data/anr | grep '^anr_' | head -1").strip()
        if not last:
            return False
        here = os.path.join(self.out, "ultimo_blocco.txt")
        self.pull("/data/anr/" + last, here)
        try:
            story = open(here, errors="replace").read()
        except OSError:
            return False
        main = re.search(r'^"main" prio.*?(?=^\s*$|^")', story, re.S | re.M)
        return bool(main) and "nSyncAndDrawFrame" in main.group(0)


# =====================================================================================================
#  Prove
# =====================================================================================================
TESTS = []


def test(name, group):
    def deco(f):
        TESTS.append((name, group, f))
        return f
    return deco


def jpeg_info(path):
    img = Image.open(path)
    img.load()
    g = np.asarray(img.convert("L").resize((400, 300)), dtype=np.float32)
    ex = img.getexif()
    sub = ex.get_ifd(0x8769)
    iso = sub.get(0x8827)
    exp = sub.get(0x829A)
    return {
        "w": img.width, "h": img.height, "luce": round(float(g.mean()), 1), "contrasto": round(float(g.std()), 1),
        "iso": iso, "tempo": float(exp) if exp else None, "make": ex.get(0x010F), "model": ex.get(0x0110),
        "orient": ex.get(0x0112), "kb": os.path.getsize(path) // 1024,
    }


def good_photo(p, row, min_mp=0.0, flat=False):
    path = p.fetch(row)
    i = jpeg_info(path)
    if i["contrasto"] < 3 and not (flat and i["luce"] > 12) or i["luce"] < 3:
        raise Fail(f"foto nera o vuota: {i}")
    mp = i["w"] * i["h"] / 1e6
    if mp < min_mp:
        raise Fail(f"foto più piccola del previsto: {i['w']}x{i['h']} (attesi almeno {min_mp:.1f} MP)")
    return i


def fmt(i):
    return f"{i['w']}x{i['h']}, {i['kb']} KB, ISO {i['iso']}, tempo {i['tempo']}, orientamento {i['orient']}"


def max_jpeg(p, facing="back"):
    """La più grande foto JPEG 4:3 dichiarata dalla fotocamera (MP), letta dal sistema."""
    best = 0.0
    d = p.camera_state()
    for block in re.split(r"== Camera HAL device|== Camera device", d):
        f = re.search(r"android\.lens\.facing \([0-9a-f]+\): byte\[1\]\s*\n\s*\[(\w+)", block)
        if not f:
            continue
        if f.group(1).lower() != facing:
            continue
        m = re.search(r"android\.scaler\.availableStreamConfigurations \([0-9a-f]+\): int32\[\d+\](.*?)\n\s{4,}android\.", block, re.S)
        if not m:
            continue
        for row in re.finditer(r"\[(\d+) (\d+) (\d+) (OUTPUT|INPUT)", m.group(1)):
            fm, w, h, k = int(row.group(1)), int(row.group(2)), int(row.group(3)), row.group(4)
            if fm == 33 and k == "OUTPUT" and abs(max(w, h) / min(w, h) - 4 / 3) < 0.05:
                best = max(best, w * h / 1e6)
    return best


def open_settings(p):
    if not (p.find("settingsList") or p.find("morePage")):
        p.tap("btnCameraSettings", settle=1.2)
    # Nei video il telefono emulato disegna 3 immagini al secondo: il vetro ci mette molto più del solito ad aprirsi
    p.wait_id("settingsList", 30)


def close_settings(p):
    if p.find("morePage"):
        p.sh("input keyevent BACK")
        time.sleep(1.0)
    n = p.find("btnCloseSettings")
    if n:
        p.tap_xy(n.cx, n.cy)
        time.sleep(1.0)


def setting(p, rid, close=True, must=True):
    """Tocca una scelta delle impostazioni, o un interruttore della pagina Altro. Se non è in vista fa scorrere."""
    open_settings(p)
    if rid in ON_MORE_PAGE:
        p.tap("btnMore", settle=1.2)
    root = p.wait_id("rootLayout")
    for step in (0, 1, 1, -1, -1, -1):
        if step:
            box = p.find("morePage") or p.find("settingsList")
            if not box:
                # Lo schermo del telefono emulato a volte non si lascia leggere: si riprova
                time.sleep(2)
                continue
            a, b = box.t + box.h * 0.7, box.t + box.h * 0.35
            p.swipe(root.w * 0.3, a if step > 0 else b, root.w * 0.3, b if step > 0 else a, 400)
            time.sleep(0.7)
        nodes = p.dump()
        n, done = p.find(rid, nodes), p.find("btnCloseSettings", nodes)
        if n and (rid in ON_MORE_PAGE or not done or n.b <= done.t + 4):
            p.tap_xy(n.cx, n.cy)
            time.sleep(1.0)
            if close:
                close_settings(p)
            return True
    if close:
        close_settings(p)
    if must:
        raise Skip(f"«{SPOKEN.get(rid, rid)}» non disponibile su questo telefono")
    return False


def zoom_bar(p, nodes=None):
    """I numeri dello zoom sulla barra, da sinistra a destra."""
    nodes = p.dump() if nodes is None else nodes
    return sorted((n for n in nodes if n.desc.startswith("Zoom ") and n.w > 2 and n.h > 2), key=lambda n: n.l)


def check_bar(p, where, front=None, sec=8):
    """La barra dello zoom deve esserci, con i numeri giusti: davanti sono due, dietro almeno due e c'è il 2x."""
    end = time.time() + sec
    while True:
        names = [n.desc[5:] for n in zoom_bar(p)]
        if len(names) == 2 if front else len(names) >= 2 and (front is None or "2×" in names):
            return "|".join(names)
        if time.time() > end:
            p.snap("barra_zoom")
            raise Fail(f"{where}: numeri dello zoom {names or 'assenti'}")
        time.sleep(0.4)


def view(p):
    """Il mirino com'è adesso, senza la fascia dei pulsanti in basso (e altrettanto in alto, per restare centrati)."""
    l, t, r, b = p.viewfinder()
    k = int((b - t) * 0.13)
    return p.screen().crop((l, t + k, r, b - k)).convert("L")


def framing(a, b, same=False):
    """Di quanto va ingrandito il centro di [a] perché combaci con [b], e quanto si somigliano (1 = uguali). [same]: se
    combaciano anche così come sono vale quello; con una riga sola nell'immagine l'ingrandimento non si può dire."""
    best = (0.0, -1.0)
    plain = -1.0
    for k in range(-14, 19):
        ratio = 2 ** (k / 8)
        # Si confronta la parte centrale, così resta spazio per seguire la mano finta del telefono emulato
        fa, fb = (0.84 / ratio, 0.84) if ratio >= 1 else (0.84, 0.84 * ratio)

        def cut(img, f, dx, dy):
            w, h = img.width * f, img.height * f
            x, y = max(0.0, (img.width - w) / 2 + dx * w), max(0.0, (img.height - h) / 2 + dy * h)
            box = (x, y, min(img.width, x + w), min(img.height, y + h))
            g = np.asarray(img.resize((48, 48), Image.BILINEAR, box=box), dtype=np.float32)
            return (g - g.mean()) / (g.std() + 1)
        moved, still = (a, cut(b, fb, 0, 0)) if ratio >= 1 else (b, cut(a, fa, 0, 0))
        f = min(fa, fb)
        reach = min(0.12, (1 - f) / 2 / f)
        for dy in np.linspace(-reach, reach, 7):
            for dx in np.linspace(-reach, reach, 7):
                like = float((cut(moved, f, dx, dy) * still).mean())
                if k == 0:
                    plain = max(plain, like)
                if like > best[1]:
                    best = (ratio, like)
    return (1.0, plain) if same and plain > best[1] - 0.08 else best


def photo_as_seen(p, path, seen, where):
    """La foto deve inquadrare ciò che si vedeva nel mirino ([seen])."""
    img = ImageOps.exif_transpose(Image.open(path)).convert("L")
    if img.width > img.height:
        img = img.rotate(90, expand=True)
    img = img.resize((720, 960), Image.BILINEAR)
    k = int(img.height * 0.13)
    img = img.crop((0, k, img.width, img.height - k))
    ratio, like = max((framing(x, seen, True) for x in (img, ImageOps.mirror(img))), key=lambda r: r[1])
    if like > 0.6 and not 0.87 < ratio < 1.15:
        # La mano finta del telefono emulato si è mossa tra il mirino e lo scatto: si guarda anche com'è il mirino adesso
        ratio, like = max((framing(x, view(p), True) for x in (img, ImageOps.mirror(img))), key=lambda r: r[1])
    if like > 0.6 and not 0.87 < ratio < 1.15:
        p.snap("inquadratura")
        raise Fail(f"{where}: la foto non inquadra ciò che si vedeva (rapporto {ratio:.2f}, somiglianza {like:.2f})")
    return f"foto/mirino {ratio:.2f} ({like:.2f})"


def report(p):
    """Il rapporto tecnico che l'app salva in Download: dice tra l'altro che mirino sta usando e com'è andato lo zoom."""
    d = "/sdcard/Download/GcamPro"
    old = set(p.sh(f"ls {d} 2>/dev/null").split())
    setting(p, "btnSettingsExportDiag", close=False)
    text, end = "", time.time() + 25
    while time.time() < end and "ID apribili" not in text:
        time.sleep(1)
        new = [x for x in p.sh(f"ls {d} 2>/dev/null").split() if x not in old and x.endswith(".txt")]
        if new:
            text = p.sh(f"cat {d}/{new[-1]}")
    # La finestra "Condividi" di Android può comparire tardi: prima la si aspetta, poi si torna indietro solo finché c'è lei
    # davanti, o un Indietro di troppo chiuderebbe l'app
    end = time.time() + 12
    while time.time() < end and p.focused():
        time.sleep(0.7)
    time.sleep(1.5)
    end = time.time() + 25
    while time.time() < end and not (p.focused() and p.find("btnCloseSettings")):
        if not p.focused():
            p.sh("input keyevent BACK")
        time.sleep(2)
    close_settings(p)
    if "ID apribili" not in text:
        raise Fail("il rapporto tecnico non è stato salvato")
    return text


def told(text, name):
    m = re.search(r"^" + re.escape(name) + r": (.*)$", text, re.M)
    return m.group(1).strip() if m else ""


def must_be_fluid(p, where):
    """Il mirino in uso deve essere quello a zoom fluido, non quello classico di riserva."""
    text = report(p)
    kind = told(text, "Zoom sincronizzato")
    if not kind.startswith("attivo"):
        raise Fail(f"{where}: mirino classico ({kind}); eventi: " + " | ".join(re.findall(r"^Evento: (.*)$", text, re.M)[:4]))
    if "errori del disegno" in text:
        raise Fail(f"{where}: " + next(x.strip() for x in text.splitlines() if "errori del disegno" in x))
    return text


@test("Primo avvio senza permessi", "avvio")
def t_first(p):
    p.stop()
    p.sh(f"pm clear {p.pkg}")
    p.start(5)
    p.snap("primo_avvio")
    nodes = p.dump()
    ids = {n.id for n in nodes}
    if not ("btnGrantPermission" in ids or any("permission" in n.pkg for n in nodes)):
        raise Fail("nessuna richiesta di permesso visibile")
    # Risponde alle finestre di sistema come farebbe l'utente
    for _ in range(5):
        nodes = p.dump()
        b = next((n for n in nodes if n.id in (
            "permission_allow_foreground_only_button", "permission_allow_button", "permission_allow_one_time_button")), None)
        if not b:
            g = p.find("btnGrantPermission", nodes)
            if g and not any("permission" in n.pkg for n in nodes):
                p.tap_xy(g.cx, g.cy)
                time.sleep(1.5)
                continue
            break
        p.tap_xy(b.cx, b.cy)
        time.sleep(1.8)
    time.sleep(3)
    p.vf = None
    p.snap("permessi_dati")
    return p.check_live("dopo i permessi", 15)


@test("Avvio e mirino", "avvio")
def t_start(p):
    p.fresh(clear=True)
    p.stop()
    r = p.start(0.1)
    m = re.search(r"TotalTime: (\d+)", r)
    p.vf = None
    msg = p.check_live("avvio", 15)
    p.snap("avvio")
    return f"schermata pronta in {m.group(1) if m else '?'} ms; {msg}"


@test("Foto a 1x: risoluzione e dati", "foto")
def t_photo(p):
    p.fresh(clear=True)
    row = p.shoot()[0]
    top = max_jpeg(p)
    i = good_photo(p, row, top * 0.80 if top else 0)
    if not i["iso"] or not i["tempo"]:
        raise Fail(f"mancano ISO o tempo nei dati della foto: {i}")
    return f"{fmt(i)}; massimo dichiarato dalla fotocamera {top:.1f} MP"


@test("5 scatti di fila veloci", "foto")
def t_burst(p):
    p.fresh()
    before = p.media()
    n = p.wait_id("btnShutter")
    for _ in range(5):
        p.tap_xy(n.cx, n.cy)
        time.sleep(0.45)
    got = p.wait_new(before, count=5, sec=25)
    if not got:
        raise Fail("nessuna foto salvata")
    for r in got:
        good_photo(p, r)
    p.check_live("dopo la raffica")
    return f"{len(got)} foto valide da 5 tocchi in circa 3 secondi"


@test("Formato 16:9", "foto")
def t_169(p):
    p.fresh()
    setting(p, "btnRatio169")
    p.vf = None
    p.check_live("16:9")
    i = good_photo(p, p.shoot()[0])
    setting(p, "btnRatio43")
    p.vf = None
    r = max(i["w"], i["h"]) / min(i["w"], i["h"])
    if not 1.70 < r < 1.85:
        raise Fail(f"proporzioni sbagliate: {fmt(i)}")
    return fmt(i)


def mode_test(rid, label):
    def f(p):
        p.fresh()
        try:
            p.wait_id(rid, 15)
        except Fail:
            raise Skip("modalità non mostrata su questo telefono")
        p.tap(rid, settle=2.0)
        p.vf = None
        live = p.check_live(label, 10)
        p.snap("modo_" + rid)
        i = good_photo(p, p.shoot(sec=45)[0])
        p.check_live(label + " dopo lo scatto")
        p.tap("btnModePhotoStd", settle=1.5)
        p.check_live("ritorno a Foto")
        return f"{fmt(i)}; {live}"
    return f


for _rid, _label in (("btnModeNight", "Notturna"), ("btnModePortrait", "Ritratto")):
    test(f"Modalità {_label}", "modi")(mode_test(_rid, _label))


@test("Zoom: pulsanti e scatto a ogni passo", "zoom")
def t_zoom(p):
    p.fresh()
    done = []
    for rid in ("btnLens05x", "btnLens2x", "btnLens5x", "btnLens10x", "btnLens1x"):
        n = p.find(rid)
        if not n:
            continue
        p.tap_xy(n.cx, n.cy)
        time.sleep(1.4)
        p.check_live(rid, flat=True)
        time.sleep(1.5)
        seen = view(p)
        row = p.shoot()[0]
        i = good_photo(p, row, flat=True)
        done.append(f"{n.desc[5:]}: {i['w']}x{i['h']}, {photo_as_seen(p, p.fetch(row), seen, n.desc)}")
    if not done:
        raise Skip("nessun pulsante zoom")
    return "; ".join(done)


@test("Zoom con il dito fino al massimo e ritorno", "zoom")
def t_zoom_drag(p):
    p.fresh()
    n = p.find("btnOneHandZoom")
    if not n:
        raise Skip("cursore zoom non mostrato")
    for dy in (-600, 600, -900, 900):
        p.swipe(n.cx, n.cy, n.cx, max(60, n.cy + dy) if dy < 0 else n.cy + dy, 900)
        time.sleep(0.8)
        p.check_live(f"trascinamento {dy}", flat=True)
    p.swipe(n.cx, n.cy, n.cx, 80, 1500)
    time.sleep(1.5)
    p.snap("zoom_massimo")
    i = good_photo(p, p.shoot(sec=30)[0], flat=True)
    p.check_live("zoom massimo", flat=True)
    return fmt(i)


def asked_zoom(p):
    v = p.last_request().get("control.zoomRatio", "").split()
    return float(v[0]) if v else None


@test("Rientro con lo zoom: la fotocamera riprende da dov'era", "zoom")
def t_zoom_return(p):
    """Quando l'app si nasconde CameraX riporta lo zoom a 1x: al rientro le foto uscivano più larghe di ciò che si vedeva."""
    p.fresh()
    n = p.find("btnLens2x")
    if not n:
        raise Skip("nessun pulsante 2x")
    p.tap_xy(n.cx, n.cy)
    time.sleep(1.8)
    before = asked_zoom(p)
    if not before or before < 1.5:
        raise Skip(f"zoom chiesto alla fotocamera non leggibile ({before})")
    p.sh("input keyevent HOME")
    time.sleep(3)
    p.start(3)
    p.vf = None
    p.check_live("rientro", 12)
    after = asked_zoom(p)
    good_photo(p, p.shoot()[0])
    if not after or abs(after - before) > 0.05:
        raise Fail(f"prima di uscire {before}x, al rientro {after}x")
    return f"{before:.2f}x prima e dopo"


@test("Miniatura oltre 15x: mostra la vista ampia, anche dopo un'uscita", "zoom")
def t_miniature(p):
    if p.api < 30:
        raise Skip("prima di Android 11 il mirino è quello classico")
    p.fresh(clear=True)
    p.check_live("avvio", 12)
    time.sleep(2)
    l, t, r, b = p.viewfinder()
    wide = p.screen().crop((l, t, r, b))
    n = p.find("btnOneHandZoom")
    if not n:
        raise Skip("cursore zoom non mostrato")
    for _ in range(3):
        # Un telefono emulato che si blocca per qualche secondo perde metà del gesto e si ferma prima di 15x
        p.swipe(n.cx, n.cy, n.cx, 80, 1500)
        time.sleep(2)
        if p.find("zoomMinimapView"):
            break
    # Il riquadro inquadra un quinto del campo a 1x. Margini, rettangolo giallo e tasto in basso a destra non contano
    w, h = wide.width / 5, wide.height / 5
    x, y = (wide.width - w) / 2, (wide.height - h) / 2
    # La mano finta del telefono emulato intanto si muove: la stessa zona può trovarsi un po' più in là
    goods = [np.asarray(wide.crop((int(x + i * w), int(y + j * h), int(x + i * w + w), int(y + j * h + h))).resize((30, 40), Image.BILINEAR), dtype=np.float32)
             for i in np.linspace(-0.3, 0.3, 7) for j in np.linspace(-0.3, 0.3, 13)]
    use = np.zeros((40, 30), bool)
    use[4:36, 3:27] = True
    use[11:29, 8:22] = False
    use[29:, 18:] = False

    def look(what):
        end = time.time() + 10
        m = p.find("zoomMinimapView")
        while not m and time.time() < end:
            time.sleep(0.8)
            m = p.find("zoomMinimapView")
        if not m:
            raise Fail(f"{what}: la miniatura non compare")
        time.sleep(1.5)
        p.snap("miniatura_" + re.sub(r"\W+", "_", what))
        a = np.asarray(p.screen().crop((m.l, m.t, m.r, m.b)).resize((30, 40), Image.BILINEAR), dtype=np.float32)
        light, off = float(a[use].mean()), min(float(np.abs(a - good)[use].mean()) for good in goods)
        if light < 15 or off > 20:
            raise Fail(f"{what}: la miniatura non mostra la vista ampia (luce {light:.0f}, differenza {off:.0f})")
        return f"{what} luce {light:.0f}, differenza {off:.0f}"

    out = [look("aperta")]
    p.sh("input keyevent HOME")
    time.sleep(3)
    p.start(4)
    p.vf = None
    p.check_live("rientro", 12, flat=True)
    out.append(look("dopo il rientro"))
    good_photo(p, p.shoot(sec=30)[0], flat=True)
    return "; ".join(out)


@test("Passaggi tra modalità e fotocamere, ripresi dallo schermo", "zoom")
def t_filmed(p):
    """Il filmato resta tra i risultati. In nessun momento il mirino deve essere buio."""
    p.fresh(clear=True)
    p.check_live("avvio", 20)
    l, t, r, b = p.viewfinder()
    film, here = "/sdcard/passaggi.mp4", os.path.join(p.out, "passaggi.mp4")
    rec = subprocess.Popen(["adb", "shell", f"screenrecord --time-limit 120 --bit-rate 10000000 {film}"], stdout=subprocess.DEVNULL)
    time.sleep(2.5)
    began, steps = time.time(), []
    for rid in ("btnModeNight", "btnModePhotoStd", "btnModePortrait", "btnModePhotoStd", "btnPrimaryVideo", "btnVideoNight",
                "btnSwitchCamera", "btnPrimaryPhoto", "btnPrimaryVideo", "btnSwitchCamera", "btnPrimaryPhoto", "btnSwitchCamera", "btnSwitchCamera"):
        n = p.wait_id(rid, 25)
        steps.append(f"{time.time() - began:.2f} {rid}")
        p.tap_xy(n.cx, n.cy)
        time.sleep(3.2)
    p.sh("pkill -INT screenrecord")
    rec.wait(30)
    if not p.pull(film, here):
        raise Skip("questo telefono non registra lo schermo")
    size = p.screen().size
    raw = run(["ffmpeg", "-v", "error", "-i", here, "-vf", "fps=20,scale=90:195,format=gray", "-f", "rawvideo", "-"], 120, binary=True)
    f = np.frombuffer(raw, np.uint8)
    f = f[:len(f) // (90 * 195) * 90 * 195].reshape(-1, 195, 90)
    x0, x1 = int((l + (r - l) * 0.3) * 90 / size[0]), int((r - (r - l) * 0.3) * 90 / size[0])
    y0, y1 = int((t + (b - t) * 0.3) * 195 / size[1]), int((b - (b - t) * 0.3) * 195 / size[1])
    light = f[:, y0:y1, x0:x1].mean(axis=(1, 2))
    with open(os.path.join(p.out, "passaggi.txt"), "w") as fh:
        fh.write("\n".join(steps) + "\n\n" + "\n".join(f"{i / 20:.2f} {v:.0f}" for i, v in enumerate(light)))
    dark = [i / 20 for i, v in enumerate(light) if v < 12]
    if len(light) < 200:
        raise Skip(f"filmato troppo corto: {len(light)} immagini")
    if dark:
        raise Fail(f"mirino buio per {len(dark) / 20:.2f} s, da {dark[0]:.2f} s del filmato (tocchi: {', '.join(steps)})")
    return f"{len(steps)} passaggi, luce da {light.min():.0f} a {light.max():.0f}"


def copies(p):
    """Quante schermate dell'app ci sono, una sopra l'altra."""
    return len(records(p))


def records(p):
    """Le schermate vive dell'app. Quelle già chiuse (t-1, oppure f) Android le nomina ancora per un po' tra "l'ultima messa in pausa"."""
    out = p.sh("dumpsys activity activities")
    found = re.findall(r"ActivityRecord\{(\w+) u\d+ " + re.escape(p.pkg) + r"/(\S+) t(-?\d+)( f)?\}", out)
    return sorted({(r, name.split(".")[-1]) for r, name, task, gone in found if task != "-1" and not gone})


@test("Una sola schermata, da qualunque parte la si riapra", "ciclo")
def t_one_screen(p):
    """Aperta con il tasto di accensione e poi dall'icona, Android ne metteva una seconda copia sopra la prima."""
    p.stop()
    p.sh(f"am start -W -a android.media.action.STILL_IMAGE_CAMERA -p {p.pkg}")
    time.sleep(5)
    p.vf = None
    p.check_live("aperta come fotocamera del telefono", 20)
    seen = [copies(p)]
    for k in range(3):
        p.sh("input keyevent HOME")
        time.sleep(2.5)
        p.sh(f"monkey -p {p.pkg} -c android.intent.category.LAUNCHER 1")
        time.sleep(3.5)
        seen.append(copies(p))
    p.vf = None
    p.check_live("riaperta dall'icona", 20)
    p.sh(f"am start -W -a android.media.action.VIDEO_CAMERA -p {p.pkg}")
    time.sleep(4)
    seen.append(copies(p))
    p.vf = None
    p.check_live("chiamata per un video", 20)
    filming = "Registra" in (p.wait_id("btnShutter").desc or "")
    if max(seen) != 1:
        raise Fail(f"schermate aperte a ogni passo: {seen}")
    if not filming:
        raise Fail("chiamata per un video resta in Foto")
    return f"sempre una; {seen}"


@test("Lasciata sulla galleria, l'icona e il tasto di accensione riaprono la fotocamera", "ciclo")
def t_gallery_home(p):
    """Android riporta davanti l'attività com'era: con la foto aperta sopra, l'icona mostrava quella e non la fotocamera."""
    p.fresh()
    p.shoot()
    time.sleep(3)

    def front():
        return p.sh("dumpsys window | grep mCurrentFocus").strip()

    def at_camera():
        # Aperta dall'icona la finestra porta il nome dell'icona, non quello della schermata
        return p.pkg in front() and "LockedActivity" not in front()

    def look_at_photo():
        p.tap("btnGallery", settle=4)
        if p.pkg in front():
            raise Skip("qui la foto non si apre in un'altra app: " + front()[-90:])

    look_at_photo()
    p.sh("input keyevent BACK")
    time.sleep(3)
    if not at_camera():
        raise Fail("tornando indietro dalla foto non c'è la fotocamera: " + front()[-90:])
    done = []
    for way, how in (("icona", f"monkey -p {p.pkg} -c android.intent.category.LAUNCHER 1"),
                     ("tasto di accensione", f"am start -W -a android.media.action.STILL_IMAGE_CAMERA -p {p.pkg}")):
        look_at_photo()
        p.sh("input keyevent HOME")
        time.sleep(2.5)
        p.sh(how)
        time.sleep(4)
        if not at_camera():
            raise Fail(f"{way}: davanti non c'è la fotocamera ma {front()[-90:]}")
        if copies(p) != 1:
            raise Fail(f"{way}: schermate aperte {copies(p)}")
        p.vf = None
        p.check_live(way, 20)
        done.append(way)
    good_photo(p, p.shoot()[0])
    return "fotocamera davanti da: " + ", ".join(done)


@test("Apertura, uscita e rientro, ripresi dallo schermo", "zoom")
def t_open_close(p):
    """Il filmato resta tra i risultati: icona, schermata, prima immagine; chiusura; rientro dalle app recenti e riapertura."""
    p.fresh(clear=True)
    p.check_live("avvio", 20)
    p.shoot()
    time.sleep(7)
    film, here = "/sdcard/apertura.mp4", os.path.join(p.out, "apertura.mp4")
    p.sh("input keyevent HOME")
    time.sleep(3)
    rec = subprocess.Popen(["adb", "shell", f"screenrecord --time-limit 90 --bit-rate 12000000 {film}"], stdout=subprocess.DEVNULL)
    time.sleep(2.5)
    began, steps = time.time(), []

    def mark(what):
        steps.append(f"{time.time() - began:.2f} {what}")

    for round_ in range(2):
        mark("rientro")
        p.sh(f"monkey -p {p.pkg} -c android.intent.category.LAUNCHER 1")
        time.sleep(7)
        mark("home")
        p.sh("input keyevent HOME")
        time.sleep(4)
    mark("rientro")
    p.sh(f"monkey -p {p.pkg} -c android.intent.category.LAUNCHER 1")
    time.sleep(6)
    mark("indietro")
    p.sh("input keyevent BACK")
    time.sleep(4)
    mark("riapertura")
    p.sh(f"monkey -p {p.pkg} -c android.intent.category.LAUNCHER 1")
    time.sleep(9)
    p.sh("pkill -INT screenrecord")
    rec.wait(30)
    if not p.pull(film, here):
        raise Skip("questo telefono non registra lo schermo")
    with open(os.path.join(p.out, "apertura.txt"), "w") as fh:
        fh.write("\n".join(steps) + "\n")
    p.vf = None
    return f"{', '.join(steps)}; {p.check_live('alla fine', 20)}"


def log_all(p, kept={}):
    """Le righe dell'app nel registro del telefono, tutte, anche delle prove riuscite: dicono com'è andato ogni passaggio."""
    if kept.get("run") and kept["run"].poll() is None:
        return
    kept["file"] = open(os.path.join(p.out, "gcampro.txt"), "ab")
    kept["run"] = subprocess.Popen(["adb", "logcat", "-v", "time", "-s", "GcamPro:I"], stdout=kept["file"], stderr=subprocess.DEVNULL)


def has_gain_map(path):
    data = open(path, "rb").read()
    return b"hdrgm" in data or b"urn:iso:std:iso:ts:21496" in data


@test("Ultra HDR acceso: lo zoom resta fluido e la foto resta Ultra HDR", "zoom")
def t_uhdr_zoom(p):
    """CameraX rifiuta Ultra HDR insieme a un effetto: l'app ripiegava sul mirino a scatti, ovunque e fino alla chiusura."""
    if p.api < 34:
        raise Skip("Ultra HDR c'è da Android 14")
    p.fresh(clear=True)
    p.check_live("avvio", 15)
    setting(p, "switchUhdr")
    out = []
    for where, front in (("posteriore", False), ("frontale", True), ("di nuovo posteriore", False)):
        if out:
            p.tap("btnSwitchCamera", settle=3)
        p.vf = None
        p.check_live(where, 20)
        for n in zoom_bar(p):
            p.tap_xy(n.cx, n.cy)
            time.sleep(1.5)
        p.check_live(where + " dopo lo zoom", 10, flat=True)
        path = p.fetch(p.shoot(sec=40)[0])
        text = must_be_fluid(p, where)
        hdr = has_gain_map(path)
        out.append(f"{where}: foto {told(text, 'Risoluzione foto')}, Ultra HDR chiesto/attivo {told(text, 'Ultra HDR richiesto/attivo')}, mappa HDR {'sì' if hdr else 'no'}")
        # Non tutte le frontali lo offrono; ma passandoci la scelta non si deve perdere
        if not hdr and not front:
            # Su alcuni Pixel senza la correzione di Google CameraX non lo concede: la scelta resta accesa, ma qui non si usa
            if len(out) == 1 and "true" not in told(text, "Ultra HDR richiesto/attivo").split("/")[-1]:
                raise Skip("questa fotocamera non offre Ultra HDR")
            raise Fail("; ".join(out))
    return "; ".join(out)


@test("Zoom fluido e pulsanti in ogni modalità, davanti e dietro", "zoom")
def t_zoom_modes(p):
    p.fresh(clear=True)
    p.check_live("avvio", 15)
    out = []

    def go(where, rid, front):
        p.tap(rid, settle=2.8)
        p.vf = None
        p.check_live(where, 20, flat=True)
        first = check_bar(p, where, front)
        for n in zoom_bar(p)[::-1]:
            p.tap_xy(n.cx, n.cy)
            time.sleep(1.8)
            p.check_live(f"{where}, zoom {n.desc}", 12, flat=True)
        check_bar(p, where + " dopo lo zoom", front)
        text = must_be_fluid(p, where)
        trips = re.findall(r"^    (\S.*)$", text, re.M)
        out.append(f"{where} {first}" + (f" [{trips[-1][:70]}]" if trips else ""))

    for step in (("Ritratto", "btnModePortrait", False), ("Notturna", "btnModeNight", False),
                 ("frontale", "btnSwitchCamera", True), ("frontale Ritratto", "btnModePortrait", True),
                 ("video frontale", "btnPrimaryVideo", True), ("video", "btnSwitchCamera", False),
                 ("Video Notturno", "btnVideoNight", False), ("Foto", "btnPrimaryPhoto", False)):
        go(*step)
    good_photo(p, p.shoot(sec=40)[0], flat=True)
    return "; ".join(out)


@test("Notturna gestita dal telefono: mirino fluido, zoom e foto", "notte")
def t_makers_night(p):
    """Sui Pixel la Notturna è una sessione del telefono, che può non dire con quale zoom riprende. Vedi estensioni.py."""
    out = []
    for silent in (False, True):
        kind = "muta" if silent else "che dice lo zoom"
        p.sh(f"setprop debug.gcampro.muta {int(silent)}")
        p.fresh(clear=not silent)
        p.check_live("avvio", 20)
        p.tap("btnModeNight", settle=4)
        p.vf = None
        live = p.check_live(f"Notturna {kind}", 25)
        kind_now = told(report(p), "Estensione attiva")
        if kind_now != "NOTTURNA":
            raise Skip("questo telefono non offre la sua Notturna alle app: " + kind_now)
        p.snap("notturna_del_telefono")
        time.sleep(3)
        wide = view(p)
        seen = {}
        for rid in ("btnLens2x", "btnLens1x", "btnLens2x"):
            p.tap(rid, settle=4)
            p.check_live(f"Notturna {kind}, {rid}", 15, flat=True)
            seen[rid] = framing(wide, view(p))
        text = must_be_fluid(p, f"Notturna {kind}")
        how = " | ".join(re.findall(r"^Evento: (.*zoom dei fotogrammi.*)$", text, re.M))
        note = f"{kind}: {live}; {how}; 2x {seen['btnLens2x'][0]:.2f} ({seen['btnLens2x'][1]:.2f}), 1x {seen['btnLens1x'][0]:.2f} ({seen['btnLens1x'][1]:.2f})"
        if told(text, "Estensione attiva") != "NOTTURNA" or ("riconosciuto" in how) != silent:
            raise Fail(note + "; estensione " + told(text, "Estensione attiva"))
        if not 1.75 < seen["btnLens2x"][0] < 2.3 or not 0.9 < seen["btnLens1x"][0] < 1.12:
            raise Fail("zoom sbagliato nel mirino, " + note)
        now = view(p)
        row = p.shoot(sec=60)[0]
        i = good_photo(p, row, flat=True)
        note += f"; foto {i['w']}x{i['h']}, {photo_as_seen(p, p.fetch(row), now, 'Notturna 2x')}"
        p.tap("btnModePhotoStd", settle=3)
        p.vf = None
        p.check_live("ritorno a Foto", 20, flat=True)
        check_bar(p, "ritorno a Foto", False)
        out.append(note)
    p.sh("setprop debug.gcampro.muta 0")
    return "; ".join(out)


@test("Pulsanti dello zoom sempre visibili, anche cambiando con il cursore aperto", "cambio")
def t_bar_always(p):
    """Nella registrazione del 29/12 passando alla frontale, ai video e di nuovo dietro sparivano e non tornavano più."""
    p.fresh(clear=True)
    p.check_live("avvio", 12)
    front, steps, darkest = False, 0, 255.0
    l, t, r, b = p.viewfinder()
    middle = (l + (r - l) // 3, t + (b - t) // 3, r - (r - l) // 3, b - (b - t) // 3)
    for dial in (False, True):
        for rid in ("btnSwitchCamera", "btnPrimaryVideo", "btnSwitchCamera", "btnPrimaryPhoto", "btnSwitchCamera", "btnPrimaryVideo",
                    "btnPrimaryPhoto", "btnSwitchCamera", "btnModePortrait", "btnSwitchCamera", "btnSwitchCamera", "btnModeNight",
                    "btnSwitchCamera", "btnSwitchCamera", "btnModePortrait", "btnModePhotoStd"):
            nodes = p.dump()
            n, bar = p.find(rid, nodes), zoom_bar(p, nodes)
            if not n:
                raise Fail(f"'{rid}' non è sullo schermo")
            if dial:
                # Trascinando il dito sui pulsanti si apre il cursore; mentre è ancora aperto si tocca altrove
                p.sh(f"input swipe {bar[0].cx} {bar[0].cy} {bar[-1].cx} {bar[-1].cy} 450; input tap {n.cx} {n.cy}")
            else:
                p.tap_xy(n.cx, n.cy)
            if rid == "btnSwitchCamera":
                front = not front
            steps += 1
            where = f"passo {steps}, {rid[3:]}, {'frontale' if front else 'posteriore'}{', cursore aperto' if dial else ''}"
            # Durante il passaggio si deve vedere l'ultima immagine o quella nuova, mai il buio
            for _ in range(3):
                light = float(np.asarray(p.screen().crop(middle).convert("L"), dtype=np.float32).mean())
                darkest = min(darkest, light)
                if light < 12:
                    p.snap("passaggio_nero")
                    raise Fail(f"{where}: mirino nero durante il passaggio (luce {light:.0f})")
            check_bar(p, where, front)
        p.vf = None
        p.check_live("alla fine del giro", 12)
    good_photo(p, p.shoot()[0])
    return f"{steps} passaggi, luce minima durante i passaggi {darkest:.0f}"


def must_have(p, where, **wanted):
    """I pulsanti che devono esserci (True) e quelli che non devono (False)."""
    nodes = p.dump()
    for rid, there in wanted.items():
        if bool(p.find(rid, nodes)) != there:
            raise Fail(f"{where}: '{rid}' {'manca' if there else 'è ancora lì'}")
    return nodes


@test("Frontale: 0,7x e 1x in Foto, 1x e 1,4x in Video, con la Notturna in Foto", "cambio")
def t_front_same(p):
    """Gli stessi numeri della Fotocamera Pixel, e ogni modalità si apre a 1x."""
    p.fresh(clear=True)
    p.tap("btnPrimaryVideo", settle=2.5)
    p.tap("btnSwitchCamera", settle=2.5)
    p.vf = None
    p.check_live("video frontale", 12)
    p.snap("frontale_video")
    out = []

    def expect(where, label, ratio):
        seen, asked = check_bar(p, where, True), asked_zoom(p)
        if seen != label or asked and abs(asked - ratio) > 0.02:
            raise Fail(f"{where}: {seen} con zoom {asked}, atteso {label} con {ratio}")
        out.append(f"{where} {seen} = {asked}")

    must_have(p, "video frontale", btnVideoStd=True, btnVideoNight=True)
    expect("video", "1×|1,4×", 1.0)
    p.tap("btnLens14x", settle=1.8)
    expect("video vicino", "1×|1,4×", 1.4)
    p.tap("btnPrimaryPhoto", settle=2.5)
    p.snap("frontale_foto")
    must_have(p, "foto frontale", btnModeNight=True, btnModePortrait=True, btnModePhotoStd=True)
    expect("foto", "0,7×|1×", 1.26)
    p.tap("btnLens07x", settle=1.8)
    expect("foto larga", "0,7×|1×", 1.0)
    p.tap("btnModePortrait", settle=2.0)
    expect("ritratto", "0,7×|1×", 1.0)
    p.tap("btnModePhotoStd", settle=2.0)
    p.tap("btnPrimaryVideo", settle=2.5)
    expect("di nuovo video", "1×|1,4×", 1.0)
    p.tap("btnSwitchCamera", settle=2.5)
    p.vf = None
    p.check_live("posteriore", 12)
    return "; ".join(out)


@test("Scatto subito dopo aver cambiato modalità o fotocamera", "cambio")
def t_shot_right_after(p):
    p.fresh(clear=True)
    p.check_live("avvio", 12)
    out = []
    for rid in ("btnModeNight", "btnModePortrait", "btnModePhotoStd", "btnSwitchCamera", "btnSwitchCamera"):
        for _ in range(8):
            p.wait_id(rid, 15)
            nodes = p.dump()
            n, s = p.find(rid, nodes), p.find("btnShutter", nodes)
            if n and s:
                break
            # Proprio adesso sono comparsi i social dello scatto di prima: se ne vanno da soli dopo qualche secondo
            time.sleep(1.5)
        if not n or not s:
            raise Fail(f"'{rid}' non è sullo schermo")
        before = p.media()
        p.sh(f"input tap {n.cx} {n.cy}; input tap {s.cx} {s.cy}")
        got = p.wait_new(before, "images", 1, 40)
        if not got:
            raise Fail(f"{rid} e subito lo scatto: nessuna foto")
        i = good_photo(p, got[0])
        out.append(f"{rid[3:]} {i['w']}x{i['h']}")
        # I social dello scatto arrivano al posto dei nomi e dopo sei secondi se ne vanno: il prossimo tocco deve trovare i nomi
        time.sleep(8.5)
        p.vf = None
        p.check_live("dopo " + rid, 12)
        check_bar(p, "dopo " + rid)
    return "; ".join(out)


@test("Fotocamera frontale: foto e ritorno", "cambio")
def t_front(p):
    p.fresh()
    p.tap("btnSwitchCamera", settle=2.0)
    p.vf = None
    p.check_live("frontale", 10)
    p.snap("frontale")
    row = p.shoot()[0]
    top = max_jpeg(p, "front")
    i = good_photo(p, row, top * 0.80 if top else 0)
    p.tap("btnSwitchCamera", settle=2.0)
    p.vf = None
    p.check_live("posteriore", 10)
    j = good_photo(p, p.shoot()[0])
    return f"frontale {fmt(i)}, massimo {top:.1f} MP; posteriore {j['w']}x{j['h']}"


@test("Cambio fotocamera ripetuto 12 volte", "cambio")
def t_switch_many(p):
    p.fresh()
    n = p.wait_id("btnSwitchCamera")
    for k in range(12):
        p.tap_xy(n.cx, n.cy)
        time.sleep(0.35 if k % 3 else 1.4)
    time.sleep(2.0)
    p.vf = None
    p.check_live("dopo 12 cambi", 12)
    i = good_photo(p, p.shoot()[0])
    return fmt(i)


def tool(p, item):
    """Apre i controlli manuali e sceglie [item]: toolLight, toolShadows, toolWhite, toolFocus, toolTime, toolIso."""
    if not p.find("manualSlider"):
        open_settings(p)
        p.tap("btnManual", settle=1.4)
    p.tap(item, settle=0.9)


def back_to_auto(p):
    """Chiude i controlli manuali e spegne la targhetta che dice che sono in uso."""
    if p.find("manualSlider"):
        p.tap("btnStylesToggle", settle=1.2)
    if p.find("badgeManual"):
        p.tap("badgeManual", settle=1.5)


def slide(p, frac):
    s = p.wait_id("manualSlider")
    x = s.l + s.w * (0.16 + 0.78 * frac)
    p.swipe(s.l + s.w * 0.5, s.cy, x, s.cy, 400)
    time.sleep(1.4)
    v = p.find("manualSlider")
    if not v:
        p.snap("cursore_sparito")
        raise Fail("trascinando il cursore i controlli manuali si chiudono: i tocchi vanno a qualcos'altro")
    return v.desc


@test("PRO: ISO e tempo manuali arrivano al sensore", "pro")
def t_pro_exposure(p):
    p.fresh(clear=True)
    tool(p, "toolIso")
    iso_txt = slide(p, 0.55)
    tool(p, "toolTime")
    sh_txt = slide(p, 0.45)
    time.sleep(1.0)
    p.snap("pro_iso_tempo")
    r = p.last_request()
    iso_req = r.get("sensor.sensitivity", "?")
    exp_req = r.get("sensor.exposureTime", "?")
    ae = r.get("control.aeMode", "?")
    # Con i valori a mano la scena può risultare tutta bianca: conta che l'immagine ci sia
    p.check_live("mirino con ISO e tempo manuali", flat=True)
    row = p.shoot()[0]
    i = good_photo(p, row, flat=True)
    want = re.search(r"\d+", iso_txt)
    msg = f"impostati {iso_txt} e {sh_txt}; richiesta: aeMode={ae}, ISO={iso_req}, tempo={exp_req}; foto {fmt(i)}"
    if r and ae not in ("OFF", "?"):
        raise Fail("l'esposizione automatica è rimasta attiva: " + msg)
    if want and i["iso"] and abs(int(want.group()) - i["iso"]) > max(60, 0.12 * int(want.group())):
        raise Fail("la foto non usa l'ISO scelto: " + msg)
    return msg


@test("PRO: ripristino degli automatismi", "pro")
def t_pro_reset(p):
    back_to_auto(p)
    time.sleep(1.5)
    r = p.last_request()
    ae = r.get("control.aeMode", "?")
    af = r.get("control.afMode", "?")
    awb = r.get("control.awbMode", "?")
    if r and ae == "OFF":
        raise Fail(f"esposizione ancora manuale dopo il ripristino (aeMode={ae})")
    i = good_photo(p, p.shoot()[0])
    return f"aeMode={ae}, afMode={af}, awbMode={awb}; foto {fmt(i)}"


@test("PRO: fuoco, bianco ed esposizione", "pro")
def t_pro_others(p):
    p.fresh(clear=True)
    out = []
    tool(p, "toolLight")
    out.append("luce " + slide(p, 0.85))
    r = p.last_request()
    out.append("aeExposureCompensation=" + r.get("control.aeExposureCompensation", "?"))
    tool(p, "toolWhite")
    out.append("bianco " + slide(p, 0.6) + ", awbMode=" + p.last_request().get("control.awbMode", "?"))
    tool(p, "toolFocus")
    out.append("fuoco " + slide(p, 0.6))
    r = p.last_request()
    out.append("afMode=" + r.get("control.afMode", "?") + ", distanza=" + r.get("lens.focusDistance", "?"))
    p.check_live("controlli manuali")
    good_photo(p, p.shoot()[0])
    back_to_auto(p)
    return "; ".join(out)


@test("Flash acceso, anche con bianco e ISO manuali", "pro")
def t_flash(p):
    p.fresh(clear=True)
    setting(p, "btnSettingsFlashOn")
    t = time.time()
    good_photo(p, p.shoot(sec=30)[0])
    auto_s = time.time() - t
    ae_auto = p.last_request().get("control.aeMode", "?")
    tool(p, "toolWhite")
    slide(p, 0.6)
    ae_wb = p.last_request().get("control.aeMode", "?")
    tool(p, "toolIso")
    slide(p, 0.6)
    before = p.media()
    t = time.time()
    p.tap("btnShutter", settle=0.1)
    got = p.wait_new(before, sec=30)
    manual_s = time.time() - t
    if not got:
        raise Fail("con flash e ISO manuale la foto non arriva")
    back_to_auto(p)
    msg = f"aeMode con flash={ae_auto}, con flash e bianco manuale={ae_wb}; foto con flash {auto_s:.1f}s, con flash e ISO manuale {manual_s:.1f}s"
    if ae_auto != ae_wb and "FLASH" in ae_auto:
        raise Fail("il bianco manuale spegne il flash: " + msg)
    if manual_s > auto_s + 3.0:
        raise Fail("con ISO manuale lo scatto col flash aspetta a vuoto: " + msg)
    return msg


def check_dng(path):
    b = open(path, "rb").read()
    if b[:2] not in (b"II", b"MM"):
        raise Fail("il DNG non è un file TIFF")
    e = "<" if b[:2] == b"II" else ">"
    off = struct.unpack_from(e + "I", b, 4)[0]
    tags = {}

    def ifd(o, depth=0):
        n = struct.unpack_from(e + "H", b, o)[0]
        for k in range(n):
            t, ty, c, v = struct.unpack_from(e + "HHII", b, o + 2 + 12 * k)
            if ty == 3 and c == 1:
                v = struct.unpack_from(e + "H", b, o + 2 + 12 * k + 8)[0]
            tags.setdefault(t, []).append((ty, c, v))
            if t == 330 and depth < 2:
                offs = [v] if c == 1 else list(struct.unpack_from(e + f"{c}I", b, v))
                for q in offs:
                    ifd(q, depth + 1)
    ifd(off)
    if 50706 not in tags:
        raise Fail("manca il marcatore DNG")
    dims = [(w[2], h[2]) for w, h in zip(tags.get(256, []), tags.get(257, []))]
    cfa = 33421 in tags or 33422 in tags
    return f"{max(dims) if dims else '?'}, CFA={'sì' if cfa else 'no'}, matrice colore={'sì' if 50721 in tags else 'no'}, {len(b) // 1024} KB"


@test("RAW: DNG valido insieme al JPEG", "raw")
def t_raw(p):
    p.fresh(clear=True)
    setting(p, "btnSettingsRawOn")
    before = p.media()
    p.tap("btnShutter", settle=0.1)
    got = p.wait_new(before, count=2, sec=40)
    names = [r["_display_name"] for r in got]
    dng = next((r for r in got if r["_display_name"].lower().endswith(".dng")), None)
    jpg = next((r for r in got if r["_display_name"].lower().endswith((".jpg", ".jpeg"))), None)
    p.vf = None
    p.check_live("dopo il RAW", 12)
    if not jpg and not dng:
        raise Fail("nessun file salvato")
    out = []
    if jpg:
        out.append("JPEG " + fmt(good_photo(p, jpg)))
    raw_ok = "RAW" in p.camera_state()
    if not dng:
        raise Skip(f"questa fotocamera non offre il RAW (salvato: {names})") if not raw_ok else Fail(f"DNG mancante: {names}")
    out.append("DNG " + check_dng(p.fetch(dng)))
    # Subito un secondo scatto: la fotocamera deve essere tornata libera
    before = p.media()
    p.tap("btnShutter", settle=0.1)
    if len(p.wait_new(before, count=2, sec=40)) < 1:
        raise Fail("il secondo scatto RAW non funziona")
    setting(p, "btnSettingsRawOff")
    return "; ".join(out)


@test("Uscita a metà di uno scatto RAW, anche con un'altra app che prende la fotocamera", "raw")
def t_raw_away(p):
    """Al rientro la fotocamera deve essere pronta in fretta, e non deve partire nessuna foto da sola."""
    p.fresh(clear=True)
    setting(p, "btnSettingsRawOn")
    if "RAW" not in p.camera_state():
        raise Skip("questa fotocamera non offre il RAW")
    out = p.sh("cmd package query-activities --brief -a android.media.action.STILL_IMAGE_CAMERA")
    other = [x.strip() for x in out.splitlines() if "/" in x and p.pkg not in x and "nico" not in x]
    slow = []
    for k in range(6):
        thief = other and k % 2
        before = p.media()
        p.tap("btnShutter", settle=(0.05, 0.25, 0.6)[k % 3])
        if thief:
            p.sh(f"am start -n {other[0]}")
            time.sleep(4)
            p.sh(f"am force-stop {other[0].split('/')[0]}")
        else:
            p.sh("input keyevent HOME")
            time.sleep(0.5)
        p.start(1)
        back = time.time()
        p.vf = None
        p.check_live(f"rientro {k + 1}", 20)
        slow.append(time.time() - back)
        # Ciò che si stava salvando arriva entro pochi secondi; poi più niente, finché non si tocca lo scatto
        time.sleep(6)
        calm = p.media()
        time.sleep(5)
        late = set(p.media()) - set(calm)
        if late:
            raise Fail(f"giro {k + 1}: una foto è partita da sola dopo il rientro")
        before = p.media()
        p.tap("btnShutter", settle=0.1)
        if not p.wait_new(before, sec=40):
            raise Fail(f"giro {k + 1}: dopo il rientro lo scatto non risponde")
        if p.crashes():
            raise Fail("l'app si è chiusa o bloccata")
    setting(p, "btnSettingsRawOff")
    return "mirino vivo al rientro in " + ", ".join(f"{x:.1f}" for x in slow) + " s"


@test("50 MP: risposta corretta anche senza sensore adatto", "raw")
def t_50(p):
    p.fresh(clear=True)
    setting(p, "btnRes50Mp")
    p.vf = None
    p.check_live("50 MP")
    i = good_photo(p, p.shoot(sec=45)[0])
    p.check_live("dopo lo scatto a 50 MP", 12)
    setting(p, "btnRes12Mp", must=False)
    return fmt(i)


def probe_video(path):
    r = run(["ffprobe", "-v", "error", "-show_streams", "-show_format", "-count_frames", "-of", "json", path], 180)
    try:
        j = json.loads(r)
    except ValueError:
        raise Fail("video illeggibile: " + r[:200])
    v = next((s for s in j["streams"] if s["codec_type"] == "video"), None)
    a = next((s for s in j["streams"] if s["codec_type"] == "audio"), None)
    if not v:
        raise Fail("il file non contiene immagini")
    dur = float(j["format"].get("duration", 0))
    n = int(v.get("nb_read_frames", 0) or 0)
    rot = v.get("side_data_list", [{}])[0].get("rotation", 0) if v.get("side_data_list") else 0
    return {"w": v["width"], "h": v["height"], "codec": v["codec_name"], "fps": n / dur if dur else 0, "durata": dur,
            "audio": a["codec_name"] if a else None, "rot": rot, "mb": os.path.getsize(path) / 1e6}


def read_video(p, row, patience=15):
    """CameraX mostra il video in galleria mentre lo sta ancora chiudendo, e su un telefono lento la prima copia può essere
    monca: si riprova per qualche secondo prima di dire che è rovinato."""
    end, tries = time.time() + patience, 0
    while True:
        path = p.fetch(row, direct=tries > 1)
        tries += 1
        try:
            return path, probe_video(path)
        except Fail as e:
            if time.time() > end:
                size = p.sh(f"stat -c %s '{row['_data']}'").strip()
                raise Fail(f"{e} (sul telefono {size} byte, copiati {os.path.getsize(path)})")
            time.sleep(1.5)


def vfmt(v):
    return f"{v['w']}x{v['h']} {v['codec']}, {v['fps']:.1f} fps reali, {v['durata']:.1f}s, audio {v['audio']}, {v['mb']:.1f} MB"


def video_frame_ok(p, path):
    f = path + ".png"
    run(["ffmpeg", "-v", "error", "-y", "-ss", "1", "-i", path, "-frames:v", "1", f], 60)
    if not os.path.exists(f):
        raise Fail("nessun fotogramma leggibile nel video")
    g = np.asarray(Image.open(f).convert("L"), dtype=np.float32)
    os.remove(f)
    if g.std() < 3:
        raise Fail(f"il video è nero (luce {g.mean():.0f}, contrasto {g.std():.1f})")


def wait_recorded(p, sec, deadline):
    """
    Aspetta che ci siano davvero [sec] secondi registrati, come scritto sullo schermo: su un telefono emulato sovraccarico
    il codificatore può essere indietro di parecchi secondi, e fermandosi all'orologio non ci sarebbe niente da salvare.
    """
    while time.time() < deadline:
        timer = p.find("tvRecTimer")
        done = re.search(r"(\d+):(\d+)", timer.text) if timer else None
        if done and int(done.group(1)) * 60 + int(done.group(2)) >= sec:
            return True
        time.sleep(0.6)
    return False


def record(p, sec=5, during=None):
    before = p.media("video")
    n = p.wait_id("btnShutter")
    p.tap_xy(n.cx, n.cy)
    t = time.time()
    if during:
        during()
    time.sleep(max(0.0, sec - (time.time() - t)))
    wait_recorded(p, sec - 1, t + 45)
    p.tap_xy(n.cx, n.cy)
    got = p.wait_new(before, "video", sec=25)
    if not got:
        raise Fail("il video non è stato salvato")
    path, v = read_video(p, got[0])
    video_frame_ok(p, path)
    if v["durata"] < sec * 0.5:
        raise Fail(f"video troppo corto: {vfmt(v)}")
    return v


def to_video(p):
    p.tap("btnPrimaryVideo", settle=2.2)
    p.vf = None
    p.check_live("modalità Video", 12)


def to_photo(p):
    p.tap("btnPrimaryPhoto", settle=2.2)
    p.vf = None
    p.check_live("ritorno a Foto", 12)


@test("Video con le impostazioni iniziali", "video")
def t_video(p):
    p.fresh(clear=True)
    to_video(p)
    p.snap("video")
    v = record(p)
    p.check_live("dopo il video")
    to_photo(p)
    good_photo(p, p.shoot()[0])
    if not v["audio"]:
        raise Fail("video senza audio: " + vfmt(v))
    return vfmt(v)


def video_combo(res, fps, codec=None):
    def f(p):
        p.fresh(clear=True)
        to_video(p)
        setting(p, res)
        setting(p, fps)
        if codec:
            setting(p, codec)
        time.sleep(1.2)
        p.vf = None
        p.check_live("mirino video", 12)
        rng = p.last_request().get("control.aeTargetFpsRange", "?")
        v = record(p)
        return vfmt(v) + f"; fps chiesti al sensore: {rng}"
    return f


for _name, _res, _fps, _codec in (
    ("Video 1080p 30", "btnSettingsVidFhd", "btnSettingsFps30", None),
    ("Video 1080p 60", "btnSettingsVidFhd", "btnSettingsFps60", None),
    ("Video 1080p 24", "btnSettingsVidFhd", "btnSettingsFps24", None),
    ("Video 4K 60 (o il massimo possibile)", "btnSettingsVid4k", "btnSettingsFps60", None),
    ("Video in HDR", "btnSettingsVidFhd", "btnSettingsFps30", "btnSettingsHdrOn"),
):
    test(_name, "video")(video_combo(_res, _fps, _codec))


@test("Zoom durante un video", "video")
def t_video_zoom(p):
    p.fresh(clear=True)
    to_video(p)
    done = []

    def taps():
        for rid in ("btnLens2x", "btnLens5x", "btnLens1x", "btnLens05x", "btnLens2x"):
            n = p.find(rid)
            if n:
                p.tap_xy(n.cx, n.cy)
                done.append(n.desc[5:])
                time.sleep(0.9)

    v = record(p, 8, taps)
    p.check_live("dopo il video con lo zoom")
    if not done:
        raise Skip("nessun pulsante zoom")
    return f"zoom {' '.join(done)}: {vfmt(v)}"


@test("Video con la frontale e notturno", "video")
def t_video_front(p):
    p.fresh(clear=True)
    to_video(p)
    p.tap("btnSwitchCamera", settle=2.2)
    p.vf = None
    p.check_live("video frontale", 12)
    a = record(p, 4)
    p.tap("btnSwitchCamera", settle=2.2)
    p.vf = None
    n = p.find("btnVideoNight")
    out = "frontale " + vfmt(a)
    if n:
        p.tap_xy(n.cx, n.cy)
        time.sleep(2)
        p.check_live("video notturno", 12)
        out += "; notturno " + vfmt(record(p, 4))
    return out


def held_shot(p, ms=2500):
    """Scatto tenuto premuto: dalla 6.19 non parte più il video, e la foto arriva quando si alza il dito."""
    videos, photos = p.media("video"), p.media()
    n = p.wait_id("btnShutter")
    p.swipe(n.cx, n.cy, n.cx + 1, n.cy, ms)
    got = p.wait_new(photos, "images", 1, 25)
    if not got:
        raise Fail("tenendo premuto lo scatto, alzato il dito la foto non arriva")
    if set(p.media("video")) - set(videos):
        raise Fail("tenendo premuto lo scatto è partito un video")
    return got[0]


@test("Scatto tenuto premuto: nessun video, la foto quando si alza il dito", "video")
def t_quick(p):
    p.fresh(clear=True)
    i = good_photo(p, held_shot(p, 4500))
    time.sleep(1.5)
    p.vf = None
    p.check_live("dopo lo scatto tenuto premuto", 12)
    good_photo(p, p.shoot()[0])
    return fmt(i)


@test("Uscita dall'app durante un video", "ciclo")
def t_video_home(p):
    p.fresh(clear=True)
    to_video(p)
    before = p.media("video")
    p.tap("btnShutter", settle=2.0)
    if not wait_recorded(p, 3, time.time() + 45):
        raise Fail("la registrazione non va avanti")
    p.sh("input keyevent HOME")
    got = p.wait_new(before, "video", sec=25)
    where = "subito"
    if not got:
        # Con un telefono molto lento Android può sospendere l'app prima che abbia chiuso il file
        p.start(3)
        got = p.wait_new(before, "video", sec=15)
        where = "solo al rientro nell'app"
    if not got:
        raise Fail("il video interrotto è andato perso")
    _, v = read_video(p, got[0])
    p.start(3)
    p.vf = None
    p.check_live("rientro dopo il video interrotto", 12)
    record(p, 3)
    return f"video interrotto salvato {where}: " + vfmt(v)


@test("Uscita durante un video e subito un altro video, 12 volte", "tante")
def t_video_home_many(p):
    p.fresh(clear=True)
    to_video(p)
    bad = []
    for k in range(12):
        before = p.media("video")
        p.tap("btnShutter", settle=2.0)
        if not wait_recorded(p, 2, time.time() + 25):
            bad.append(f"{k + 1}: la registrazione non parte")
            p.tap("btnShutter", settle=2.0)
            p.wait_new(before, "video", sec=6)
        p.sh("input keyevent HOME")
        time.sleep((0.4, 2.5, 5.0)[k % 3])
        p.start(3)
        p.vf = None
        p.check_live(f"rientro {k + 1}", 15)
        p.wait_new(before, "video", sec=10)
    if bad:
        raise Fail("; ".join(bad))
    return "12 su 12"


@test("Uscita dall'app col dito sullo scatto", "video")
def t_quick_home(p):
    """Uscendo mentre lo scatto è premuto, al rientro si deve poter fotografare."""
    p.fresh(clear=True)
    n = p.wait_id("btnShutter")
    hold = subprocess.Popen(["adb", "shell", f"input swipe {n.cx} {n.cy} {n.cx + 1} {n.cy} 7000"])
    time.sleep(3)
    p.sh("input keyevent HOME")
    hold.wait(20)
    time.sleep(3)
    p.start(3)
    p.vf = None
    p.check_live("rientro col dito sullo scatto", 12)
    i = good_photo(p, p.shoot(sec=25)[0])
    return "al rientro lo scatto funziona: " + fmt(i)


@test("Autoscatto, poi di nuovo foto, anche tenendo premuto", "foto")
def t_timer(p):
    p.fresh(clear=True)
    setting(p, "btnSettingsTimer3")
    i = good_photo(p, p.shoot(sec=30)[0])
    setting(p, "btnSettingsTimer0")
    good_photo(p, p.shoot()[0])
    time.sleep(1)
    good_photo(p, held_shot(p, 3500))
    return fmt(i)


@test("Uscita dall'app durante l'autoscatto", "ciclo")
def t_timer_home(p):
    p.fresh(clear=True)
    setting(p, "btnSettingsTimer3")
    p.tap("btnShutter", settle=1.0)
    p.sh("input keyevent HOME")
    time.sleep(2)
    p.start(3)
    p.snap("rientro_autoscatto")
    p.vf = None
    p.check_live("rientro", 12)
    setting(p, "btnSettingsTimer0")
    i = good_photo(p, p.shoot(sec=20)[0])
    return "lo scatto funziona ancora: " + fmt(i)


@test("Telefono girato: la schermata resta ferma, le foto escono dritte", "ciclo")
def t_rotate(p):
    p.fresh(clear=True)
    turned = {}
    before = p.wait_id("btnShutter")
    try:
        p.sh("settings put system accelerometer_rotation 1")
        out = []
        for name, force in (("di lato", "9.81:0:0"), ("dall'altro lato", "-9.81:0:0"), ("in piedi", "0:9.81:0")):
            run(["adb", "emu", "sensor", "set", "acceleration", force])
            time.sleep(3)
            p.check_live(name, 12)
            p.snap("girato_" + re.sub(r"\W+", "_", name))
            n = p.wait_id("btnShutter")
            if abs(n.cx - before.cx) + abs(n.cy - before.cy) > 6:
                raise Fail(f"{name}: lo scatto si è spostato")
            i = good_photo(p, p.shoot()[0])
            out.append(f"{name}: {i['w']}x{i['h']} orientamento {i['orient']}")
            turned[name] = i["orient"]
        if len(set(turned.values())) < 3:
            raise Fail("girando il telefono la foto non cambia verso: " + "; ".join(out))
        return "; ".join(out)
    finally:
        run(["adb", "emu", "sensor", "set", "acceleration", "0:9.81:0"])
        time.sleep(1)
        p.vf = None


@test("Uscita e rientro ripetuti 8 volte", "ciclo")
def t_bg(p):
    p.fresh()
    for k in range(8):
        p.sh("input keyevent HOME")
        time.sleep(0.4 if k % 2 else 2.0)
        p.start(0.6 if k % 2 else 2.0)
    time.sleep(1.5)
    p.vf = None
    msg = p.check_live("dopo 8 rientri", 12)
    good_photo(p, p.shoot()[0])
    return msg


@test("Aperta e chiusa 40 volte, anche di corsa, e 8 volte da zero", "ciclo")
def t_open_close(p):
    """Home, Indietro e recenti, poi di nuovo l'icona, con pause a caso da un decimo a due secondi."""
    import random
    rnd = random.Random(7)
    p.fresh()
    p.check_live("avvio", 15)

    def memory():
        m = re.search(r"TOTAL PSS:\s+(\d+)", p.sh(f"dumpsys meminfo {p.pkg}"))
        return int(m.group(1)) // 1024 if m else 0

    icon = f"monkey -p {p.pkg} -c android.intent.category.LAUNCHER 1"
    first = 0
    for k in range(40):
        p.sh("input keyevent " + ("HOME", "BACK", "APP_SWITCH")[k % 3])
        time.sleep(rnd.uniform(0.15, 1.6))
        p.sh(icon)
        time.sleep(rnd.uniform(0.2, 1.8))
        if k % 10 == 9:
            time.sleep(2)
            p.vf = None
            p.check_live(f"dopo {k + 1} volte", 20)
            if copies(p) != 1:
                raise Fail(f"dopo {k + 1} volte: {copies(p)} schermate")
            first = first or memory()
    last = memory()
    cold = []
    for k in range(8):
        p.stop()
        m = re.search(r"TotalTime: (\d+)", p.sh(f"am start -W -n {p.pkg}/{ACTIVITY}"))
        cold.append(int(m.group(1)) if m else -1)
        time.sleep(rnd.uniform(0.3, 3))
    p.vf = None
    p.check_live("dopo le aperture da zero", 20)
    good_photo(p, p.shoot()[0])
    if first and last > first * 1.35 + 40:
        raise Fail(f"memoria da {first} a {last} MB")
    return f"sempre viva, una schermata sola; memoria {first} > {last} MB; da zero {min(cold)}-{max(cold)} ms"


@test("Blocco e sblocco dello schermo", "ciclo")
def t_lock(p):
    p.fresh()
    for _ in range(3):
        p.sh("input keyevent SLEEP")
        time.sleep(2)
        p.sh("input keyevent WAKEUP; wm dismiss-keyguard")
        time.sleep(2.5)
    p.vf = None
    msg = p.check_live("dopo 3 sblocchi", 12)
    good_photo(p, p.shoot()[0])
    return msg


@test("Uscita subito dopo lo scatto: la foto non si perde", "ciclo")
def t_shot_home(p):
    p.fresh()
    before = p.media()
    p.tap("btnShutter", settle=0.25)
    p.sh("input keyevent HOME")
    got = p.wait_new(before, sec=25)
    p.start(3)
    p.vf = None
    p.check_live("rientro", 12)
    good_photo(p, p.shoot()[0])
    if not got:
        raise Fail("la foto scattata prima di uscire è andata persa")
    return "salvata: " + fmt(good_photo(p, got[0]))


@test("Un'altra app usa la fotocamera, poi si torna", "ciclo")
def t_other(p):
    p.fresh()
    out = p.sh("cmd package query-activities --brief -a android.media.action.STILL_IMAGE_CAMERA")
    other = [x.strip() for x in out.splitlines() if "/" in x and p.pkg not in x and "nico" not in x]
    if not other:
        raise Skip("nessun'altra app fotocamera installata")
    p.sh(f"am start -W -n {other[0]}")
    time.sleep(6)
    p.start(3)
    p.vf = None
    msg = p.check_live("dopo " + other[0].split("/")[0], 15)
    good_photo(p, p.shoot()[0])
    p.sh(f"am force-stop {other[0].split('/')[0]}")
    return msg


@test("Tema scuro, caratteri grandi: schermata ricreata", "ciclo")
def t_recreate(p):
    p.fresh()
    try:
        p.sh("cmd uimode night yes")
        time.sleep(3)
        p.vf = None
        p.check_live("tema scuro", 15)
        p.sh("settings put system font_scale 1.3")
        time.sleep(4)
        p.vf = None
        p.snap("caratteri_grandi")
        p.check_live("caratteri grandi", 15)
        good_photo(p, p.shoot()[0])
    finally:
        p.sh("settings put system font_scale 1.0; cmd uimode night no")
        time.sleep(3)
        p.vf = None
    return p.check_live("ritorno alle impostazioni di prima", 15)


@test("Chiusura forzata dal sistema e riapertura dai recenti", "ciclo")
def t_kill(p):
    p.fresh()
    p.sh("input keyevent HOME")
    time.sleep(1.5)
    p.sh(f"am kill {p.pkg}")
    time.sleep(1)
    p.start(4)
    p.vf = None
    msg = p.check_live("riapertura", 15)
    good_photo(p, p.shoot()[0])
    return msg


@test("Richiesta di foto e video da un'altra app", "ciclo")
def t_external(p):
    p.stop()
    p.sh(f"am start -W -a android.media.action.IMAGE_CAPTURE -p {p.pkg}")
    time.sleep(4)
    p.vf = None
    p.check_live("foto richiesta da fuori", 12)
    n = p.wait_id("btnShutter")
    p.tap_xy(n.cx, n.cy)
    time.sleep(6)
    done = not p.focused()
    p.stop()
    p.sh(f"am start -W -a android.media.action.VIDEO_CAPTURE -p {p.pkg}")
    time.sleep(5)
    p.vf = None
    p.check_live("video richiesto da fuori", 12)
    p.stop()
    if not done:
        raise Fail("dopo la foto l'app non restituisce il risultato a chi l'ha chiesta")
    return "foto restituita, video avviato"


@test("Due schermate: foto chiesta da un'altra app sopra GcamPro aperta", "ciclo")
def t_two_screens(p):
    """WhatsApp apre GcamPro per una foto mentre GcamPro è già aperta: al ritorno il mirino deve esserci ancora."""
    p.fresh()
    p.check_live("prima schermata")
    p.sh(f"am start -W -a android.media.action.IMAGE_CAPTURE -p {p.pkg}")
    time.sleep(4)
    p.vf = None
    p.check_live("seconda schermata", 12)
    n = p.wait_id("btnShutter")
    p.tap_xy(n.cx, n.cy)
    time.sleep(7)
    if not p.focused():
        p.start(2)
    p.vf = None
    msg = p.check_live("ritorno alla prima schermata", 12)
    good_photo(p, p.shoot()[0])
    return msg


@test("Permesso negato, poi concesso dalle Impostazioni", "avvio")
def t_denied(p):
    p.stop()
    p.sh(f"pm clear {p.pkg}")
    p.start(3)

    def refuse():
        for _ in range(12):
            nodes = p.dump()
            # Su Android 10 il rifiuto definitivo è un pulsante a parte; dopo due "Nega" semplici la domanda ricompare
            b = p.find("permission_deny_and_dont_ask_again_button", nodes) or p.find("permission_deny_button", nodes)
            if b:
                p.tap_xy(b.cx, b.cy)
                time.sleep(1.5)
                return True
            time.sleep(0.6)
        return False
    refuse()
    p.tap("btnGrantPermission", settle=1.5)
    refuse()
    p.tap("btnGrantPermission", settle=2.5)
    opened = "ettings" in p.sh("dumpsys activity activities | grep -E 'ResumedActivity' | head -2")
    p.snap("dopo_due_rifiuti")
    p.grant(("CAMERA",))
    p.start(3)
    p.vf = None
    msg = p.check_live("dopo aver concesso il permesso", 12)
    if not opened:
        raise Fail("dopo due rifiuti il pulsante non porta alle Impostazioni")
    return msg


@test("Video: stop e nuovo avvio in rapida successione", "video")
def t_video_fast(p):
    p.fresh(clear=True)
    to_video(p)
    before = p.media("video")
    n = p.wait_id("btnShutter")
    for k in range(5):
        p.tap_xy(n.cx, n.cy)
        time.sleep(1.6 if k % 2 == 0 else 0.12)
    time.sleep(3)
    # Comunque sia finita la sequenza, ora si deve poter fermare tutto e registrare di nuovo
    if p.find("tvRecTimer"):
        p.tap_xy(n.cx, n.cy)
        time.sleep(3)
    if p.find("tvRecTimer"):
        raise Fail("la registrazione non si ferma più")
    got = p.wait_new(before, "video", sec=10)
    v = record(p, 3)
    return f"{len(got)} video dalla sequenza rapida, poi {vfmt(v)}"


@test("Passaggio Foto/Video ripetuto 10 volte", "cambio")
def t_modes_many(p):
    p.fresh()
    a = p.wait_id("btnPrimaryPhoto")
    b = p.wait_id("btnPrimaryVideo")
    for k in range(10):
        t = b if k % 2 == 0 else a
        p.tap_xy(t.cx, t.cy)
        time.sleep(0.5 if k % 3 else 1.8)
    p.tap_xy(a.cx, a.cy)
    time.sleep(2.5)
    p.vf = None
    msg = p.check_live("dopo 10 passaggi", 12)
    good_photo(p, p.shoot()[0])
    return msg


@test("Interruttori della pagina Altro", "opzioni")
def t_toggles(p):
    p.fresh(clear=True)
    out = []
    for rid in ("switchUhdr", "switchShadows", "switchLevel", "switchUhdr"):
        setting(p, rid)
        p.vf = None
        p.check_live(rid, 12)
        i = good_photo(p, p.shoot(sec=30)[0])
        out.append(f"{SPOKEN[rid]} {i['w']}x{i['h']}")
    return "; ".join(out)


@test("Gesto Indietro: chiude i pannelli, non l'app", "opzioni")
def t_back(p):
    p.fresh()
    for opener, panel in (("btnCameraSettings", "settingsList"), ("btnStylesToggle", "styleScroll")):
        p.tap(opener, settle=1.3)
        p.wait_id(panel, 4)
        p.sh("input keyevent BACK")
        time.sleep(1.2)
        if not p.focused():
            p.start(2)
            raise Fail(f"con {panel} aperto il gesto Indietro chiude l'app")
        if p.find(panel):
            raise Fail(f"{panel} resta aperto dopo il gesto Indietro")
    p.vf = None
    p.check_live("dopo i pannelli")
    p.sh("input keyevent BACK")
    time.sleep(1.5)
    left = not p.focused()
    p.start(2)
    if not left:
        raise Fail("senza pannelli aperti il gesto Indietro non esce più dall'app")
    return "Impostazioni e Stili si chiudono, poi si esce dall'app"


@test("Tocco per mettere a fuoco e blocco", "opzioni")
def t_focus(p):
    p.fresh(clear=True)
    l, t, r, b = p.viewfinder()
    p.tap_xy(l + (r - l) * 0.3, t + (b - t) * 0.4)
    time.sleep(1.5)
    af = p.last_request().get("control.afMode", "?")
    p.swipe(l + (r - l) * 0.6, t + (b - t) * 0.5, l + (r - l) * 0.6, t + (b - t) * 0.5, 1200)
    time.sleep(1.5)
    p.check_live("dopo il fuoco")
    good_photo(p, p.shoot()[0])
    return f"afMode dopo il tocco: {af}"


@test("Condivisione della diagnostica", "opzioni")
def t_diag(p):
    p.fresh()
    p.shoot()
    setting(p, "btnSettingsExportDiag", close=False)
    time.sleep(3)
    p.snap("condividi_diagnostica")
    top = p.sh("dumpsys activity activities | grep -E 'ResumedActivity' | head -2")
    p.sh("input keyevent BACK")
    time.sleep(1)
    p.sh("input keyevent BACK")
    return top.strip()[:160]


def mem(p):
    d = p.sh(f"dumpsys meminfo {p.pkg}")
    tot = re.search(r"TOTAL(?: PSS)?:?\s+(\d+)", d)
    java = re.search(r"Java Heap:\s+(\d+)", d)
    nat = re.search(r"Native Heap:\s+(\d+)", d)
    act = re.search(r"Activities:\s+(\d+)", d)
    return {"tot": int(tot.group(1)) // 1024 if tot else 0, "java": int(java.group(1)) // 1024 if java else 0,
            "nat": int(nat.group(1)) // 1024 if nat else 0, "act": int(act.group(1)) if act else -1}


@test("Memoria: 25 foto, 20 cambi, 10 rientri", "memoria")
def t_mem(p):
    p.fresh(clear=True)
    p.shoot()
    time.sleep(4)
    a = mem(p)
    n = p.wait_id("btnShutter")
    for _ in range(25):
        p.tap_xy(n.cx, n.cy)
        time.sleep(1.3)
    time.sleep(6)
    b = mem(p)
    s = p.wait_id("btnSwitchCamera")
    for _ in range(20):
        p.tap_xy(s.cx, s.cy)
        time.sleep(1.1)
    for _ in range(10):
        p.sh("input keyevent HOME")
        time.sleep(0.7)
        p.start(1.0)
    p.sh(f"am send-trim-memory {p.pkg} RUNNING_CRITICAL")
    time.sleep(6)
    c = mem(p)
    p.vf = None
    p.check_live("alla fine", 12)
    msg = f"inizio {a['tot']} MB, dopo 25 foto {b['tot']} MB, dopo cambi e rientri {c['tot']} MB (Java {a['java']}>{c['java']}, nativa {a['nat']}>{c['nat']}, schermate vive {c['act']})"
    if c["act"] > 1:
        raise Fail("schermate non rilasciate: " + msg)
    if c["tot"] > a["tot"] + 260:
        raise Fail("la memoria cresce troppo: " + msg)
    return msg


@test("Tocchi casuali", "monkey")
def t_monkey(p):
    p.fresh(clear=True)
    out = []
    if p.fast:
        p.fast.close()
    # Ogni giro tocchi diversi: con gli stessi di sempre non si trova mai niente di nuovo. Il seme sta nell'esito, per ripeterli
    base = int(os.environ.get("SEME", "0")) or int(time.time()) % 1_000_000
    # Solo ciò che fanno le dita (tocchi, strisciate, due dita), il tasto indietro e i salti ad altre app
    mix = "--pct-touch 48 --pct-motion 26 --pct-pinchzoom 12 --pct-majornav 5 --pct-appswitch 3 --pct-rotation 2 --pct-anyevent 4 " \
        "--pct-trackball 0 --pct-nav 0 --pct-syskeys 0 --pct-flip 0 --pct-permission 0"
    for seed in range(base, base + max(1, p.monkey // 1500)):
        r = p.sh(f"monkey -p {p.pkg} -s {seed} --throttle 90 {mix} -v 1500", 600)
        fin = "Monkey finished" in r
        bad = re.search(r"// (CRASH|NOT RESPONDING).*", r)
        if bad and p.pkg not in bad.group(0):
            # Si è chiusa un'altra app del telefono emulato (di solito System UI): non è la nostra, si va avanti con altri tocchi
            out.append(f"serie {seed}: fermata da {bad.group(0)[3:60]}")
            p.fresh()
            continue
        out.append(f"serie {seed}: {'1500 tocchi, nessun blocco' if fin and not bad else 'INTERROTTA ' + (bad.group(0) if bad else '')}")
        if bad or not fin:
            i = r.find("// CRASH")
            open(os.path.join(p.out, f"monkey_{seed}.txt"), "w").write(r[max(0, i - 500):i + 6000] if i >= 0 else r[-6000:])
            raise Fail("; ".join(out))
        # Il monkey può aver cambiato impostazioni di sistema o lasciato l'app
        p.sh("settings put system user_rotation 0; cmd statusbar collapse")
        p.fresh()
        # Nel telefono emulato ogni tanto si fa avanti una pagina di Google: la si toglie, non è dell'app
        for _ in range(3):
            if p.pkg in p.sh("dumpsys window | grep mCurrentFocus"):
                break
            p.sh("input keyevent BACK; input keyevent HOME")
            time.sleep(2)
            p.fresh()
        p.check_live("dopo i tocchi casuali", 15)
    good_photo(p, p.shoot(sec=30)[0])
    return "; ".join(out)


# ---------------------------------------------------------------- ciò che succede a un telefono nella vita di tutti i giorni

def standing(p, where):
    """Dopo un imprevisto: l'app è viva, il mirino anche, e una foto si fa."""
    if p.crashes():
        raise Fail(f"{where}: l'app si è chiusa o bloccata")
    if not p.focused():
        p.start(2)
    p.vf = None
    p.check_live(where, 25)


def notice_now(p):
    n = p.find("tvNotice")
    return (n.text or "").strip() if n else ""


@test("Memoria del telefono piena: avvisa, resta in piedi e poi riprende", "vita")
def t_full(p):
    p.fresh(clear=True)
    p.check_live("avvio", 20)
    hole = "/data/local/tmp/pieno"

    def free():
        return int(p.sh("df -k /data | tail -1").split()[3]) / 1024

    told = []
    try:
        p.sh(f"fallocate -l {max(1, int(free()) - 1)}M {hole}", 120)
        p.sh(f"dd if=/dev/zero of={hole}2 bs=65536 2>/dev/null", 120)
        left = free()
        saved = 0
        for _ in range(4):
            before = p.media()
            p.tap("btnShutter", sec=15, settle=0.6)
            got = []
            end = time.time() + 9
            while time.time() < end and not got:
                word = notice_now(p)
                if word and word not in told:
                    told.append(word)
                got = [k for k in p.media() if k not in before]
                time.sleep(0.5)
            saved += len(got)
            if p.crashes():
                raise Fail("foto con la memoria piena: l'app si è chiusa o bloccata")
        p.snap("memoria_piena_foto")
        p.tap("btnPrimaryVideo", sec=15, settle=3)
        p.tap("btnShutter", sec=15, settle=1)
        end = time.time() + 14
        while time.time() < end:
            word = notice_now(p)
            if word and word not in told:
                told.append(word)
            time.sleep(0.6)
        p.snap("memoria_piena_video")
        n = p.wait_id("btnShutter", 15)
        if "Ferma" in (n.desc or ""):
            p.tap_xy(n.cx, n.cy)
            time.sleep(3)
        if p.crashes():
            raise Fail("video con la memoria piena: l'app si è chiusa o bloccata")
    except Fail as e:
        # Con la memoria a zero si pianta il gestore dei file di Android, e con lui la lettura dello schermo: l'app non c'entra
        if "non leggibile" not in str(e):
            raise
        told.append("(schermo non leggibile a memoria piena)")
    finally:
        p.sh(f"rm -f {hole} {hole}2")
    time.sleep(4)
    standing(p, "liberata la memoria")
    record(p, 3)
    to_photo(p)
    good_photo(p, p.shoot(sec=40)[0])
    if left > 30:
        raise Skip(f"la memoria non si riempie: restano {left:.0f} MB")
    if not told:
        raise Fail("con la memoria piena nessun avviso sullo schermo")
    return f"{saved} foto salvate su 4 con {left:.1f} MB liberi; avvisi: " + " / ".join(told)


@test("Telefonata in arrivo mentre si registra", "vita")
def t_call(p):
    p.fresh(clear=True)
    to_video(p)
    before = p.media("video")
    p.tap("btnShutter", settle=1.0)
    if not wait_recorded(p, 3, time.time() + 45):
        raise Fail("la registrazione non va avanti")
    said = run(["adb", "emu", "gsm", "call", "3331234567"], 20)
    if "OK" not in said:
        raise Skip("il telefono emulato non riceve telefonate: " + said.strip()[:80])
    time.sleep(5)
    p.snap("telefonata")
    still = p.find("btnShutter")
    going = bool(still) and "Ferma" in (still.desc or "")
    p.sh("input keyevent CALL")
    time.sleep(5)
    p.snap("telefonata_risposta")
    run(["adb", "emu", "gsm", "cancel", "3331234567"], 20)
    time.sleep(3)
    if not p.focused():
        p.start(2)
    n = p.wait_id("btnShutter", 20)
    if "Ferma" in (n.desc or ""):
        p.tap_xy(n.cx, n.cy)
    got = p.wait_new(before, "video", sec=40)
    if not got:
        raise Fail("il video interrotto dalla telefonata è andato perso")
    _, v = read_video(p, got[0])
    standing(p, "dopo la telefonata")
    record(p, 3)
    return ("registrava anche mentre squillava" if going else "squillando si è fermata") + ": " + vfmt(v)


@test("Fotocamera e microfono spenti dalle impostazioni rapide, poi riaccesi", "vita")
def t_privacy(p):
    p.fresh(clear=True)
    p.check_live("avvio", 20)
    try:
        said = p.sh("cmd sensor_privacy enable 0 camera")
        time.sleep(4)
        p.snap("fotocamera_spenta")
        p.stop()
        p.start(6)
        p.snap("aperta_da_spenta")
        words = notice_now(p)
        if p.crashes():
            raise Fail("con la fotocamera spenta l'app si è chiusa o bloccata")
    finally:
        p.sh("cmd sensor_privacy disable 0 camera")
    time.sleep(3)
    if not p.focused():
        # La domanda del telefono ("sbloccare la fotocamera?")
        p.sh("input keyevent BACK")
        time.sleep(1)
    standing(p, "fotocamera riaccesa")
    good_photo(p, p.shoot(sec=40)[0])
    to_video(p)
    try:
        p.sh("cmd sensor_privacy enable 0 microphone")
        time.sleep(1)
        p.tap("btnShutter", settle=6)
        p.snap("microfono_spento")
    finally:
        p.sh("cmd sensor_privacy disable 0 microphone")
    time.sleep(1)
    if not p.focused():
        p.sh("input keyevent BACK")
        time.sleep(1)
    if not p.focused():
        p.start(2)
    n = p.wait_id("btnShutter", 20)
    if "Ferma" in (n.desc or ""):
        p.tap_xy(n.cx, n.cy)
        time.sleep(4)
    standing(p, "microfono riacceso")
    record(p, 3)
    return f"avviso con la fotocamera spenta: {words or 'nessuno, ci pensa il telefono'}" + (f" ({said.strip()[:60]})" if said.strip() else "")


@test("Microfono negato: il video si registra lo stesso", "vita")
def t_no_mic(p):
    p.fresh(clear=True)
    p.stop()
    p.sh(f"pm revoke {p.pkg} android.permission.RECORD_AUDIO")
    try:
        p.start(4)
        to_video(p)
        before = p.media("video")
        p.tap("btnShutter", settle=2.5)
        p.snap("domanda_microfono")
        asked = False
        # Mentre la finestra si apre i tocchi non contano: si insiste finché non se ne va
        for _ in range(10):
            deny = next((n for n in p.dump() if "permission_deny" in n.id), None)
            if deny:
                asked = True
                p.tap_xy(deny.cx, deny.cy)
            elif asked:
                break
            time.sleep(1.5)
        if not asked:
            raise Fail("nessuna domanda sul microfono")
        n = p.wait_id("btnShutter", 20)
        alone = "Ferma" in (n.desc or "")
        if not alone:
            p.tap_xy(n.cx, n.cy)
            time.sleep(1)
        if not wait_recorded(p, 3, time.time() + 45):
            raise Fail("senza microfono la registrazione non va avanti")
        p.tap("btnShutter")
        got = p.wait_new(before, "video", sec=40)
        if not got:
            raise Fail("senza microfono il video non si salva")
        _, v = read_video(p, got[0])
        if v["audio"]:
            raise Fail("il microfono è negato ma il video ha l'audio")
    finally:
        p.grant()
    p.start(3)
    standing(p, "microfono concesso")
    return ("parte da sola dopo il no" if alone else "dopo il no serve un altro tocco") + ": " + vfmt(v)


@test("Animazioni del telefono spente e risparmio energetico", "vita")
def t_still(p):
    scales = ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
    for k in scales:
        p.sh(f"settings put global {k} 0")
    p.sh("cmd battery unplug; cmd power set-mode 1")
    try:
        p.fresh(clear=True)
        p.check_live("avvio", 20)
        for rid in ("btnModePortrait", "btnModeNight", "btnModePhotoStd"):
            p.tap(rid, sec=12, settle=3)
            p.vf = None
            p.check_live(SPOKEN[rid], 20)
        open_settings(p)
        p.snap("impostazioni_senza_animazioni")
        close_settings(p)
        if p.find("settingsList"):
            raise Fail("le impostazioni non si chiudono")
        p.tap("btnStylesToggle", settle=2.5)
        p.snap("stili_senza_animazioni")
        p.sh("input keyevent BACK")
        time.sleep(1.5)
        p.tap("btnSwitchCamera", sec=12, settle=3)
        p.vf = None
        p.check_live("davanti", 20)
        p.tap("btnSwitchCamera", sec=12, settle=3)
        p.vf = None
        p.check_live("dietro", 20)
        good_photo(p, p.shoot(sec=40)[0])
        to_video(p)
        record(p, 3)
        to_photo(p)
        p.snap("alla_fine")
    finally:
        for k in scales:
            p.sh(f"settings put global {k} 1")
        p.sh("cmd power set-mode 0; cmd battery reset")
    return "modalità, impostazioni, stili, frontale, foto e video a posto"


@test("Tendina delle notifiche aperta mentre si registra e mentre si scatta", "vita")
def t_shade(p):
    p.fresh(clear=True)
    to_video(p)
    before = p.media("video")
    p.tap("btnShutter", settle=1.0)
    if not wait_recorded(p, 2, time.time() + 45):
        raise Fail("la registrazione non va avanti")
    p.sh("cmd statusbar expand-notifications")
    time.sleep(4)
    p.snap("tendina")

    def put_away():
        """Su un telefono emulato lento la tendina si apre e si chiude con secondi di ritardo: finché è lì i tocchi sono suoi."""
        end = time.time() + 40
        while time.time() < end:
            p.sh("cmd statusbar collapse")
            time.sleep(2.5)
            if p.focused():
                time.sleep(1.5)
                if p.focused():
                    return
    put_away()
    n = p.wait_id("btnShutter", 20)
    if "Ferma" not in (n.desc or ""):
        raise Fail("aprendo la tendina la registrazione si è fermata da sola")
    wait_recorded(p, 5, time.time() + 45)
    p.tap("btnShutter")
    got = p.wait_new(before, "video", sec=40)
    if not got:
        raise Fail("il video non si salva")
    _, v = read_video(p, got[0])
    to_photo(p)
    before = p.media()
    p.tap("btnShutter", settle=0.05)
    p.sh("cmd statusbar expand-settings")
    time.sleep(2)
    put_away()
    if not p.wait_new(before, sec=35):
        raise Fail("la foto scattata aprendo la tendina è andata persa")
    time.sleep(1)
    standing(p, "dopo la tendina")
    return vfmt(v)


@test("Ultima foto cancellata dalla galleria, poi un tocco sulla miniatura", "vita")
def t_deleted(p):
    p.fresh(clear=True)
    row = p.shoot()[0]
    time.sleep(3)
    p.sh(f"content delete --uri content://media/external/images/media/{row['_id']}")
    time.sleep(3)
    p.snap("miniatura_dopo")
    p.tap("btnGallery", settle=4)
    p.snap("galleria_dopo")
    where = "galleria" if not p.focused() else "avviso: " + notice_now(p)
    if p.crashes():
        raise Fail("toccando la miniatura l'app si è chiusa o bloccata")
    if not p.focused():
        p.sh("input keyevent HOME")
        time.sleep(1)
        p.start(2)
    standing(p, "dopo la galleria")
    good_photo(p, p.shoot()[0])
    return "si apre " + where


@test("Poca memoria di lavoro: Android chiede di liberarne, in ogni momento", "vita")
def t_trim(p):
    p.fresh(clear=True)
    p.check_live("avvio", 20)
    for level in ("RUNNING_MODERATE", "RUNNING_LOW", "RUNNING_CRITICAL"):
        p.sh(f"am send-trim-memory {p.pkg} {level}")
        time.sleep(1)
    good_photo(p, p.shoot()[0])
    before = p.media()
    p.tap("btnShutter", settle=0.1)
    p.sh(f"am send-trim-memory {p.pkg} RUNNING_CRITICAL")
    if not p.wait_new(before, sec=35):
        raise Fail("la foto è andata persa")
    p.sh("input keyevent HOME")
    time.sleep(2)
    for level in ("HIDDEN", "BACKGROUND", "MODERATE", "COMPLETE"):
        p.sh(f"am send-trim-memory {p.pkg} {level}")
        time.sleep(0.5)
    p.start(2)
    standing(p, "dopo il rientro")
    good_photo(p, p.shoot()[0])
    return "a posto"


@test("Schermo diviso con un'altra app, poi di nuovo intero", "vita")
def t_split(p):
    p.fresh(clear=True)
    p.check_live("avvio", 20)
    whole = p.wait_id("rootLayout").h
    p.sh("am start -a android.settings.SETTINGS")
    time.sleep(3)
    p.start(3)
    m = re.search(r"taskId=(\d+): " + re.escape(p.pkg), p.sh("am stack list"))
    if not m:
        raise Skip("numero della schermata non trovato")
    shell = "dumpsys activity service SystemUIService WMShell splitscreen"
    said = p.sh(f"{shell} moveToSideStage {m.group(1)} 1")
    time.sleep(6)
    p.snap("schermo_diviso")
    n = p.find("rootLayout")
    split = bool(n) and n.h < whole * 0.85
    if p.crashes():
        raise Fail("dividendo lo schermo l'app si è chiusa o bloccata")
    note = ""
    if split:
        shutter = p.find("btnShutter")
        note = f"alta {n.h} di {whole}, scatto " + (f"a {shutter.t}-{shutter.b}" if shutter else "non in vista")
        if shutter:
            before = p.media()
            p.tap_xy(shutter.cx, shutter.cy)
            note += ", foto " + ("salvata" if p.wait_new(before, sec=30) else "NON salvata")
        # Il divisorio trascinato giù: all'app resta un terzo scarso dello schermo
        full = n.b + (whole - n.b if whole > n.b else 0)
        p.swipe(n.cx, n.t - 8, n.cx, n.t + full * 0.24, 700)
        time.sleep(5)
        p.snap("schermo_diviso_stretto")
        small = p.find("rootLayout")
        if p.crashes():
            raise Fail("stringendo la finestra l'app si è chiusa o bloccata")
        note += f"; stretta a {small.h if small else '?'}"
    p.sh(f"{shell} removeFromSideStage {m.group(1)}")
    time.sleep(3)
    p.sh("input keyevent HOME")
    time.sleep(1.5)
    p.start(4)
    p.snap("di_nuovo_intero")
    standing(p, "di nuovo a schermo intero")
    good_photo(p, p.shoot()[0])
    if not split:
        raise Skip("il telefono non divide lo schermo con questa app: " + " ".join(said.split())[:120])
    return note


@test("Pieghevole che si apre e si chiude, tablet di traverso", "vita")
def t_fold(p):
    """Da Android 16, su schermi larghi almeno 600 dp, il blocco in verticale non vale più: l'app deve almeno restare in piedi."""
    p.fresh(clear=True)
    p.check_live("avvio", 20)
    out = []
    try:
        for name, size, dens in (("aperto", "1840x2208", 360), ("di traverso", "2560x1600", 320), ("stretto", "1080x2520", 480)):
            p.sh(f"wm size {size}; wm density {dens}")
            time.sleep(6)
            p.start(4)
            p.snap("schermo_" + name.replace(" ", "_"))
            if p.crashes():
                raise Fail(f"schermo {name}: l'app si è chiusa o bloccata")
            p.vf = None
            p.check_live(name, 25)
            n = p.find("btnShutter")
            if not n:
                out.append(f"{name}: scatto non in vista")
                continue
            before = p.media()
            p.tap_xy(n.cx, n.cy)
            out.append(f"{name}: foto " + ("salvata" if p.wait_new(before, sec=30) else "NON salvata"))
    finally:
        p.sh("wm size reset; wm density reset")
        if os.environ.get("SCHERMO_L"):
            p.sh(f"wm size {os.environ['SCHERMO_L']}x{os.environ.get('SCHERMO_A', '')}")
    time.sleep(5)
    p.start(3)
    standing(p, "di nuovo come prima")
    return "; ".join(out)


@test("Lingua da destra a sinistra e testi grandi", "vita")
def t_rtl(p):
    p.fresh(clear=True)
    try:
        p.sh(f"cmd locale set-app-locales {p.pkg} --locales ar-EG")
        p.sh("settings put system font_scale 1.5")
        time.sleep(5)
        p.start(3)
        p.snap("arabo_foto")
        standing(p, "in arabo")
        open_settings(p)
        p.snap("arabo_impostazioni")
        close_settings(p)
        p.tap("btnStylesToggle", settle=2.5)
        p.snap("arabo_stili")
        p.sh("input keyevent BACK")
        time.sleep(1.5)
        good_photo(p, p.shoot()[0])
    finally:
        p.sh(f"cmd locale set-app-locales {p.pkg} --locales ''")
        p.sh("settings put system font_scale 1.0")
    time.sleep(4)
    p.start(3)
    standing(p, "di nuovo in italiano")
    return "a posto"


@test("Maratona: azioni di tutti i giorni in ordine sparso, di corsa", "maratona")
def t_marathon(p):
    """
    Come una persona impaziente: cambia modalità, gira la fotocamera, scatta, registra, esce a metà, spegne lo schermo, rientra. Ogni
    tanto si controlla che l'app sia ancora in piedi: davanti, mirino vivo, una foto che arriva e un filmato che si salva.
    """
    import random
    seed = int(os.environ.get("SEME", "0")) or int(time.time()) % 100000
    rnd = random.Random(seed)
    p.fresh(clear=True)
    p.check_live("avvio", 20)

    def places():
        out = {}
        for rid in ("btnPrimaryPhoto", "btnPrimaryVideo", "btnSwitchCamera", "btnShutter", "btnCameraSettings", "btnStylesToggle", "btnOneHandZoom", "zoomBar"):
            n = p.find(rid, nodes)
            if n:
                out[rid] = n
        return out

    nodes = p.dump()
    fixed = places()
    box = p.find("viewfinderCard", nodes)
    bar = fixed["zoomBar"]
    # I numeri come stanno dietro: davanti sono due, in mezzo, e toccando gli altri si finisce sull'immagine
    stops = sorted(n.cx for n in nodes if re.match(r"Zoom \d", n.desc or ""))
    names_y = (box.b + fixed["btnShutter"].t) // 2
    wide = p.size()[0] if hasattr(p, "size") else box.r + box.l
    done = []

    def at(rid):
        n = fixed[rid]
        p.tap_xy(n.cx, n.cy)

    def rest():
        time.sleep(rnd.choice((0.05, 0.1, 0.25, 0.5, 1.0, 2.0)))

    def name():
        p.tap_xy(wide * rnd.choice((0.33, 0.52, 0.70)), names_y)

    def number():
        p.tap_xy(rnd.choice(stops + [(stops[0] + stops[-1]) / 2]), bar.cy)

    def drag():
        a, b = rnd.sample(stops, 2)
        p.swipe(a, bar.cy, b, bar.cy, rnd.choice((120, 300, 700)))

    def away():
        p.sh("input keyevent " + rnd.choice(("HOME", "HOME", "BACK", "APP_SWITCH")))
        rest()
        p.start(0.1)

    def dark():
        p.sh("input keyevent SLEEP")
        rest()
        p.sh("input keyevent WAKEUP; wm dismiss-keyguard")

    def style():
        at("btnStylesToggle")
        rest()
        p.swipe(wide * 0.75, box.cy, wide * 0.25, box.cy, 160)
        rest()
        p.tap_xy(wide * 0.5, box.cy)

    def panel():
        at("btnCameraSettings")
        rest()
        at("btnCameraSettings")

    actions = [
        ("Foto", lambda: at("btnPrimaryPhoto"), 3), ("Video", lambda: at("btnPrimaryVideo"), 3), ("modalità", name, 4),
        ("gira", lambda: at("btnSwitchCamera"), 3), ("scatto", lambda: at("btnShutter"), 6), ("numero", number, 3), ("zoom col dito", drag, 2),
        ("esce e rientra", away, 3), ("schermo spento", dark, 1), ("stile", style, 1), ("impostazioni", panel, 1),
        ("fuoco", lambda: p.tap_xy(wide * 0.4, box.cy), 1)
    ]
    bag = [(n, f) for n, f, w in actions for _ in range(w)]

    tired = [0]

    def rested():
        """Vero se il telefono emulato si era piantato per conto suo (vedi [Phone.breathless]): si riapre l'app e si va avanti."""
        found = p.crashes()
        if not found or not p.breathless(found):
            return False
        tired[0] += 1
        run(["adb", "logcat", "-c"])
        p.stop()
        p.start(5)
        return True

    def healthy(k):
        """Torna a Foto e controlla che tutto funzioni ancora. Le ultime azioni finiscono nel messaggio."""
        story = f"seme {seed}, giro {k}, prima: " + " > ".join(done[-14:])
        rested()
        # Appena scattata una foto al posto delle modalità ci sono i social: un tocco lì apre l'elenco per condividere
        for _ in range(4):
            if p.focused():
                break
            p.sh("am force-stop com.android.intentresolver")
            p.sh("input keyevent BACK")
            p.start(3)
        if not p.focused():
            p.start(2)
        # Un filmato può essere ancora in corso, o un pannello aperto
        for _ in range(3):
            n = p.find("btnShutter")
            if n and "Ferma" in (n.desc or ""):
                p.tap_xy(n.cx, n.cy)
                time.sleep(3)
            n = p.find("btnPrimaryPhoto")
            if n:
                break
            p.sh("input keyevent BACK")
            time.sleep(1.5)
            if not p.focused():
                p.start(2)
        try:
            p.tap("btnPrimaryPhoto", sec=12, settle=2.5)
            # A 1x: ingrandita, la scena finta è una tinta sola e non si vede se è viva
            p.tap("btnLens1x", sec=12, settle=1.5)
            p.vf = None
            p.check_live("maratona", 25)
            if k % 2:
                before = p.media()
                p.tap("btnShutter", settle=0.3)
                if not p.wait_new(before, sec=35):
                    raise Fail("la foto non arriva")
            else:
                to_video(p)
                before = p.media("video")
                p.tap("btnShutter", settle=3.0)
                wait_recorded(p, 2, time.time() + 30)
                p.tap("btnShutter", settle=1.0)
                if not p.wait_new(before, "video", sec=30):
                    raise Fail("il video non si salva")
            if p.crashes() and not rested():
                raise Fail("l'app si è chiusa o bloccata")
        except Fail as e:
            if rested():
                return
            raise Fail(f"{e} [{story}]")

    end = time.time() + float(os.environ.get("MINUTI", "14")) * 60
    k = 0
    while time.time() < end:
        for _ in range(rnd.randint(5, 12)):
            n, f = rnd.choice(bag)
            done.append(n)
            f()
            rest()
        k += 1
        healthy(k)
    return f"seme {seed}: {len(done)} azioni, {k} controlli, sempre in piedi" + (f" ({tired[0]} volte il telefono emulato non ce la faceva a disegnare)" if tired[0] else "")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--pkg", required=True)
    ap.add_argument("--apk")
    ap.add_argument("--out", required=True)
    ap.add_argument("--solo", default="", help="gruppi separati da virgole; ~testo sceglie le prove per nome")
    ap.add_argument("--salta", default="")
    ap.add_argument("--nome", default="", help="solo le prove il cui nome contiene questa espressione")
    ap.add_argument("--monkey", type=int, default=0)
    ap.add_argument("--titolo", default="")
    ap.add_argument("--max-min", type=float, default=45)
    ap.add_argument("--mirino", default="auto", choices=("auto", "classico", "fluido"),
                    help="auto = zoom fluido solo nel gruppo zoom: su un telefono emulato è troppo lento per il resto")
    ap.add_argument("--schermo", help="schermo.jar per leggere lo schermo in fretta (vedi Schermo.java)")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    p = Phone(a.pkg, a.out)
    p.monkey = a.monkey
    if a.schermo and os.path.exists(a.schermo):
        p.fast = FastScreen(a.schermo)
    if a.apk:
        p.sh(f"pm uninstall {a.pkg}")
        print(run(["adb", "install", "-r", a.apk], 300).strip()[-200:], flush=True)
        print("Codice preparato all'installazione:", " ".join(p.sh(f"dumpsys package dexopt | grep -A4 '{a.pkg}]'").split())[:300], flush=True)
    p.sh("svc power stayon true; settings put system screen_off_timeout 1800000")
    # Un telefono emulato lento mostra "System UI isn't responding" sopra a tutto. I blocchi dell'app si leggono dal registro
    p.sh("settings put global hide_error_dialogs 1")
    p.unusual()
    # Le guide del sistema a schermo intero coprono i pulsanti
    p.sh("settings put secure immersive_mode_confirmations confirmed")
    ver = re.search(r"versionName=(\S+)", p.sh(f"dumpsys package {a.pkg}"))
    print(f"### {a.titolo} Android API {p.api}, {p.sh('getprop ro.product.manufacturer').strip()} "
          f"{p.sh('getprop ro.product.model').strip()}, app {ver.group(1) if ver else '?'}", flush=True)
    open(os.path.join(a.out, "fotocamere.txt"), "w").write(p.camera_state())

    only = [x for x in a.solo.split(",") if x]
    skip = [x for x in a.salta.split(",") if x]
    results = []
    t0 = time.time()
    run(["adb", "logcat", "-c"])
    if only and "avvio" not in only:
        p.grant()  # di solito li concede il gruppo "avvio"
    for name, group, fn in TESTS:
        # Il giro unico ripete in breve le altre prove: si fa solo chiedendolo
        chosen = (not only and group != "giro") or group in only or any(x[0] == "~" and re.search(x[1:], name, re.I) for x in only)
        if not chosen or group in skip or (group == "monkey" and a.monkey <= 0):
            continue
        if a.nome and not re.search(a.nome, name, re.I):
            continue
        if time.time() - t0 > a.max_min * 60:
            results.append({"prova": name, "gruppo": group, "esito": "NON ESEGUITA", "nota": "tempo scaduto"})
            continue
        t = time.time()
        log_all(p)
        p.patient_styles = True
        p.fluid = a.mirino == "fluido" or (a.mirino == "auto" and group in ("zoom", "notte", "fluido"))
        try:
            note = fn(p) or ""
            state = "OK"
        except Skip as e:
            note, state = str(e), "SALTATA"
        except Fail as e:
            note, state = str(e), "FALLITA"
        except subprocess.TimeoutExpired as e:
            note, state = f"adb non risponde: {e.cmd[-1][:80]}", "FALLITA"
        except Exception as e:  # errore del collaudo, non per forza dell'app
            note, state = f"{type(e).__name__}: {e} | {traceback.format_exc().splitlines()[-3].strip()}", "ERRORE"
        cr = []
        try:
            cr = p.crashes()
        except Exception:
            pass
        tired = False
        try:
            tired = bool(cr) and p.breathless(cr)
        except Exception:
            pass
        if tired:
            state = "SALTATA"
            note += " || il telefono emulato non riusciva a disegnare: qui la prova non dice niente"
        elif cr:
            state = "CRASH"
            # Se non rispondeva, Android ha scritto che cosa stava facendo ogni filo
            try:
                last = p.sh("ls -t /data/anr | head -1").strip()
                if last:
                    p.pull("/data/anr/" + last, os.path.join(a.out, f"blocco_{len(results):02d}.txt"))
            except Exception:
                pass
            for k, c in enumerate(cr):
                with open(os.path.join(a.out, f"crash_{len(results):02d}_{k}.txt"), "w") as fh:
                    fh.write(c)
            first = [x for x in cr[0].splitlines() if "Exception" in x or "Error" in x or "ANR" in x or "signal" in x]
            note += " || CRASH: " + (first[1] if len(first) > 1 else first[0] if first else cr[0][:200])[:260]
        if state in ("FALLITA", "CRASH", "ERRORE"):
            try:
                p.snap("KO_" + re.sub(r"\W+", "_", name)[:40])
            except Exception:
                pass
            with open(os.path.join(a.out, f"log_{len(results):02d}.txt"), "w") as fh:
                fh.write(run(["adb", "logcat", "-d", "-v", "time", "-t", "20000"], 60))
            # Se il telefono emulato si è riavviato da solo, qui c'è scritto perché: le ultime righe del nucleo prima di fermarsi
            last = run(["adb", "shell", "su 0 cat /sys/fs/pstore/console-ramoops-0 2>/dev/null | tail -n 400"], 60)
            if len(last) > 400:
                with open(os.path.join(a.out, f"nucleo_{len(results):02d}.txt"), "w") as fh:
                    fh.write(last)
            p.threads(os.path.join(a.out, f"fili_{len(results):02d}.txt"))
        run(["adb", "logcat", "-c"])
        results.append({"prova": name, "gruppo": group, "esito": state, "nota": note, "sec": round(time.time() - t, 1)})
        print(f"[{state:8s}] {name} ({time.time() - t:.0f}s) {note}", flush=True)
    json.dump(results, open(os.path.join(a.out, "risultati.json"), "w"), ensure_ascii=False, indent=1)
    n = {k: sum(r["esito"] == k for r in results) for k in ("OK", "FALLITA", "CRASH", "ERRORE", "SALTATA", "NON ESEGUITA")}
    print("### TOTALE", n, f"in {(time.time() - t0) / 60:.1f} min", flush=True)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a") as fh:
            fh.write(f"### {a.titolo or a.pkg} (API {p.api})\n\n| Prova | Esito | Nota |\n|---|---|---|\n")
            for r in results:
                fh.write(f"| {r['prova']} | {r['esito']} | {r['nota'].replace('|', '/')[:300]} |\n")
            fh.write("\n")
    return 1 if n["FALLITA"] or n["CRASH"] or n["ERRORE"] else 0


if __name__ == "__main__":
    sys.exit(main())
