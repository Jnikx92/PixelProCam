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

FIXED = ["btnGallery", "btnQuickShareToggle", "btnShutter", "btnOneHandZoom", "btnSwitchCamera", "btnStylesToggle", "btnCameraSettings", "settingsHandle"]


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
    """Si tocca solo quando sta fermo: sul telefono emulato un pannello ci mette due secondi ad aprirsi, e il tocco finirebbe su un'altra voce."""
    end = time.time() + sec
    last = None
    while True:
        n = by_desc(p, text)
        if n and last and abs(n.cx - last[0]) + abs(n.cy - last[1]) <= 2:
            p.tap_xy(n.cx, n.cy)
            time.sleep(settle)
            return n
        if n:
            last = (n.cx, n.cy)
            end = max(end, time.time() + 4)
            time.sleep(0.2)
            continue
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
    # Con qualcosa che si muove sempre, come le freccette degli stili, sul telefono emulato la lettura della schermata ogni tanto va a vuoto
    for _ in range(5):
        if n:
            return n.l, n.t, n.r, n.b
        time.sleep(1.5)
        n = p.find("viewfinderCard")
    raise Fail("mirino non presente")


def same_places(p, where, first):
    now = places(p)
    moved = [k for k in now if k in first and max(abs(now[k][0] - first[k][0]), abs(now[k][1] - first[k][1])) > 3]
    if moved:
        raise Fail(f"{where}: si sono spostati {', '.join(moved)}")


def fresh(p, clear=False):
    p.fresh(clear)
    p.vf = None
    p.check_live("avvio", 25)


CLOSE = "Chiudi le impostazioni"


def panel(p, nodes=None):
    """Il vetro delle impostazioni, con le righe o con la pagina Altro."""
    nodes = nodes if nodes is not None else p.dump()
    return p.find("settingsList", nodes) or p.find("morePage", nodes)


def fits(p, where, nodes=None, sec=45):
    """
    Il vetro delle impostazioni combacia con l'immagine: stessi lati e stesso fondo. Con Altro le voci cominciano in cima
    all'immagine, o sotto il foro della fotocamera se l'immagine arriva fin lassù, e finiscono vicino al fondo. Il telefono
    emulato disegna pochi fotogrammi al secondo e il vetro ci mette di più ad arrivare: si aspetta che si fermi.
    """
    end = time.time() + sec
    while True:
        nodes = nodes or p.dump()
        try:
            glass, box = panel(p, nodes), picture(p, nodes)
        except Fail:
            if time.time() > end:
                raise
            nodes = None
            time.sleep(0.6)
            continue
        if glass:
            far = bool(p.find("morePage", nodes))
            low = glass.t > box[1] + int(92 * p.dens) if far else False
            if max(abs(glass.l - box[0]), abs(glass.r - box[2]), abs(glass.b - box[3])) <= 6 and glass.t >= box[1] - 6 and not low:
                if far:
                    last = next((n for n in nodes if n.text.startswith("GcamPro ")), None)
                    if not last or box[3] - last.b > int(60 * p.dens):
                        raise Fail(f"{where}: in fondo ad Altro avanza posto, l'ultima riga finisce a {last and last.b} su {box[3]}")
                return glass
        if time.time() > end:
            raise Fail(f"{where}: il vetro non combacia con l'immagine: {(glass.l, glass.t, glass.r, glass.b)} invece di {box}" if glass else f"{where}: le impostazioni non sono aperte")
        nodes = None
        time.sleep(0.6)


def until(fn, sec=26):
    """Riprova [fn] finché va: il telefono emulato è lento, e un'animazione a metà non è un difetto."""
    end = time.time() + sec
    while True:
        try:
            return fn()
        except Fail:
            if time.time() > end:
                raise
            time.sleep(0.8)


def comes(p, rid, what, sec=22):
    """Aspetta che [rid] compaia e ritorna ciò che c'è sullo schermo in quel momento."""
    end = time.time() + sec
    while True:
        nodes = p.dump()
        if p.find(rid, nodes):
            return nodes
        if time.time() > end:
            raise Fail(what)
        time.sleep(0.7)


def names_ok(p, where, nodes=None):
    """I nomi degli stili: quello scelto in mezzo. In 16:9 e nei video la riga sta dentro il vetro e non ne tocca il bordo."""
    nodes = nodes or p.dump()
    d, box, bar = p.dens, picture(p, nodes), p.find("zoomBar", nodes)
    mine = next((n for n in nodes if n.desc.startswith("Stile ") and n.selected), None)
    if not mine or not bar:
        raise Fail(f"{where}: manca {'il nome dello stile scelto' if not mine else 'la barra dello zoom'}")
    if abs(mine.cx - (box[0] + box[2]) // 2) > int(6 * d):
        raise Fail(f"{where}: il nome scelto non è in mezzo: {mine.cx} invece di {(box[0] + box[2]) // 2}")
    if mine.t > box[3]:
        return "sotto l'immagine"
    above, below = mine.t - (bar.t + int(60 * d)), box[3] - int(12 * d) - mine.b
    if min(above, below) < int(8 * d) or abs(above - below) > int(4 * d):
        raise Fail(f"{where}: i nomi non sono centrati nel vetro: sopra {above}, sotto {below} pixel")
    return f"dentro il vetro, {above} sopra e {below} sotto"


def gone(p, rid, what, sec=30):
    """Aspetta che [rid] sparisca."""
    end = time.time() + sec
    while p.find(rid):
        if time.time() > end:
            raise Fail(what)
        time.sleep(0.6)


def open_panel(p, settle=1.2):
    """Apre le impostazioni dalla rotella e controlla dove si mette il vetro: dentro la cornice dell'immagine."""
    if not panel(p):
        p.tap("btnCameraSettings", settle=settle)
    nodes = p.dump()
    if not panel(p, nodes):
        raise Fail("toccando la rotella le impostazioni non si aprono")
    if not by_desc(p, CLOSE, nodes):
        raise Fail("con le impostazioni aperte la rotella non dice che le chiude")
    return fits(p, "impostazioni", nodes)


def close_panel(p, settle=1.2):
    if panel(p):
        tap_desc(p, CLOSE, settle=settle)
    for rid in ("settingsList", "morePage"):
        gone(p, rid, "la rotella non chiude le impostazioni")


def setting(p, text, done=True):
    if not panel(p):
        p.tap("btnCameraSettings", settle=1.0)
    tap_desc(p, text)
    if done:
        close_panel(p, 1.4)
        p.vf = None


def no_socials(p, sec=14):
    """I social arrivano con la foto e dopo sei secondi se ne vanno: prima di toccare ciò che coprono si aspetta."""
    end = time.time() + sec
    while p.find("quickShareDock") and time.time() < end:
        time.sleep(0.8)


def mode(p, name, sec=20):
    """Sceglie una modalità dal suo nome e controlla che sia davvero quella accesa."""
    end = time.time() + sec
    while True:
        tap_desc(p, f"Modalità {name}", sec=25, settle=2.2)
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


# Gli stili nell'ordine della riga
SHOWN = ["Originale", "Naturale", "Ombre", "Vaniglia", "Editorial", "Velvet", "Classic", "Digi", "Black Tie", "Minimal"]


def style(p, name):
    """Sceglie uno stile toccandone il nome; se non è in vista fa scorrere la riga."""
    before, calm = None, False
    for _ in range(18):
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
        # Chi non è in vista non si legge: da che parte stia lo dicono i nomi che si vedono
        seen = [SHOWN.index(m.desc[6:]) for m in nodes if m.desc.startswith("Stile ") and m.desc[6:] in SHOWN]
        to_right = n.cx >= wide.r - 20 if n else not seen or not name in SHOWN or max(seen) < SHOWN.index(name)
        # Superato il nome, la riga si sposta piano e di poco: su un telefono emulato lento la spinta la porta in fondo
        calm = calm or (before is not None and to_right != before)
        before = to_right
        reach = (row.r - row.l - 120) // (3 if calm else 1)
        mid = (row.l + row.r) // 2
        a, b = (mid + reach // 2, mid - reach // 2) if to_right else (mid - reach // 2, mid + reach // 2)
        p.swipe(a, row.cy, b, row.cy, 1400 if calm else 350)
        time.sleep(0.9)
    raise Fail(f"stile {name} non trovato")


def applied(p, name):
    """Uno stile applicato: la riga dice quale, e c'è come cambiarlo e toglierlo. Le modalità non si vedono."""
    def look():
        nodes = p.dump()
        for want in (f"{name}, stile applicato", "Cambia lo stile", "Togli lo stile"):
            if not by_desc(p, want, nodes):
                raise Fail(f"con {name} applicato manca '{want}'")
        if p.find("styleTitles", nodes):
            raise Fail(f"con {name} applicato c'è ancora il nome sull'immagine")
    until(look)


def plain(p, where):
    """Nessuno stile: né carosello né riga dello stile applicato, e il tasto degli stili lo dice."""
    def look():
        nodes = p.dump()
        if by_desc(p, "Togli lo stile", nodes) or p.find("styleTitles", nodes):
            raise Fail(f"{where}: lo stile c'è ancora")
        key = p.find("btnStylesToggle", nodes)
        if not key or key.desc != "Stili":
            raise Fail(f"{where}: il tasto degli stili dice '{key.desc if key else 'niente'}'")
    until(look)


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

@test("Giro unico: impostazioni nella cornice, freccetta, stili, Zoom+, scatto premuto, davanti, video", "giro")
def t_tour(p):
    """
    Un'apertura sola e tutto ciò che è cambiato con la 6.19, fotografato, in circa due minuti. Un passo che non va non ferma
    gli altri: si legge tutto alla fine.
    """
    bad, said = [], []

    def step(what, fn):
        try:
            r = fn()
            said.append(what + (f" ({r})" if r else ""))
        except Fail as e:
            bad.append(f"{what}: {e}")
        except Exception as e:
            bad.append(f"{what}: {type(e).__name__} {e}")
        if bad and bad[-1].startswith(what):
            print("   non va ->", bad[-1], flush=True)
            try:
                pic(p, "giro_KO_" + re.sub(r"\W+", "_", what)[:30])
            except Exception:
                pass

    def tap(n, settle=1.3):
        p.tap_xy(n.cx, n.cy)
        time.sleep(settle)

    def node(desc, nodes):
        n = by_desc(p, desc, nodes)
        if not n:
            raise Fail(f"manca «{desc}»")
        return n

    def shut(what):
        if panel(p):
            tap(gear, 1.2)
            for rid in ("settingsList", "morePage"):
                gone(p, rid, f"{what}: le impostazioni non si chiudono")

    fresh(p)
    d = p.dens
    nodes = p.dump()
    root, hand, low, gear, plus, shot = (p.find(k, nodes) for k in ("rootLayout", "settingsHandle", "primaryModeSwitch", "btnCameraSettings", "btnOneHandZoom", "btnShutter"))
    pic(p, "giro_inizio")
    missing = [k for k, n in (("freccetta", hand), ("Foto e Video", low), ("rotella", gear), ("Zoom+", plus), ("scatto", shot)) if not n]
    if missing:
        raise Fail("all'apertura mancano: " + ", ".join(missing))
    if hand.t < low.b - 2 or hand.b > root.b - int(24 * d):
        bad.append(f"la freccetta non sta tra Foto e Video (fino a {low.b}) e la barra dei gesti: {(hand.t, hand.b)}, schermo {root.b}")

    def glass(where, far=True):
        """Dalla rotella: le righe, poi Altro. Il vetro deve combaciare con l'immagine tutte e due le volte."""
        tap(gear)
        fits(p, where)
        pic(p, f"giro_{where}_impostazioni")
        if far:
            tap(node("Altro", p.dump()), 1.5)
            fits(p, where + ", Altro")
            pic(p, f"giro_{where}_altro")

    step("4:3", lambda: glass("4_3"))

    def by_handle():
        if not panel(p):
            raise Fail("le impostazioni non erano aperte")
        tap(hand)
        for rid in ("settingsList", "morePage"):
            gone(p, rid, "toccandola le impostazioni non si chiudono")
        x, y = hand.cx, hand.cy
        p.sh(f"input motionevent DOWN {x} {y}; " + "; ".join(f"input motionevent MOVE {x} {y - int(k * 24 * d)}" for k in range(1, 6)))
        time.sleep(0.4)
        pic(p, "giro_freccetta_tirata")
        p.sh(f"input motionevent MOVE {x} {y - int(200 * d)}; input motionevent UP {x} {y - int(200 * d)}")
        time.sleep(1.3)
        fits(p, "tirata su")
    step("freccetta", by_handle)

    def wide():
        now = p.dump()
        if not panel(p, now):
            tap(gear)
            now = p.dump()
        before = picture(p, now)
        tap(node("Proporzioni: 16:9", now), 2.6)
        fits(p, "16:9")
        now = p.dump()
        pic(p, "giro_16_9_impostazioni")
        if picture(p, now)[1] > before[1] - 40:
            raise Fail(f"l'immagine non sale: da {before} a {picture(p, now)}")
        tap(node("Altro", now), 1.5)
        fits(p, "16:9, Altro")
        pic(p, "giro_16_9_altro")
    step("16:9", wide)
    step("X", lambda: shut("16:9"))

    def zoom_plus():
        before = asked_zoom(p)
        p.sh(f"input motionevent DOWN {plus.cx} {plus.cy}; " + "; ".join(f"input motionevent MOVE {plus.cx - int(k * 16 * d)} {plus.cy}" for k in range(1, 5)) +
             f"; input motionevent UP {plus.cx - int(64 * d)} {plus.cy}")
        time.sleep(1.2)
        side = asked_zoom(p)
        p.sh(f"input motionevent DOWN {plus.cx} {plus.cy}; " + "; ".join(f"input motionevent MOVE {plus.cx} {plus.cy - int(k * 15 * d)}" for k in range(1, 6)))
        time.sleep(0.3)
        pic(p, "giro_zoom_piu")
        p.sh(f"input motionevent UP {plus.cx} {plus.cy - int(75 * d)}")
        time.sleep(1.0)
        up = asked_zoom(p)
        if before and side and abs(before - side) > 0.02:
            raise Fail(f"di lato cambia lo zoom: da {before} a {side}")
        if before and up and up < before * 1.1:
            raise Fail(f"in su non ingrandisce: da {before} a {up}")
        return f"{before}, di lato {side}, in su {up}"
    step("Zoom+", zoom_plus)

    def held():
        videos, photos = p.media("video"), p.media()
        p.sh(f"input motionevent DOWN {shot.cx} {shot.cy}")
        time.sleep(1.6)
        pic(p, "giro_scatto_tenuto")
        early = set(p.media()) - set(photos)
        p.sh(f"input motionevent UP {shot.cx} {shot.cy}")
        got = p.wait_new(photos, "images", 1, 20)
        if early or not got or set(p.media("video")) - set(videos):
            raise Fail(f"foto prima di alzare il dito {len(early)}, dopo {len(got)}, video {len(set(p.media('video')) - set(videos))}")
    step("scatto tenuto premuto", held)

    def badges():
        """In 16:9 le targhette stanno sull'immagine: aprendo gli stili se ne vanno, chiudendoli tornano; toccandole si spengono."""
        name = "Timer 3 s: tocca per spegnere"

        def shown(want, when):
            def look():
                if bool(by_desc(p, name)) != want:
                    raise Fail(f"{when} la targhetta del timer {'manca' if want else 'si vede ancora'}")
            until(look)
        if not panel(p):
            tap(gear)
        fits(p, "targhette")
        tap(node("Timer: 3", p.dump()))
        shut("targhette")
        shown(True, "chiuse le impostazioni")
        pic(p, "giro_targhetta")
        p.tap("btnStylesToggle", settle=3.0)
        shown(False, "con gli stili aperti")
        pic(p, "giro_targhetta_stili")
        p.tap("btnStylesToggle", settle=1.5)
        gone(p, "styleTitles", "targhette: gli stili non si chiudono")
        shown(True, "chiusi gli stili")
        tap(by_desc(p, name))
        shown(False, "dopo averla toccata")
    step("targhette", badges)

    def styles():
        p.tap("btnStylesToggle", settle=4.0)
        now = p.dump()
        pic(p, "giro_stili")
        l, t, r, b = picture(p, now)
        if not p.find("styleTitles", now):
            raise Fail("lo stile si è applicato da solo")
        until(lambda: names_ok(p, "stili"))
        pic(p, "giro_stili_fermi")
        p.tap_xy(r - int(42 * d), (t + b) // 2)
        time.sleep(2.4)
        now = p.dump()
        pic(p, "giro_stili_freccetta")
        chosen = [n.desc for n in now if n.desc.startswith("Stile ") and n.selected]
        if chosen != ["Stile Naturale"] or not p.find("styleTitles", now):
            raise Fail(f"toccando la freccetta a destra è scelto {chosen}")
        where = until(lambda: names_ok(p, "stili, dopo la freccetta"))
        p.tap_xy((l + r) // 2, (t + b) // 2)
        time.sleep(0.3)
        pic(p, "giro_stili_onda")
        gone(p, "styleTitles", "toccando il vetro lo stile non prende tutta l'immagine", 75)
        time.sleep(1.0)
        pic(p, "giro_stili_applicato")
        applied(p, "Naturale")
        tap(by_desc(p, "Togli lo stile"))
        time.sleep(1.5)
        plain(p, "dopo Togli")
        pic(p, "giro_stili_tolto")
        return where
    step("stili", styles)

    def names(where):
        p.tap("btnStylesToggle", settle=4.0)
        pic(p, f"giro_{where}_stili")
        said = until(lambda: names_ok(p, where))
        pic(p, f"giro_{where}_stili_fermi")
        p.tap("btnStylesToggle", settle=1.0)
        gone(p, "styleTitles", f"{where}: gli stili non si chiudono")
        return said

    def front():
        p.tap("btnSwitchCamera", settle=3.0)
        pic(p, "giro_davanti")
        glass("davanti")
        shut("davanti")
        return names("davanti")
    step("davanti", front)

    def video():
        tap_desc(p, "Video", settle=3.0)
        pic(p, "giro_video")
        glass("video")
        shut("video")
        return names("video")
    step("video", video)

    p.vf = None
    step("mirino alla fine", lambda: p.check_live("alla fine", 12))
    if bad:
        raise Fail(" | ".join(bad))
    return "; ".join(said)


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
    # Restano sei secondi, e leggere la schermata può prenderne di più: si guarda la fotografia, dove c'è il verde di WhatsApp
    end = time.time() + 22
    while True:
        img = np.asarray(pic(p, "dopo_lo_scatto_social").convert("RGB"), dtype=np.int16)
        row = img[p.box43[3] + 10:p.box43[3] + int(90 * p.dens)]
        green = (np.abs(row - np.array([37, 211, 102])).max(axis=2) < 26).sum()
        if green > 300:
            break
        if time.time() > end:
            raise Fail("dopo lo scatto i social non compaiono")
        time.sleep(0.5)
    time.sleep(7.5)
    if p.find("quickShareDock"):
        raise Fail("i social non se ne vanno da soli")
    # Cancellando i dati dell'app Android le toglie le foto fatte fin lì, e sul telefono emulato lo fa anche dieci secondi dopo
    # (una volta quaranta): se il tondo è vuoto si riprova con una foto fatta dopo
    for again in (False, True):
        p.shoot()
        fresh(p)
        time.sleep(3)
        g = p.wait_id("btnGallery")
        img = np.asarray(p.screen().crop((g.l + 12, g.t + 12, g.r - 12, g.b - 12)).convert("L"), dtype=np.float32)
        if img.std() >= 4 or img.mean() >= 70:
            break
        if again:
            raise Fail("alla riapertura il tondo della galleria è vuoto")
    return f"schermata pronta in {began.group(1) if began else '?'} ms; {fmt(i)}"


@test("Impostazioni e 16:9: l'immagine cresce verso l'alto, i tasti stanno fermi", "schermata")
def t_format(p):
    fresh(p)
    # Il formato si ricorda da una prova all'altra: le misure di partenza sono quelle del 4:3
    setting(p, "Proporzioni: 4:3")
    time.sleep(1.5)
    # Da sola, senza la prova dell'apertura, le misure di partenza si prendono qui
    p.home = p.home or places(p)
    p.box43 = p.box43 or picture(p)
    open_panel(p, 1.4)
    pic(p, "impostazioni_foto")
    if max(abs(a - b) for a, b in zip(picture(p), p.box43)) > 3:
        raise Fail("aprendo le impostazioni l'immagine si sposta")
    tap_desc(p, "Proporzioni: 16:9", settle=2.5)
    pic(p, "impostazioni_16_9")
    fits(p, "passando a 16:9 a impostazioni aperte")
    tap_desc(p, "Altro", settle=1.6)
    pic(p, "impostazioni_16_9_altro")
    fits(p, "Altro in 16:9")
    close_panel(p, 1.6)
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
    setting(p, "Proporzioni: 4:3")
    time.sleep(1.5)
    back = picture(p)
    if max(abs(a - b) for a, b in zip(back, p.box43)) > 3:
        raise Fail(f"tornando in 4:3 il mirino non è al suo posto: {back} invece di {p.box43}")
    return f"su {up}, giù {down} pixel; {fmt(i)}"


@test("Impostazioni: vetro dentro l'immagine, freccetta sotto Foto e Video, si chiudono solo a mano", "schermata")
def t_sheet(p):
    fresh(p)
    # La prova di prima può essersi fermata in 16:9: lì dal basso dell'immagine c'è la barra dello zoom
    setting(p, "Proporzioni: 4:3")
    time.sleep(1.5)
    p.home = p.home or places(p)
    l, t, r, b = picture(p)
    x, d = (l + r) // 2, p.dens
    nodes = p.dump()
    hand, low, root = p.find("settingsHandle", nodes), p.find("primaryModeSwitch", nodes), p.find("rootLayout", nodes)
    if not hand or hand.t < low.b - 2 or hand.b > root.b - int(24 * d):
        raise Fail(f"la freccetta non sta tra Foto/Video (fino a {low.b}) e la barra dei gesti: {hand and (hand.t, hand.b)}, schermo {root.b}")
    pic(p, "freccetta")
    open_panel(p)
    same_places(p, "impostazioni aperte", p.home)
    if max(abs(m - n) for m, n in zip(picture(p), (l, t, r, b))) > 3:
        raise Fail("aprendo le impostazioni l'immagine si sposta")
    # Nessuno le chiude da solo
    time.sleep(9)
    if not panel(p):
        raise Fail("le impostazioni si sono chiuse da sole")
    # Tirato giù col dito, a metà strada e poi lasciato
    glass = panel(p)
    p.sh(f"input motionevent DOWN {l + int(60 * d)} {glass.t + int(40 * d)}; input motionevent MOVE {l + int(60 * d)} {glass.t + int(60 * d)}; "
         f"input motionevent MOVE {l + int(60 * d)} {glass.t + int(110 * d)}")
    time.sleep(0.5)
    pic(p, "impostazioni_tirate_giu")
    p.sh(f"input motionevent MOVE {l + int(60 * d)} {glass.t + int(190 * d)}; input motionevent UP {l + int(60 * d)} {glass.t + int(190 * d)}")
    time.sleep(1.4)
    if panel(p):
        raise Fail("tirate giù col dito le impostazioni non si chiudono")
    # Si tirano su dalla freccetta, da Foto e Video, dalle modalità e dall'immagine: il vetro sale quanto il dito
    row = p.find("modeGroup")
    for name, sx, sy in (("freccetta", hand.cx, hand.cy), ("foto_video", low.cx - int(30 * d), low.cy), ("modalita", row.cx - int(20 * d), row.cy), ("immagine", x, b - int(120 * d))):
        p.sh(f"input motionevent DOWN {sx} {sy}; " + "; ".join(f"input motionevent MOVE {sx} {sy - int(k * 24 * d)}" for k in range(1, 6)))
        time.sleep(0.5)
        pic(p, "tirate_su_" + name)
        p.sh(f"input motionevent MOVE {sx} {sy - int(210 * d)}; input motionevent UP {sx} {sy - int(210 * d)}")
        time.sleep(1.4)
        fits(p, "tirate su da " + name)
        if not by_desc(p, "Modalità Foto").selected or not p.find("btnShutter"):
            raise Fail(f"tirando su da {name} è cambiata anche la modalità")
        # Un tocco sulla freccetta le chiude, e il successivo le riapre
        p.tap_xy(hand.cx, hand.cy)
        time.sleep(1.3)
        gone(p, "settingsList", "toccando la freccetta le impostazioni non si chiudono")
    p.tap_xy(hand.cx, hand.cy)
    time.sleep(1.3)
    # La pagina Altro prende tutta l'immagine, precisa; Indietro torna alle righe
    tap_desc(p, "Altro", settle=1.5)
    pic(p, "impostazioni_altro")
    fits(p, "Altro in 4:3")
    p.sh("input keyevent BACK")
    time.sleep(1.2)
    if p.find("morePage") or not p.find("settingsList"):
        raise Fail("Indietro da Altro non torna alle righe")
    # Lo scatto le toglie e fa la foto
    i = good_photo(p, p.shoot()[0])
    time.sleep(1)
    if panel(p):
        raise Fail("scattando le impostazioni restano aperte")
    # Un tocco sull'immagine mette a fuoco e le toglie
    open_panel(p)
    p.tap_xy(x, t + int(60 * d))
    time.sleep(1.3)
    pic(p, "impostazioni_tolte_dal_fuoco")
    if panel(p):
        raise Fail("toccando l'immagine le impostazioni restano aperte")
    same_places(p, "impostazioni chiuse", p.home)
    p.check_live("dopo le impostazioni", 20)
    return f"dito giù, su da quattro posti, freccetta, Altro, scatto, fuoco; {fmt(i)}"


@test("Stili: vetri che scorrono, freccette ai bordi, si applicano solo toccandoli, stile nella foto", "schermata")
def t_styles(p):
    fresh(p)
    p.tap("btnStylesToggle", settle=0.7)
    pic(p, "stili_aperti")
    time.sleep(5)
    pic(p, "stili_fermi_nel_carosello")
    if not p.find("styleTitles"):
        raise Fail("lo stile si è applicato da solo")
    l, t, r, b = picture(p)
    y, d = (t + b) // 2, p.dens

    def chosen():
        return next((n.desc[6:] for n in p.dump() if n.desc.startswith("Stile ") and n.selected), None)

    # Le freccette ai bordi del vetro: passano allo stile accanto, senza applicarlo
    p.tap_xy(r - int(44 * d), y)
    time.sleep(1.4)
    if chosen() != "Naturale" or not p.find("styleTitles"):
        raise Fail(f"toccando la freccetta a destra ci si aspetta Naturale nel carosello, è scelto {chosen()}")
    pic(p, "stili_freccette")
    p.tap_xy(l + int(44 * d), y)
    time.sleep(1.4)
    if chosen() != "Originale":
        raise Fail(f"toccando la freccetta a sinistra non si torna a Originale: {chosen()}")
    style(p, "Vaniglia")
    time.sleep(1.5)
    if not p.find("styleTitles"):
        raise Fail("toccando un nome lo stile si applica da solo")
    # Si applica toccando il vetro
    p.tap_xy((l + r) // 2, y)
    time.sleep(1.8)
    pic(p, "stile_vaniglia")
    # Un telefono emulato lento disegna anche una sola immagine al secondo: l'onda dura di più
    gone(p, "styleTitles", "toccando il vetro lo stile non prende tutta l'immagine", 75)
    applied(p, "Vaniglia")
    # Cambia, il tasto degli stili e Indietro riportano al carosello, con quello stile davanti
    for how, go_back in (("Cambia", lambda: p.tap_xy(*(lambda n: (n.cx, n.cy))(by_desc(p, "Cambia lo stile")))),
                         ("il tasto degli stili", lambda: p.tap("btnStylesToggle", settle=0.2)),
                         ("Indietro", lambda: p.sh("input keyevent KEYCODE_BACK"))):
        go_back()
        time.sleep(2.0)
        if not p.find("styleTitles") or chosen() != "Vaniglia":
            raise Fail(f"con {how} non si torna al carosello su Vaniglia: {chosen()}")
        if how == "Cambia":
            pic(p, "stile_cambia")
        p.tap_xy((l + r) // 2, y)
        time.sleep(1.8)
        applied(p, "Vaniglia")
    # Di lato col dito: si torna al carosello e si continua a scorrere
    # Quando il telefono emulato disegna due immagini al secondo, un gesto lento gli sembra un dito fermo e uno svelto un tocco: si riprova
    for ms in (700, 1200, 260, 900, 1800):
        p.swipe((l + r) // 2 + int(80 * d), y, (l + r) // 2 - int(90 * d), y, ms)
        time.sleep(2.5)
        if p.find("styleTitles"):
            break
        time.sleep(2)
    else:
        raise Fail("riprendendo a scorrere il carosello non torna")
    pic(p, "vetro_a_meta")
    pic(p, "stile_dopo_il_dito")
    now = [n.desc for n in p.dump() if n.desc.startswith("Stile ") and n.selected]
    if now and now != ["Stile Editorial"]:
        raise Fail(f"scorrendo il vetro da Vaniglia ci si aspetta Editorial, è scelto {now}")
    style(p, "Black Tie")
    p.tap_xy((l + r) // 2, y)
    time.sleep(1.8)
    pic(p, "stile_black_tie")
    # A tutta immagine il tocco mette a fuoco, e accanto al cerchio non c'è niente da regolare
    time.sleep(1.5)
    p.tap_xy(l + (r - l) // 3, y)
    time.sleep(0.4)
    pic(p, "fuoco_senza_cursore")
    time.sleep(3)
    applied(p, "Black Tie")
    img = pic(p, "stile_black_tie_applicato")
    seen = colours(img.crop((l + 40, t + 40, r - 40, b - int(90 * d))))
    row = p.shoot()[0]
    i = good_photo(p, row)
    time.sleep(3)
    path = p.fetch(row)
    grey = colours(Image.open(path).resize((400, 300)))
    if seen > 8 or grey > 4:
        raise Fail(f"Black Tie non è in bianco e nero: mirino {seen:.1f}, foto {grey:.1f}")
    if not by_desc(p, "Black Tie, stile applicato"):
        raise Fail("scattando lo stile si toglie")
    return f"mirino {seen:.1f}, foto {grey:.1f} (0 = grigio); {fmt(i)}"


@test("Stili: via chiudendo senza toccare, cambiando modalità, con Togli e dopo mezzo minuto", "schermata")
def t_styles_leave(p):
    p.patient_styles = False
    fresh(p)
    l, t, r, b = picture(p)
    mid = ((l + r) // 2, (t + b) // 2)

    def live():
        """Quanto colore c'è al centro dell'immagine, lontano da tasti e scritte."""
        img = p.screen()
        return colours(img.crop((l + 40, t + int(110 * p.dens), r - 40, b - int(110 * p.dens))))

    def put(name):
        p.tap("btnStylesToggle", settle=2.0)
        style(p, name)
        time.sleep(1.0)
        p.tap_xy(*mid)
        time.sleep(1.8)
        applied(p, name)

    plain(p, "all'apertura")
    first = live()
    # Chiudendo senza toccare il vetro si torna ai colori veri
    p.tap("btnStylesToggle", settle=2.0)
    style(p, "Black Tie")
    time.sleep(1.0)
    p.tap("btnStylesToggle", settle=0.15)
    pic(p, "stili_mentre_si_chiude")
    time.sleep(1.5)
    plain(p, "chiudendo senza toccare")
    back = live()
    if first > 12 and back < first * 0.6:
        raise Fail(f"chiudendo senza toccare i colori non tornano: prima {first:.0f}, dopo {back:.0f}")
    put("Black Tie")
    n = by_desc(p, "Togli lo stile")
    p.tap_xy(n.cx, n.cy)
    time.sleep(1.5)
    plain(p, "con Togli")
    put("Vaniglia")
    go(p, "Video")
    time.sleep(1.5)
    plain(p, "passando ai video")
    put("Vaniglia")
    pic(p, "stile_applicato_video")
    go(p, "Foto")
    time.sleep(1.5)
    plain(p, "tornando alle foto")
    # Girando la fotocamera la modalità è la stessa: lo stile resta
    put("Vaniglia")
    p.tap("btnSwitchCamera", settle=3.0)
    applied(p, "Vaniglia")
    p.tap("btnSwitchCamera", settle=3.0)
    applied(p, "Vaniglia")
    # Le impostazioni e i controlli aperti sopra non lo tolgono
    open_panel(p, 2)
    close_panel(p)
    applied(p, "Vaniglia")
    started = time.time()
    time.sleep(10)
    applied(p, "Vaniglia")
    while time.time() - started < 50 and by_desc(p, "Togli lo stile"):
        time.sleep(1)
    waited = time.time() - started
    time.sleep(1.5)
    plain(p, "dopo mezzo minuto")
    # Il conto parte dall'ultimo tocco, e su un telefono emulato lento da lì a qui sono già passati parecchi secondi
    if waited < 12:
        raise Fail(f"lo stile si è tolto dopo {waited:.0f} s, troppo presto")
    return f"colori prima {first:.0f}, dopo {back:.0f}; da solo dopo circa {waited:.0f} s"


@test("Nomi degli stili: la riga scorre col dito, in 4:3, in 16:9 e nei video", "schermata")
def t_names(p):
    """Un movimento per volta, con calma: così conta ciò che fa l'app e non quanto è lento il telefono emulato."""
    fresh(p)
    said = []

    def names():
        return {n.desc[6:]: n for n in p.dump() if n.desc.startswith("Stile ") and n.w > 8}

    def pull(row, px, steps=8):
        x = row.cx + px // 2
        p.sh(f"input motionevent DOWN {x} {row.cy}")
        for k in range(1, steps + 1):
            p.sh(f"input motionevent MOVE {x - px * k // steps} {row.cy}")
            time.sleep(0.12)
        time.sleep(0.4)
        p.sh(f"input motionevent UP {x - px} {row.cy}")
        time.sleep(1.2)

    def check(where):
        p.tap("btnStylesToggle", settle=2.0)
        until(lambda: names_ok(p, where))
        row, before = p.find("styleScroll"), names()
        first = next(n for n in before.values() if n.selected)
        pull(row, int(170 * p.dens))
        after = names()
        both = [k for k in before if k in after and before[k].w > int(50 * p.dens) and after[k].w > int(50 * p.dens)]
        moved = max((before[k].cx - after[k].cx for k in both), default=None)
        pic(p, f"nomi_{where}_tirati".replace(":", "_"))
        for _ in range(12):
            now = names()
            if "Minimal" in now and now["Minimal"].w > int(40 * p.dens):
                break
            pull(row, int(200 * p.dens))
        else:
            raise Fail(f"{where}: tirando la riga non si arriva all'ultimo stile; si vedono {', '.join(names())}, spostamento {moved}")
        n = names()["Minimal"]
        p.tap_xy(n.cx, n.cy)
        time.sleep(1.5)
        until(lambda: names_ok(p, where + ", ultimo stile"))
        mine = [k for k, n in names().items() if n.selected]
        pic(p, f"nomi_{where}_ultimo".replace(":", "_"))
        if mine != ["Minimal"]:
            raise Fail(f"{where}: toccando l'ultimo nome è scelto {mine}")
        said.append(f"{where}: da {first.desc[6:]}, tirata di {int(170 * p.dens)} si sposta di {moved}")
        for _ in range(12):
            now = names()
            if "Originale" in now and now["Originale"].w > int(40 * p.dens):
                break
            pull(row, -int(200 * p.dens))
        else:
            raise Fail(f"{where}: tirando la riga non si torna al primo stile; si vedono {', '.join(names())}")
        n = names()["Originale"]
        p.tap_xy(n.cx, n.cy)
        time.sleep(1.5)
        until(lambda: names_ok(p, where + ", primo stile"))
        p.tap("btnStylesToggle", settle=1.5)
        gone(p, "styleTitles", f"{where}: gli stili non si chiudono")

    check("4:3")
    setting(p, "Proporzioni: 16:9")
    time.sleep(2)
    check("16:9")
    setting(p, "Proporzioni: 4:3")
    time.sleep(1.5)
    go(p, "Video")
    time.sleep(1.5)
    check("video")
    p.tap("btnSwitchCamera", settle=3.0)
    check("video davanti")
    return "; ".join(said)


@test("Video: stile nel filmato, notturno, tasti fermi", "schermata")
def t_video(p):
    fresh(p)
    go(p, "Video")
    pic(p, "video")
    same_places(p, "Video", p.home)
    if p.find("styleTitles"):
        raise Fail("nome dello stile sull'immagine in Video")
    # Registrando dal carosello, lo stile che si ha davanti si applica e finisce nel filmato
    p.tap("btnStylesToggle", settle=2.0)
    style(p, "Black Tie")
    path, v = record(p, 3, "video_registra")
    grey = colours(frame_of(path).resize((320, 180)))
    if grey > 6:
        raise Fail(f"lo stile non è nel filmato ({grey:.1f}); {vfmt(v)}")
    applied(p, "Black Tie")
    tap_desc(p, "Togli lo stile", settle=1.5)
    plain(p, "dopo il filmato, con Togli")
    time.sleep(1)
    mode(p, "Notturno")
    time.sleep(1.5)
    pic(p, "video_notturno")
    # In Video il telefono emulato disegna 3 immagini al secondo: la cornice ci mette di più a fermarsi
    open_panel(p, 6)
    pic(p, "impostazioni_video")
    close_panel(p, 4)
    return f"filmato {grey:.1f} (0 = grigio), {vfmt(v)}"


@test("Davanti: Notturna, Ritratto e Foto, 1x e 1,4x nei video, flash con lo schermo", "schermata")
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
    for name in ("Notturna", "Ritratto", "Foto"):
        mode(p, name)
        pic(p, f"davanti_{name.lower()}")
        if name != "Foto":
            out.append(f"{name}: {fmt(good_photo(p, p.shoot(sec=45)[0]))}")
    open_panel(p)
    pic(p, "davanti_impostazioni")
    # La Macro serve solo dietro (richiesta del 30/12)
    if by_desc(p, "Macro: Auto"):
        raise Fail("davanti in Foto c'è la voce Macro")
    tap_desc(p, "Altro", settle=1.5)
    pic(p, "davanti_altro")
    fits(p, "Altro davanti")
    p.sh("input keyevent BACK")
    time.sleep(1.2)
    if by_desc(p, "Luce selfie: On"):
        tap_desc(p, "Luce selfie: On")
        close_panel(p, 1.5)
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
        setting(p, "Luce selfie: Off")
    else:
        close_panel(p)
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


@test("Ogni modalità ha e ricorda le sue impostazioni", "schermata")
def t_own(p):
    fresh(p, clear=True)

    def chosen(text, where):
        open_panel(p)
        n = by_desc(p, text)
        if not n or not n.selected:
            raise Fail(f"{where}: dovrebbe essere scelto «{text}»")

    def timer(name, want, then=None):
        mode(p, name)
        until(lambda: chosen(f"Timer: {want}", name))
        pic(p, f"voci_{name}".replace(" ", "_"))
        if then:
            tap_desc(p, f"Timer: {then}", settle=0.8)
        close_panel(p)

    p.check_live("foto")
    setting(p, "Timer: 3")
    timer("Ritratto", "Off", "10")
    timer("Notturna", "Off", "5")
    timer("Foto", "3")
    timer("Ritratto", "10")
    p.tap("btnSwitchCamera", settle=3.0)
    p.vf = None
    p.check_live("davanti", 25)
    timer("Foto", "Off")
    p.tap("btnSwitchCamera", settle=3.0)
    p.vf = None
    p.check_live("dietro", 25)
    timer("Notturna", "5")
    # Anche riaprendo l'app
    p.stop()
    p.start()
    p.check_live("riaperta", 30)
    timer("Ritratto", "10")

    # Le voci che ha una sezione sola: il fuoco della Notturna e la stabilizzazione del video. Non tutti i telefoni le offrono
    def own(go_there, name, off, on):
        go_there()
        open_panel(p)
        pic(p, f"voci_{name}".replace(" ", "_"))
        if not by_desc(p, off):
            close_panel(p)
            return f"{name}: voce non offerta"
        chosen(off, name)
        tap_desc(p, on, settle=2.0)
        close_panel(p)
        p.vf = None
        p.check_live(f"{name}, {on}", 30)
        return f"{name}: {on}"

    said = [own(lambda: mode(p, "Notturna"), "Notturna", "Messa a fuoco: Auto", "Messa a fuoco: Paesaggio")]
    said.append(own(lambda: (go(p, "Video"), time.sleep(2)), "Video", "Stabilizzazione: On", "Stabilizzazione: Off"))
    mode(p, "Notturno")
    open_panel(p)
    pic(p, "voci_Notturno")
    if by_desc(p, "Stabilizzazione: On"):
        raise Fail("la stabilizzazione non è tra le voci del Notturno")
    close_panel(p)
    go(p, "Foto")
    time.sleep(2)
    if "Paesaggio" in said[0]:
        mode(p, "Notturna")
        until(lambda: chosen("Messa a fuoco: Paesaggio", "Notturna"))
        close_panel(p)
    return "; ".join(said)


@test("Dietro: Notturna, Ritratto, voci della Macro e zoom", "schermata")
def t_modes(p):
    fresh(p)
    out = []
    # Dal 1/1/2027 la Macro non è più una modalità: si accende da sola, e nelle impostazioni si sceglie Off, Auto o On
    if by_desc(p, "Modalità Macro"):
        raise Fail("c'è ancora la modalità Macro")
    open_panel(p)
    pic(p, "voci_foto")
    if by_desc(p, "Macro: Auto"):
        if not by_desc(p, "Macro: Auto").selected:
            raise Fail("all'apertura la Macro non è su Auto")
        tap_desc(p, "Macro: On", settle=2.5)
        pic(p, "macro_on")
        close_panel(p, 1.5)
        out.append(f"Macro On: {fmt(good_photo(p, p.shoot(sec=45)[0]))}")
        setting(p, "Macro: Auto")
    else:
        out.append("Macro: questo telefono non ha la lente adatta")
        close_panel(p)
    for name in ("Notturna", "Ritratto"):
        mode(p, name)
        pic(p, name.lower())
        same_places(p, name, p.home)
        out.append(f"{name}: {fmt(good_photo(p, p.shoot(sec=45)[0]))}")
        p.check_live(f"{name} dopo lo scatto", 20)
    mode(p, "Foto")
    # Il Ritratto si apre a 2x da sé: tornando in Foto si deve ritrovare lo zoom di prima
    z = asked_zoom(p)
    if z and abs(z - 1) > 0.05:
        raise Fail(f"tornando in Foto dopo Ritratto lo zoom resta a {z}")
    # E strisciando sull'immagine si passa a quella accanto
    l, t, r, b = picture(p)
    p.swipe(l + (r - l) * 0.25, (t + b) // 2, l + (r - l) * 0.75, (t + b) // 2, 260)

    def moved():
        n = by_desc(p, "Modalità Ritratto")
        if not n or not n.selected:
            raise Fail("strisciando verso destra da Foto non si passa a Ritratto")
    time.sleep(2)
    until(moved, 12)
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
    # Zoom+: un tocco va al numero dopo; premuto e trascinato ingrandisce, ma solo in su e in giù
    n = p.wait_id("btnOneHandZoom")
    p.tap_xy(n.cx, n.cy)
    time.sleep(1.4)
    d = p.dens
    still = asked_zoom(p)
    p.sh(f"input motionevent DOWN {n.cx} {n.cy}; " + "; ".join(f"input motionevent MOVE {n.cx - int(k * 16 * d)} {n.cy}" for k in range(1, 6)) + f"; input motionevent UP {n.cx - int(80 * d)} {n.cy}")
    time.sleep(1.4)
    side = asked_zoom(p)
    if still and side and abs(still - side) > 0.02:
        raise Fail(f"Zoom+ trascinato di lato cambia lo zoom: da {still} a {side}")
    p.sh(f"input motionevent DOWN {n.cx} {n.cy}; " + "; ".join(f"input motionevent MOVE {n.cx} {n.cy - int(k * 15 * d)}" for k in range(1, 5)))
    time.sleep(0.4)
    pic(p, "zoom_piu")
    p.sh(f"input motionevent UP {n.cx} {n.cy - int(60 * d)}")
    time.sleep(1)
    up = asked_zoom(p)
    if still and up and up < still * 1.1:
        raise Fail(f"Zoom+ trascinato in su non ingrandisce: da {still} a {up}")
    p.check_live("dopo lo zoom", 15, flat=True)
    return "; ".join(out) + "; zoom " + ", ".join(asked)


@test("Scatto tenuto premuto: niente video, né zoom; la foto quando si alza il dito", "schermata")
def t_hold(p):
    fresh(p)
    videos, photos = p.media("video"), p.media()
    n = p.wait_id("btnShutter")
    x, y, d = n.cx, n.cy, p.dens
    before = asked_zoom(p)
    p.sh(f"input motionevent DOWN {x} {y}")
    time.sleep(2.5)
    pic(p, "scatto_tenuto")
    p.sh("; ".join(f"input motionevent MOVE {x} {y - int(k * 20 * d)}" for k in range(1, 5)))
    time.sleep(0.8)
    zoomed = asked_zoom(p)
    if p.find("tvRecTimer") or p.find("quickVideoLockPill"):
        raise Fail("tenendo premuto lo scatto parte ancora il video")
    if set(p.media()) - set(photos):
        raise Fail("la foto è partita prima di alzare il dito")
    p.sh(f"input motionevent UP {x} {y}")
    got = p.wait_new(photos, "images", 1, 25)
    if not got:
        raise Fail("alzato il dito la foto non arriva")
    if set(p.media("video")) - set(videos):
        raise Fail("è stato salvato un video")
    if before and zoomed and abs(before - zoomed) > 0.02:
        raise Fail(f"con lo scatto premuto il dito muove lo zoom: da {before} a {zoomed}")
    i = good_photo(p, got[0])
    same_places(p, "dopo lo scatto tenuto premuto", p.home)
    return fmt(i)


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

    def spent():
        if by_desc(p, "Manuale: tocca per spegnere"):
            raise Fail("la targhetta Manuale non si spegne")
    until(spent, 12)
    p.tap("btnCameraSettings", settle=1.2)
    tap_desc(p, "Altro", settle=1.5)
    pic(p, "altro")
    tap_desc(p, "Livella")
    tap_desc(p, "Griglia")
    p.sh("input keyevent BACK")
    time.sleep(1.2)
    if p.find("morePage") or not p.find("settingsList"):
        raise Fail("Indietro da Altro non torna alle impostazioni")
    setting(p, "Timer: 3")
    p.sh("input keyevent BACK") if panel(p) else None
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
    # Con l'ultima foto possono essere comparsi da soli: un tocco li chiuderebbe
    time.sleep(3)
    no_socials(p)
    p.tap("btnQuickShareToggle", settle=1.0)
    comes(p, "quickShareDock", "i social non si aprono")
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
        time.sleep(2.5)
        # Il telefono emulato avvisa le app che lo schermo è spento anche molto dopo: gli si dà tempo, un telefono vero lo fa subito
        p.sh("input keyevent SLEEP")
        time.sleep(14)
        p.sh("input keyevent WAKEUP")
        time.sleep(2)
        pic(p, "blocco_dopo")
        if p.pkg in on_top():
            raise Fail("spento e riacceso lo schermo, l'app resta aperta sopra il blocco")
        # Scatto e subito tasto di accensione: la foto non si perde, e riacceso lo schermo c'è il blocco
        p.sh(f"am start -W -a android.media.action.STILL_IMAGE_CAMERA_SECURE -p {p.pkg}")
        time.sleep(10)
        before = p.media()
        p.tap("btnShutter", sec=15, settle=0.15)
        p.sh("input keyevent SLEEP")
        if not p.wait_new(before, sec=25):
            raise Fail("scatto dal blocco e subito schermo spento: la foto è andata persa")
        time.sleep(12)
        p.sh("input keyevent WAKEUP")
        time.sleep(3)
        if p.pkg in on_top():
            raise Fail("dopo lo scatto e lo spegnimento l'app resta aperta sopra il blocco")
        return fmt(i)
    finally:
        p.sh("locksettings clear --old 1234; input keyevent WAKEUP; wm dismiss-keyguard")
        time.sleep(2)


@test("Dal blocco, due colpi al tasto di accensione: la fotocamera si apre, e resta aperta", "blocco")
def t_lock_double(p):
    """Il primo colpo spegne lo schermo, il secondo apre la fotocamera: lo spegnimento non deve richiuderla, nemmeno se l'avviso arriva tardi."""
    fresh(p)
    p.stop()

    def front():
        return p.sh("dumpsys window | grep mCurrentFocus").strip()

    ask = f"am start -a android.media.action.STILL_IMAGE_CAMERA_SECURE -p {p.pkg}"
    try:
        p.sh("locksettings set-pin 1234")
        p.sh("input keyevent SLEEP")
        time.sleep(3)
        p.sh("input keyevent WAKEUP")
        time.sleep(3)
        for k in range(4):
            # La prima volta l'app è chiusa, poi è già aperta sopra il blocco
            p.sh(f"input keyevent SLEEP; input keyevent WAKEUP; {ask}")
            for after in (6, 12):
                time.sleep(6)
                if "LockedActivity" not in front():
                    time.sleep(3)
                    if "LockedActivity" not in front():
                        pic(p, f"blocco_due_colpi_{k}")
                        raise Fail(f"volta {k + 1}, dopo {after} s: davanti non c'è la fotocamera, ma {front()[-80:]}")
        p.vf = None
        p.check_live("aperta con due colpi", 20)
        good_photo(p, p.shoot()[0])
        # Un avviso arrivato mezzo minuto dopo non deve chiuderla
        time.sleep(30)
        if "LockedActivity" not in front():
            raise Fail("dopo mezzo minuto la fotocamera si è chiusa da sola")
        return "4 volte su 4"
    finally:
        p.sh("locksettings clear --old 1234; input keyevent WAKEUP; wm dismiss-keyguard")
        time.sleep(2)


@test("Dal blocco alla galleria e poi a casa: la volta dopo si riapre la fotocamera, e dall'icona una schermata sola", "blocco")
def t_lock_twice(p):
    for _ in range(6):
        p.sh("input keyevent WAKEUP; wm dismiss-keyguard; input keyevent HOME")
        time.sleep(3)
        if "NotificationShade" not in p.sh("dumpsys window | grep mCurrentFocus"):
            break
    fresh(p)
    p.shoot()
    p.stop()

    def front():
        return p.sh("dumpsys window | grep mCurrentFocus").strip()

    def open_locked():
        p.sh("input keyevent SLEEP")
        time.sleep(3)
        p.sh("input keyevent WAKEUP")
        time.sleep(2)
        p.sh(f"am start -W -a android.media.action.STILL_IMAGE_CAMERA_SECURE -p {p.pkg}")
        time.sleep(9)

    def pin():
        p.sh("input text 1234")
        time.sleep(0.5)
        p.sh("input keyevent ENTER")
        time.sleep(5)

    try:
        p.sh("locksettings set-pin 1234")
        open_locked()
        if "LockedActivity" not in front():
            raise Skip("il telefono emulato non si blocca: " + front()[-90:])
        p.shoot()
        time.sleep(2)
        p.tap("btnGallery", settle=3)
        pin()
        pic(p, "blocco_sbloccato_dalla_galleria")
        if p.pkg in front():
            raise Fail("sbloccando dalla galleria la foto non si apre: " + front()[-90:])
        p.sh("input keyevent HOME")
        time.sleep(2)
        open_locked()
        pic(p, "blocco_seconda_volta")
        if "LockedActivity" not in front():
            raise Fail("la seconda volta dal blocco davanti non c'è la fotocamera: " + front()[-90:])
        p.vf = None
        p.check_live("riaperta dal blocco", 20)
        p.sh("wm dismiss-keyguard")
        time.sleep(1.5)
        pin()
        p.sh("input keyevent HOME")
        time.sleep(2.5)
        left = c.copies(p)
        p.sh(f"monkey -p {p.pkg} -c android.intent.category.LAUNCHER 1")
        time.sleep(5)
        pic(p, "blocco_poi_icona")
        # Quella di prima si chiude quando Android ha finito di mostrare la schermata Home: su un telefono emulato ci vuole un po'
        end = time.time() + 60
        while c.copies(p) != 1 and time.time() < end:
            time.sleep(1)
        if p.pkg not in front() or "LockedActivity" in front() or c.copies(p) != 1:
            raise Fail(f"dall'icona: {c.records(p)}, davanti {front()[-90:]}")
        p.vf = None
        p.check_live("aperta dall'icona", 20)
        return f"uscendo ne restano {left}; dall'icona una sola"
    finally:
        p.sh("locksettings clear --old 1234; input keyevent WAKEUP; wm dismiss-keyguard")
        time.sleep(2)


@test("Vibrazione: ogni comando si sente, una volta sola", "vibra")
def t_buzz(p):
    """Dal registro delle vibrazioni del telefono: quante ne ha chieste l'app dopo ogni tocco, e di che tipo."""
    fresh(p, clear=True)
    p.check_live("foto")

    def log():
        return [" ".join(x.split()) for x in p.sh("dumpsys vibrator_manager").splitlines() if p.pkg in x]

    def kinds(lines):
        return [(re.search(r"constant=(\w+)", x) or re.search(r"(effect=[^,|)]+)", x) or re.search(r"(\w+)", x)).group(1) for x in lines]

    out, silent = [], []
    sample = ""

    def heard(name, act, settle=1.4):
        nonlocal sample
        before = log()
        act()
        time.sleep(settle)
        after = log()
        # Il registro ne tiene un numero limitato: conta che cosa c'è in più in fondo, o in cima
        fresh_ones = [x for x in after if x not in before]
        if fresh_ones:
            sample = sample or fresh_ones[0][:260]
            out.append(f"{name}: {'+'.join(kinds(fresh_ones))}")
        else:
            silent.append(name)

    def tap(rid):
        return lambda: p.tap(rid, settle=0.4)

    def desc(text):
        return lambda: tap_desc(p, text, settle=0.4)

    heard("impostazioni", tap("btnCameraSettings"), 2.5)
    if not log():
        raise Skip("questo telefono emulato non tiene il registro delle vibrazioni")
    heard("voce delle impostazioni", desc("Timer: 3"))
    heard("voce rimessa", desc("Timer: Off"))
    heard("Altro", desc("Altro"), 2.5)
    heard("interruttore acceso", desc("Griglia"))
    heard("interruttore spento", desc("Griglia"))
    heard("chiudi impostazioni", desc(CLOSE), 2.5)
    heard("stili", tap("btnStylesToggle"), 3)
    heard("stili chiusi", tap("btnStylesToggle"), 2)
    heard("numero dello zoom", lambda: p.tap_xy(*(lambda b: (b.l + b.w * 0.38, b.cy))(p.wait_id("zoomBar"))), 2)
    heard("Zoom+", tap("btnOneHandZoom"), 2)
    heard("Ritratto", desc("Modalità Ritratto"), 3)
    heard("Foto", desc("Modalità Foto"), 3)
    heard("Video", desc("Video"), 3)
    heard("Foto dal gruppo in basso", desc("Foto"), 3)
    heard("girare la fotocamera", tap("btnSwitchCamera"), 4)
    heard("tornare dietro", tap("btnSwitchCamera"), 4)
    b = picture(p)
    heard("fuoco", lambda: p.tap_xy((b[0] + b[2]) // 2, b[1] + (b[3] - b[1]) // 3), 2)
    heard("scatto", tap("btnShutter"), 3)
    heard("condividi", tap("btnQuickShareToggle"), 2)
    print("esempio del registro:", sample)
    if silent:
        raise Fail("senza vibrazione: " + ", ".join(silent) + " | " + "; ".join(out))
    return "; ".join(out)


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
    # La prova parte chiudendo l'app a forza, e Android ne avvisa chi tiene i lavori anche dieci secondi dopo: se il cambio era già
    # prenotato lo cancella. Si aspetta che l'avviso sia passato e si apre l'app dalla sua icona, che riprenota
    time.sleep(15)
    p.sh(f"input keyevent HOME; sleep 2; monkey -p {p.pkg} -c android.intent.category.LAUNCHER 1")
    time.sleep(9)
    if "107" not in p.sh(f"dumpsys jobscheduler | grep -A3 '{p.pkg}/com.nico.pixelprocam.SeasonIconJob'") and \
            "SeasonIconJob" not in p.sh("dumpsys jobscheduler | grep SeasonIconJob"):
        raise Fail("il cambio d'icona non è prenotato")
    day = p.sh("date +%m%d%H%M%Y.%S").strip()
    try:
        p.sh("settings put global auto_time 0; su 0 date 010703302027.00")
        if p.sh("date +%Y%m%d").strip() < "20270107":
            raise Skip("il telefono emulato non lascia cambiare la data")
        # Si esce con Home, come fa una persona: chiudere l'app a forza cancella anche il cambio prenotato, fino alla prossima apertura
        p.sh("input keyevent HOME")
        time.sleep(3)
        said = p.sh(f"cmd jobscheduler run -f {p.pkg} 107").strip()
        end = time.time() + 45
        while doors() != ["IconaNormale"]:
            if time.time() > end:
                raise Fail(f"finite le feste le icone sono {doors()}; il lavoro risponde: {said}")
            time.sleep(2)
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
        # La finestra «Condividi con» rimasta aperta da una prova prima sta nella stessa pila dell'app, e le resterebbe davanti
        self.sh("am force-stop com.android.intentresolver")
        self.started = p_start(self, wait, extra)
        return self.started
    c.Phone.start = start
    return c.main()


if __name__ == "__main__":
    sys.exit(main())
