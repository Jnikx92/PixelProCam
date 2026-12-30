#!/usr/bin/env python3
"""
Giro veloce sulla schermata "punta e scatta" (dalla 6.17): tocca tutto quello che si può toccare, fotografa ogni stato e
controlla che i tasti stiano fermi, che l'immagine cresca verso l'alto e che stile, specchio e video finiscano nei file.

  python3 schermata.py --pkg com.nico.gcampro.prova --apk GcamPro.apk --out risultati --schermo schermo.jar

Usa gli attrezzi di collaudo.py; le fotografie a piena misura vanno in <out>/schermo.
"""
import os
import re
import sys
import time

import numpy as np
from PIL import Image

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import collaudo as c
from collaudo import Fail, Skip, asked_zoom, fmt, good_photo, read_video, run, test, vfmt, video_frame_ok, wait_recorded

c.TESTS.clear()

FIXED = ["btnGallery", "btnQuickShareToggle", "btnShutter", "btnOneHandZoom", "btnSwitchCamera", "btnStylesToggle", "btnCameraSettings"]


# ---------------------------------------------------------------------------------------------- attrezzi

def pic(p, name):
    d = os.path.join(p.out, "schermo")
    os.makedirs(d, exist_ok=True)
    p.pics = getattr(p, "pics", 0) + 1
    img = p.screen()
    img.save(os.path.join(d, f"{p.pics:02d}_{name}.jpg"), quality=93)
    return img


def by_desc(p, text, nodes=None):
    for n in nodes if nodes is not None else p.dump():
        if n.desc == text and n.w > 2 and n.h > 2:
            return n
    return None


def tap_desc(p, text, sec=6, settle=0.9):
    end = time.time() + sec
    while True:
        n = by_desc(p, text)
        if n:
            p.tap_xy(n.cx, n.cy)
            time.sleep(settle)
            return n
        if time.time() > end:
            raise Fail(f"«{text}» non compare")
        time.sleep(0.4)


def places(p, nodes=None):
    nodes = nodes or p.dump()
    out = {}
    for n in nodes:
        if n.id in FIXED and n.w > 2:
            out[n.id] = (n.cx, n.cy)
    return out


def picture(p, nodes=None):
    n = p.find("viewfinderCard", nodes)
    if not n:
        raise Fail("mirino non presente")
    return n.l, n.t, n.r, n.b


def same_places(p, where, first):
    now = places(p)
    moved = [k for k in now if k in first and max(abs(now[k][0] - first[k][0]), abs(now[k][1] - first[k][1])) > 3]
    if moved:
        raise Fail(f"{where}: si sono spostati {', '.join(moved)}")


def fresh(p, clear=False):
    p.fresh(clear)
    p.vf = None
    p.check_live("avvio", 25)


def setting(p, text, done=True):
    if not p.find("settingsSheet"):
        p.tap("btnCameraSettings", settle=1.0)
    tap_desc(p, text)
    if done:
        tap_desc(p, "Fatto", settle=1.6)
        p.vf = None


def mode(p, name, sec=10):
    """Sceglie una modalità dal suo nome e controlla che sia davvero quella accesa."""
    end = time.time() + sec
    while True:
        tap_desc(p, f"Modalità {name}", sec=9, settle=2.2)
        n = by_desc(p, f"Modalità {name}")
        if n and n.selected:
            break
        if time.time() > end:
            raise Fail(f"toccando {name} la modalità non cambia")
    p.vf = None
    return p.check_live(name, 25)


def go(p, what, settle=2.6):
    """Foto o Video, dal gruppo in basso."""
    tap_desc(p, what, settle=settle)
    p.vf = None
    p.check_live(what, 20)


def colours(img):
    a = np.asarray(img.convert("RGB"), dtype=np.float32)
    return float((np.abs(a[..., 0] - a[..., 1]) + np.abs(a[..., 1] - a[..., 2])).mean())


def style(p, name):
    """Sceglie uno stile toccandone il nome; se non è in vista fa scorrere la riga."""
    for _ in range(6):
        nodes = p.dump()
        n = by_desc(p, f"Stile {name}", nodes)
        wide = p.find("rootLayout", nodes)
        if n and n.cx > 20 and n.cx < wide.r - 20:
            p.tap_xy(n.cx, n.cy)
            time.sleep(1.3)
            return
        row = p.find("styleScroll", nodes)
        if not row:
            raise Fail("riga degli stili non presente")
        to_right = not n or n.cx >= wide.r - 20
        a, b = (row.r - 60, row.l + 60) if to_right else (row.l + 60, row.r - 60)
        p.swipe(a, row.cy, b, row.cy, 350)
        time.sleep(0.9)
    raise Fail(f"stile {name} non trovato")


def record(p, sec=3, name=None):
    before = p.media("video")
    n = p.wait_id("btnShutter")
    p.tap_xy(n.cx, n.cy)
    if not wait_recorded(p, 1, time.time() + 40):
        raise Fail("la registrazione non parte")
    if name:
        pic(p, name)
    wait_recorded(p, sec, time.time() + 40)
    p.tap_xy(n.cx, n.cy)
    got = p.wait_new(before, "video", sec=30)
    if not got:
        raise Fail("il video non è stato salvato")
    path, v = read_video(p, got[0])
    video_frame_ok(p, path)
    return path, v


def frame_of(path):
    f = path + ".png"
    run(["ffmpeg", "-v", "error", "-y", "-ss", "1", "-i", path, "-frames:v", "1", f], 60)
    return Image.open(f)


# ---------------------------------------------------------------------------------------------- prove

@test("Foto: apertura, posti dei tasti, scatto", "schermata")
def t_open(p):
    fresh(p, clear=True)
    p.home = places(p)
    missing = [k for k in FIXED if k not in p.home]
    if missing:
        raise Fail("mancano " + ", ".join(missing))
    p.box43 = picture(p)
    pic(p, "foto_4_3")
    began = re.search(r"TotalTime: (\d+)", p.started or "")
    i = good_photo(p, p.shoot()[0])
    time.sleep(1.0)
    pic(p, "dopo_lo_scatto_social")
    nodes = p.dump()
    if not p.find("quickShareDock", nodes):
        raise Fail("dopo lo scatto i social non compaiono")
    time.sleep(6.5)
    if p.find("quickShareDock"):
        raise Fail("i social non se ne vanno da soli")
    fresh(p)
    g = p.wait_id("btnGallery")
    img = np.asarray(p.screen().crop((g.l + 12, g.t + 12, g.r - 12, g.b - 12)).convert("L"), dtype=np.float32)
    if img.std() < 4 and img.mean() < 70:
        raise Fail("alla riapertura il tondo della galleria è vuoto")
    return f"schermata pronta in {began.group(1) if began else '?'} ms; {fmt(i)}"


@test("Impostazioni e 16:9: l'immagine cresce verso l'alto, i tasti stanno fermi", "schermata")
def t_format(p):
    fresh(p)
    p.tap("btnCameraSettings", settle=1.4)
    pic(p, "impostazioni_foto")
    tap_desc(p, "Formato: 16:9", settle=2.5)
    pic(p, "impostazioni_16_9")
    tap_desc(p, "Fatto", settle=2.0)
    p.vf = None
    p.check_live("16:9", 20)
    box = picture(p)
    pic(p, "foto_16_9")
    same_places(p, "16:9", p.home)
    up, down = p.box43[1] - box[1], box[3] - p.box43[3]
    if up < 60 or up < down:
        raise Fail(f"l'immagine non cresce verso l'alto: su {up}, giù {down}")
    i = good_photo(p, p.shoot()[0])
    ratio = max(i["w"], i["h"]) / min(i["w"], i["h"])
    if abs(ratio - 16 / 9) > 0.03:
        raise Fail(f"foto non in 16:9: {fmt(i)}")
    setting(p, "Formato: 4:3")
    time.sleep(1.5)
    back = picture(p)
    if max(abs(a - b) for a, b in zip(back, p.box43)) > 3:
        raise Fail(f"tornando in 4:3 il mirino non è al suo posto: {back} invece di {p.box43}")
    return f"su {up}, giù {down} pixel; {fmt(i)}"


@test("Stili: vetri che scorrono, niente scritte a scelta fatta, stile nella foto", "schermata")
def t_styles(p):
    fresh(p)
    p.tap("btnStylesToggle", settle=1.8)
    pic(p, "stili_aperti")
    style(p, "Vaniglia")
    pic(p, "stile_vaniglia")
    l, t, r, b = picture(p)
    y, d = (t + b) // 2, p.dens
    p.sh(f"input motionevent DOWN {(l + r) // 2 + int(80 * d)} {y}; input motionevent MOVE {(l + r) // 2 + int(20 * d)} {y}; "
         f"input motionevent MOVE {(l + r) // 2 - int(60 * d)} {y}")
    time.sleep(0.5)
    pic(p, "vetro_a_meta")
    p.sh(f"input motionevent MOVE {(l + r) // 2 - int(90 * d)} {y}; input motionevent UP {(l + r) // 2 - int(90 * d)} {y}")
    time.sleep(1.5)
    pic(p, "stile_dopo_il_dito")
    now = [n.desc for n in p.dump() if n.desc.startswith("Stile ") and n.selected]
    if now and now != ["Stile Editorial"]:
        raise Fail(f"scorrendo il vetro da Vaniglia ci si aspetta Editorial, è scelto {now}")
    style(p, "Black Tie")
    pic(p, "stile_black_tie")
    p.tap("btnStylesToggle", settle=1.8)
    img = pic(p, "stili_chiusi_black_tie")
    seen = colours(img.crop((l + 40, t + 40, r - 40, b - int(90 * d))))
    if p.find("styleTitles"):
        raise Fail("il nome dello stile resta scritto sull'immagine")
    row = p.shoot()[0]
    i = good_photo(p, row)
    time.sleep(3)
    path = p.fetch(row)
    grey = colours(Image.open(path).resize((400, 300)))
    if seen > 8 or grey > 4:
        raise Fail(f"Black Tie non è in bianco e nero: mirino {seen:.1f}, foto {grey:.1f}")
    p.style_kept = True
    return f"mirino {seen:.1f}, foto {grey:.1f} (0 = grigio); {fmt(i)}"


@test("Video: stile nel filmato, notturno, tasti fermi", "schermata")
def t_video(p):
    fresh(p)
    p.tap("btnStylesToggle", settle=1.5)
    style(p, "Black Tie")
    p.tap("btnStylesToggle", settle=1.2)
    go(p, "Video")
    pic(p, "video")
    same_places(p, "Video", p.home)
    if p.find("styleTitles"):
        raise Fail("nome dello stile sull'immagine in Video")
    path, v = record(p, 3, "video_registra")
    grey = colours(frame_of(path).resize((320, 180)))
    if grey > 6:
        raise Fail(f"lo stile non è nel filmato ({grey:.1f}); {vfmt(v)}")
    time.sleep(1)
    mode(p, "Notturno")
    time.sleep(1.5)
    pic(p, "video_notturno")
    # In Video il telefono emulato disegna 3 immagini al secondo: la cornice ci mette di più a fermarsi
    p.tap("btnCameraSettings", settle=6)
    pic(p, "impostazioni_video")
    sheet, bar = p.find("settingsSheet"), p.find("zoomBar")
    if bar and sheet and bar.cy > sheet.t:
        raise Fail(f"in Video le impostazioni coprono la barra dello zoom: barra a {bar.cy}, pannello da {sheet.t}")
    tap_desc(p, "Fatto")
    return f"filmato {grey:.1f} (0 = grigio), {vfmt(v)}"


@test("Davanti: Foto e Ritratto, 1x e 1,4x nei video, flash con lo schermo", "schermata")
def t_front(p):
    p.front_lamp = False
    fresh(p)
    p.tap("btnSwitchCamera", settle=3)
    p.vf = None
    p.check_live("davanti", 20)
    pic(p, "davanti_foto")
    same_places(p, "davanti", p.home)
    nodes = p.dump()
    for z in ("Zoom 0,7×", "Zoom 1×"):
        if not by_desc(p, z, nodes):
            raise Fail(f"davanti in Foto manca «{z}»")
    out = []
    # Notturna e Macro servono solo dietro (richiesta del 30/12)
    for name in ("Notturna", "Macro"):
        if by_desc(p, f"Modalità {name}", nodes):
            raise Fail(f"davanti in Foto c'è ancora {name}")
    for name in ("Ritratto", "Foto"):
        mode(p, name)
        pic(p, f"davanti_{name.lower()}")
        if name != "Foto":
            out.append(f"{name}: {fmt(good_photo(p, p.shoot(sec=45)[0]))}")
    p.tap("btnCameraSettings", settle=1.2)
    pic(p, "davanti_impostazioni")
    if by_desc(p, "Flash: Sì") and not by_desc(p, "Flash: Torcia"):
        tap_desc(p, "Flash: Sì")
        tap_desc(p, "Fatto", settle=1.5)
        before = p.media()
        n = p.wait_id("btnShutter")
        p.tap_xy(n.cx, n.cy)
        light = 0
        for _ in range(3):
            img = p.screen()
            m = float(np.asarray(img.convert("L"), dtype=np.float32).mean())
            if m > light:
                light = m
                img.save(os.path.join(p.out, "schermo", "davanti_flash.jpg"), quality=90)
        got = p.wait_new(before, "images", 1, 25)
        time.sleep(1.5)
        after = float(np.asarray(p.screen().convert("L"), dtype=np.float32).mean())
        if light < 215 or not got or after > 200:
            raise Fail(f"flash con lo schermo: luce {light:.0f}, foto {len(got)}, dopo {after:.0f}")
        out.append(f"flash a schermo {light:.0f}, poi {after:.0f}")
        setting(p, "Flash: No")
    else:
        tap_desc(p, "Fatto")
        out.append("flash: questa fotocamera ha la sua lampada")
    go(p, "Video")
    nodes = p.dump()
    for z in ("Zoom 1×", "Zoom 1,4×"):
        if not by_desc(p, z, nodes):
            raise Fail(f"davanti in Video manca «{z}»")
    bar = p.find("zoomBar", nodes)
    n = by_desc(p, "Zoom 1,4×", nodes)
    p.tap_xy(n.cx, bar.cy)
    time.sleep(2)
    pic(p, "davanti_video_1_4")
    close = asked_zoom(p)
    n = by_desc(p, "Zoom 1×")
    p.tap_xy(n.cx, bar.cy)
    time.sleep(2)
    wide = asked_zoom(p)
    if close and wide and not 1.3 < close / wide < 1.5:
        raise Fail(f"davanti da 1x a 1,4x la fotocamera passa da {wide} a {close}")
    path, v = record(p, 3)
    out.append(f"zoom {wide} e {close}; {vfmt(v)}")
    return "; ".join(out)


@test("Dietro: Notturna, Ritratto, Macro e zoom", "schermata")
def t_modes(p):
    fresh(p)
    out = []
    for name in ("Notturna", "Ritratto", "Macro"):
        mode(p, name)
        pic(p, name.lower())
        same_places(p, name, p.home)
        out.append(f"{name}: {fmt(good_photo(p, p.shoot(sec=45)[0]))}")
        p.check_live(f"{name} dopo lo scatto", 20)
    mode(p, "Foto")
    # Il Ritratto si apre a 2x da sé: tornando in Foto si deve ritrovare lo zoom di prima
    z = asked_zoom(p)
    if z and abs(z - 1) > 0.05:
        raise Fail(f"tornando in Foto dopo Ritratto e Macro lo zoom resta a {z}")
    # E strisciando sull'immagine si passa a quella accanto
    l, t, r, b = picture(p)
    p.swipe(l + (r - l) * 0.75, (t + b) // 2, l + (r - l) * 0.25, (t + b) // 2, 260)
    time.sleep(2.5)
    n = by_desc(p, "Modalità Macro")
    if not n or not n.selected:
        raise Fail("strisciando verso sinistra da Foto non si passa a Macro")
    mode(p, "Foto")
    stops = [n for n in p.dump() if n.desc.startswith("Zoom ") and n.w > 2]
    bar = p.find("zoomBar")
    asked = []
    for s in stops:
        p.tap_xy(s.cx, bar.cy)
        time.sleep(1.6)
        asked.append(f"{s.desc[5:]}={asked_zoom(p)}")
    pic(p, "zoom_ultimo_numero")
    # Trascinando la barra la pillola segue il dito e diventa una goccia
    a, b = stops[0], stops[-1]
    p.sh(f"input motionevent DOWN {b.cx} {bar.cy}; input motionevent MOVE {(a.cx + b.cx) // 2 + 8} {bar.cy}; "
         f"input motionevent MOVE {(a.cx + b.cx) // 2 - 10} {bar.cy}")
    time.sleep(0.5)
    pic(p, "zoom_col_dito")
    p.sh(f"input motionevent UP {(a.cx + b.cx) // 2 - 10} {bar.cy}")
    time.sleep(1)
    # Zoom+: un tocco va al numero dopo, trascinando si ingrandisce
    n = p.wait_id("btnOneHandZoom")
    p.tap_xy(n.cx, n.cy)
    time.sleep(1.4)
    d = p.dens
    p.sh(f"input motionevent DOWN {n.cx} {n.cy}; input motionevent MOVE {n.cx} {n.cy - int(20 * d)}; input motionevent MOVE {n.cx} {n.cy - int(60 * d)}")
    time.sleep(0.4)
    pic(p, "zoom_piu")
    p.sh(f"input motionevent UP {n.cx} {n.cy - int(60 * d)}")
    time.sleep(1)
    p.check_live("dopo lo zoom", 15, flat=True)
    return "; ".join(out) + "; zoom " + ", ".join(asked)


@test("Video tenendo premuto lo scatto: zoom in su, lucchetto a sinistra", "schermata")
def t_hold(p):
    fresh(p)
    before = p.media("video")
    n = p.wait_id("btnShutter")
    x, y, d = n.cx, n.cy, p.dens
    p.sh(f"input motionevent DOWN {x} {y}")
    if not wait_recorded(p, 0, time.time() + 25):
        p.sh(f"input motionevent UP {x} {y}")
        raise Fail("tenendo premuto il video non parte")
    pic(p, "rapido_tenuto")
    start = asked_zoom(p)
    p.sh("; ".join(f"input motionevent MOVE {x} {y - int(k * 24 * d)}" for k in range(1, 5)))
    time.sleep(0.8)
    pic(p, "rapido_zoom")
    zoomed = asked_zoom(p)
    p.sh("; ".join(f"input motionevent MOVE {x} {y - int(k * 24 * d)}" for k in (3, 2, 1, 0)))
    p.sh("; ".join(f"input motionevent MOVE {x - int(k * 13 * d)} {y}" for k in range(1, 6)) + f"; input motionevent UP {x - int(65 * d)} {y}")
    time.sleep(0.2)
    pic(p, "rapido_lucchetto")
    time.sleep(2.5)
    if not p.find("tvRecTimer"):
        raise Fail("con il lucchetto la registrazione si ferma alzando il dito")
    pic(p, "rapido_senza_mani")
    p.tap_xy(x, y)
    got = p.wait_new(before, "video", sec=30)
    if not got:
        raise Fail("il video rapido non è stato salvato")
    path, v = read_video(p, got[0])
    video_frame_ok(p, path)
    time.sleep(3)
    p.vf = None
    p.check_live("dopo il video rapido", 20)
    same_places(p, "dopo il video rapido", p.home)
    good_photo(p, p.shoot()[0])
    # E la forma semplice: si lascia il dito e il video finisce
    before = p.media("video")
    p.swipe(x, y, x + 1, y, 4500)
    if not p.wait_new(before, "video", sec=30):
        raise Fail("lasciando il dito il video non viene salvato")
    return f"zoom {start} -> {zoomed}; {vfmt(v)}"


@test("Controlli manuali, Altro, timer, volume, Indietro", "schermata")
def t_rest(p):
    fresh(p)
    p.tap("btnCameraSettings", settle=1.2)
    tap_desc(p, "Manuale", settle=1.5)
    pic(p, "manuale")
    s = p.wait_id("manualSlider")
    p.tap_xy(s.l + s.w * 3 // 4, s.cy)
    time.sleep(1)
    tap_desc(p, "ISO")
    p.tap_xy(s.l + s.w * 2 // 3, s.cy)
    time.sleep(1)
    pic(p, "manuale_iso")
    p.tap("btnStylesToggle", settle=1.2)
    if p.find("manualSlider"):
        raise Fail("i controlli manuali non si chiudono")
    pic(p, "manuale_targhetta")
    tap_desc(p, "Manuale: tocca per spegnere", settle=1.5)
    if by_desc(p, "Manuale: tocca per spegnere"):
        raise Fail("la targhetta Manuale non si spegne")
    p.tap("btnCameraSettings", settle=1.2)
    tap_desc(p, "Altro", settle=1.5)
    pic(p, "altro")
    tap_desc(p, "Livella")
    tap_desc(p, "Griglia")
    p.sh("input keyevent BACK")
    time.sleep(1.2)
    if p.find("morePage") or not p.find("settingsSheet"):
        raise Fail("Indietro da Altro non torna alle impostazioni")
    setting(p, "Timer: 3")
    p.sh("input keyevent BACK") if p.find("settingsSheet") else None
    pic(p, "griglia_timer")
    before = p.media()
    p.sh("input keyevent VOLUME_DOWN")
    time.sleep(1.1)
    pic(p, "conto_alla_rovescia")
    if not p.wait_new(before, "images", 1, 25):
        raise Fail("con il timer la foto non arriva")
    p.tap("btnStylesToggle", settle=1.2)
    p.sh("input keyevent BACK")
    time.sleep(1.2)
    if p.find("styleScroll") or not p.focused():
        raise Fail("Indietro con gli stili aperti deve chiudere solo quelli")
    p.tap("btnQuickShareToggle", settle=1.0)
    pic(p, "social")
    tap_desc(p, "Altre app", settle=3)
    if p.focused():
        raise Fail("«Altre app» non apre la condivisione di Android")
    p.sh("input keyevent BACK")
    time.sleep(1.5)
    return "tutto risponde"


@test("Telefono di lato: girano le icone, non la schermata; foto dritta", "schermata")
def t_turn(p):
    fresh(p)
    try:
        p.sh("settings put system accelerometer_rotation 1")
        run(["adb", "emu", "sensor", "set", "acceleration", "9.81:0:0"])
        time.sleep(2.5)
        pic(p, "di_lato")
        same_places(p, "di lato", p.home)
        i = good_photo(p, p.shoot()[0])
        run(["adb", "emu", "sensor", "set", "acceleration", "0:9.81:0"])
        time.sleep(2)
        k = good_photo(p, p.shoot()[0])
        if i["orient"] == k["orient"]:
            raise Fail(f"girando il telefono l'orientamento della foto non cambia: {i['orient']}")
        return f"orientamento {k['orient']} in piedi, {i['orient']} di lato"
    finally:
        run(["adb", "emu", "sensor", "set", "acceleration", "0:9.81:0"])


@test("Zoom fluido acceso: mirino, stile e video", "fluido")
def t_fluid(p):
    fresh(p)
    p.check_live("mirino fluido", 25)
    pic(p, "fluido_foto")
    stops = [n for n in p.dump() if n.desc.startswith("Zoom ") and n.w > 2]
    bar = p.find("zoomBar")
    for s in stops[-2:] + stops[1:2]:
        p.tap_xy(s.cx, bar.cy)
        time.sleep(2.2)
    p.check_live("dopo i tocchi", 20, flat=True)
    p.tap("btnSwitchCamera", settle=3)
    go(p, "Video", 4)
    for z in ("Zoom 1,4×", "Zoom 1×"):
        n = by_desc(p, z)
        p.tap_xy(n.cx, bar.cy)
        time.sleep(2.2)
    path, v = record(p, 3)
    return vfmt(v)


@test("Schermo piccolo e caratteri grandi: tutto resta dentro", "misure")
def t_small(p):
    """Un telefono da 360 x 640 dp con i caratteri di Android al massimo."""
    try:
        p.sh("wm size 720x1280; wm density 320; settings put system font_scale 1.3")
        time.sleep(3)
        p.fresh()
        time.sleep(2)
        pic(p, "piccolo_foto")
        root = p.find("rootLayout")
        nodes = p.dump()
        out = [n.id for n in nodes if n.id in FIXED and (n.l < root.l or n.r > root.r or n.b > root.b)]
        shutter, card = p.find("btnShutter", nodes), p.find("viewfinderCard", nodes)
        if out or card.b > shutter.t + 4:
            raise Fail(f"fuori posto: {out}, mirino fino a {card.b}, scatto da {shutter.t}")
        p.tap("btnCameraSettings", settle=1.5)
        pic(p, "piccolo_impostazioni")
        tap_desc(p, "Altro", settle=1.5)
        pic(p, "piccolo_altro")
        p.sh("input keyevent BACK; input keyevent BACK")
        time.sleep(1)
        go(p, "Video")
        pic(p, "piccolo_video")
        return "a posto"
    finally:
        p.sh("wm size reset; wm density reset; settings put system font_scale 1.0")
        time.sleep(3)


@test("Aperta dalla schermata di blocco: si scatta, ma per guardare le foto si sblocca", "blocco")
def t_lock(p):
    fresh(p)
    p.shoot()
    p.stop()

    def policy():
        return p.sh("dumpsys window policy | grep -E 'showing=|occluded=|secure='").replace("\n", " ")

    def on_top():
        return p.sh("dumpsys window | grep mCurrentFocus").strip()

    try:
        p.sh("locksettings set-pin 1234")
        p.sh("input keyevent SLEEP")
        time.sleep(3)
        p.sh("input keyevent WAKEUP")
        time.sleep(2)
        if "showing=true" not in policy():
            raise Skip("il telefono emulato non si blocca: " + policy()[:120])
        p.sh(f"am start -W -a android.media.action.STILL_IMAGE_CAMERA_SECURE -p {p.pkg}")
        time.sleep(12)
        img = pic(p, "blocco_aperta")
        g = p.wait_id("btnGallery", 15)
        spot = np.asarray(img.crop((g.l + 12, g.t + 12, g.r - 12, g.b - 12)).convert("L"), dtype=np.float32)
        if spot.std() > 6:
            raise Fail("a telefono bloccato si vede l'ultima foto")
        i = good_photo(p, p.shoot()[0])
        time.sleep(2)
        p.tap("btnGallery", settle=3)
        pic(p, "blocco_galleria")
        if p.pkg in on_top():
            raise Fail("toccando la galleria a telefono bloccato non viene chiesto lo sblocco: " + on_top())
        if "showing=true" not in policy():
            raise Fail("toccando la galleria il telefono si è sbloccato da solo")
        p.sh("input keyevent BACK")
        time.sleep(1.5)
        p.sh("input keyevent SLEEP")
        time.sleep(3)
        p.sh("input keyevent WAKEUP")
        time.sleep(2)
        pic(p, "blocco_dopo")
        if p.pkg in on_top():
            raise Fail("spento e riacceso lo schermo, l'app resta aperta sopra il blocco")
        return fmt(i)
    finally:
        p.sh("locksettings clear --old 1234; input keyevent WAKEUP; wm dismiss-keyguard")
        time.sleep(2)


@test("Icona: finite le feste passa da sola a quella definitiva", "icona")
def t_icon(p):
    fresh(p)
    time.sleep(5)

    def doors():
        """Gli ingressi aperti, cioè le icone che si vedono tra le app."""
        got = p.sh(f"cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER {p.pkg}")
        return sorted(l.strip().split(".")[-1] for l in got.splitlines() if "/" in l)

    if doors() != ["IconaFeste"]:
        raise Fail(f"durante le feste le icone sono {doors()}")
    if "107" not in p.sh(f"dumpsys jobscheduler | grep -A3 '{p.pkg}/com.nico.pixelprocam.SeasonIconJob'") and \
            "SeasonIconJob" not in p.sh("dumpsys jobscheduler | grep SeasonIconJob"):
        raise Fail("il cambio d'icona non è prenotato")
    day = p.sh("date +%m%d%H%M%Y.%S").strip()
    try:
        p.sh("settings put global auto_time 0; su 0 date 010703302027.00")
        if p.sh("date +%Y%m%d").strip() < "20270107":
            raise Skip("il telefono emulato non lascia cambiare la data")
        p.stop()
        p.sh(f"cmd jobscheduler run -f {p.pkg} 107")
        time.sleep(4)
        if doors() != ["IconaNormale"]:
            raise Fail(f"finite le feste le icone sono {doors()}")
        p.sh(f"monkey -p {p.pkg} -c android.intent.category.LAUNCHER 1")
        time.sleep(6)
        p.wait_id("btnShutter", 15)
        pic(p, "icona_dopo_le_feste")
        p.sh("input keyevent HOME")
        time.sleep(2)
        pic(p, "icona_schermata_home")
        return "dal cappello a quella definitiva, l'app si apre"
    finally:
        p.sh(f"su 0 date {day}; settings put global auto_time 1")


@test("Tocchi casuali", "monkey")
def t_monkey(p):
    return c.t_monkey(p)


def main():
    p_init = c.Phone.__init__

    def init(self, pkg, out):
        p_init(self, pkg, out)
        self.dens = int(re.search(r"(\d+)\s*$", self.sh("wm density").strip()).group(1)) / 160
        self.home, self.box43, self.started = {}, None, ""
    c.Phone.__init__ = init
    p_start = c.Phone.start

    def start(self, wait=4.0, extra=""):
        self.started = p_start(self, wait, extra)
        return self.started
    c.Phone.start = start
    return c.main()


if __name__ == "__main__":
    sys.exit(main())
