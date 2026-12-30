"""Dai due obiettivi in 4K ai file dell'icona: strati per Android (sfondo, soggetto, una tinta), versione PROVA, quadrato per il Play Store.

    python3 icone3d.py grafite_pulita.raw natale_pulita.raw --app <cartella del progetto> --play <uscita 512.png>"""
import os, sys, numpy as np, cv2
from scipy.ndimage import gaussian_filter
from PIL import Image, ImageDraw, ImageFont
from componi import load, back, lights, film, bloom
FONT = '/mnt/skills/examples/canvas-design/canvas-fonts/Outfit-Bold.ttf'
DENSITY = dict(mdpi=1, hdpi=1.5, xhdpi=2, xxhdpi=3, xxxhdpi=4)
N = 1728                      # 108 dp a 16 punti per dp: si riduce per numeri interi a tutte le densità
DARK, GREEN = ('#4a5069', '#272c3d', '#161924'), ('#1d5a4c', '#0d2f2c', '#04110f')
XML = '''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@mipmap/%s_background" />
    <foreground android:drawable="@mipmap/%s_foreground" />
    <monochrome android:drawable="@mipmap/ic_launcher_monochrome" />
</adaptive-icon>
'''


def layers(raw, units, bg, bokeh, exposure=1.1, lens=72):
    """[units] = larghezza dell'immagine nelle misure del disegno; occupa i [lens] dp centrali, quelli che si vedono."""
    a = load(raw); n = a.shape[0]; m = int(round(N * lens / 108)); f = lambda z: cv2.resize(z, (m, m), interpolation=cv2.INTER_AREA)
    rgb, al = f(a[..., :3].copy()), np.clip(f(a[..., 3].copy()), 0, 1); o = (N - m) // 2
    L = np.zeros((N, N, 3), np.float32); A = np.zeros((N, N), np.float32); L[o:o + m, o:o + m] = rgb; A[o:o + m, o:o + m] = al
    edge = max(al[0].max(), al[-1].max(), al[:, 0].max(), al[:, -1].max()); print(os.path.basename(raw), 'soggetto sul bordo della finestra:', round(float(edge), 3))
    # sfondo: lo stesso della versione intera, che continua anche fuori dalla parte visibile
    k = 108 / lens; g = back(N, 72, *bg, cx=-.28 / k, cy=.42 / k, r=1.35 / k)
    if bokeh:
        b = np.zeros((N, N, 3)); b[o:o + m, o:o + m] = lights(m, k=bokeh); g = g + b
    q = N / 108 * lens / units; sh = np.maximum(gaussian_filter(np.roll(A, (int(2.2 * q), int(.8 * q)), (0, 1)), 2.6 * q), gaussian_filter(np.roll(A, int(.6 * q), 0), .7 * q) * .8) * .55
    subject = film(bloom(L, .05), exposure)                        # già moltiplicato per la trasparenza
    # l'alone di luce attorno all'obiettivo e l'ombra viaggiano con il soggetto, così se il telefono sposta gli strati restano attaccati
    alpha = A + (1 - A) * sh; front = np.where(A[..., None] > .999, subject, film(bloom(L, .05) * 1.0, exposure))
    return film(g, exposure), front, alpha


def png(path, rgb, alpha=None, px=None):
    os.makedirs(os.path.dirname(path), exist_ok=True); f = lambda z: cv2.resize(z.astype(np.float32), (px, px), interpolation=cv2.INTER_AREA) if px else z
    c = f(rgb)
    if alpha is not None: a = f(alpha)[..., None]; c = np.concatenate([np.where(a > 1 / 512, c / np.maximum(a, 1 / 512), 0), a], -1)
    Image.fromarray((np.clip(c, 0, 1) * 255 + .5).astype(np.uint8)).save(path, optimize=True)


def over(back_, front, alpha): return back_ * (1 - alpha[..., None]) + front


def badge(front, alpha):
    """Targhetta PROVA, in basso dentro il cerchio visibile."""
    s = N / 108; W, H, cx, cy = 38 * s, 12 * s, N / 2, 80.2 * s; z = Image.new('L', (N, N), 0); ImageDraw.Draw(z).rounded_rectangle((cx - W / 2, cy - H / 2, cx + W / 2, cy + H / 2), H / 2, fill=255); m = np.asarray(z, np.float32) / 255
    sh = gaussian_filter(np.roll(m, int(1.1 * s), 0), 1.5 * s) * .45; front, alpha = front * (1 - sh[..., None]), alpha * (1 - sh) + sh
    y = np.mgrid[0:N, 0:N][0]; t = np.clip((y - cy + H / 2) / H, 0, 1)[..., None]; col = np.array([255, 170, 60]) / 255 * (1 - t) + np.array([242, 112, 0]) / 255 * t; front, alpha = front * (1 - m[..., None]) + col * m[..., None], alpha * (1 - m) + m
    f = ImageFont.truetype(FONT, int(7.6 * s)); im = Image.new('L', (N, N), 0); d = ImageDraw.Draw(im); gap = .7 * s; ws = [d.textlength(c, font=f) for c in 'PROVA']; x = cx - (sum(ws) + gap * 4) / 2
    for c, w in zip('PROVA', ws): d.text((x, cy + .2 * s), c, font=f, fill=255, anchor='lm'); x += w + gap
    w = np.asarray(im, np.float32)[..., None] / 255; return front * (1 - w) + w, alpha


def mono():
    """Per le icone a tema: ghiera a dodici lobi, anello e lente, in una tinta sola."""
    s = N / 108; y, x = np.mgrid[0:N, 0:N]; dx, dy = (x + .5) / s - 54, (y + .5) / s - 54; r, a = np.hypot(dx, dy), np.arctan2(-dy, dx); k = 28.5 / 32
    lobe = (32 - 1.9 * np.abs(np.sin(12 * (a - np.pi / 2) / 2)) ** 2.4) * k; cov = lambda d: np.clip(d * s + .5, 0, 1)
    out = cov(lobe - r) - cov(23.6 * k - r) + cov(20.4 * k - r) - cov(11.2 * k - r)
    shine = np.hypot(dx + 4.6 * k, dy + 5.0 * k); return np.clip(out + cov(2.9 * k - shine), 0, 1)


def store(raw, path, bg=DARK, lens=.845, exposure=1.1):
    """512x512 pieno, senza angoli tondi e senza ombra esterna: quelli li mette Google Play."""
    a = load(raw); n = a.shape[0]; S = 2048; units = 64 / lens; m = int(round(S * 72 / units)); f = lambda z: cv2.resize(z, (m, m), interpolation=cv2.INTER_AREA); rgb, al = f(a[..., :3].copy()), np.clip(f(a[..., 3].copy()), 0, 1); o = (S - m) // 2
    L = np.zeros((S, S, 3), np.float32); A = np.zeros((S, S), np.float32); L[o:o + m, o:o + m] = rgb; A[o:o + m, o:o + m] = al; q = S / units; g = back(S, units, *bg)
    sh = np.maximum(gaussian_filter(np.roll(A, (int(2.2 * q), int(.8 * q)), (0, 1)), 2.6 * q), gaussian_filter(np.roll(A, int(.6 * q), 0), .7 * q) * .8)[..., None]
    im = film(bloom(L + g * (1 - .55 * sh) * (1 - A[..., None]), .05), exposure); big = Image.fromarray((np.clip(im, 0, 1) * 255 + .5).astype(np.uint8)); big.resize((512, 512), Image.LANCZOS).convert('RGBA').save(path, optimize=True); return big


if __name__ == '__main__':
    v = sys.argv[1:]; app = v[v.index('--app') + 1]; play = v[v.index('--play') + 1]; src = app + '/app/src'; one = mono()
    for name, raw, units, bg, bokeh in (('ic_launcher', v[0], 72, DARK, 0), ('ic_launcher_feste', v[1], 94, GREEN, .55)):
        g, front, al = layers(raw, units, bg, bokeh); pf, pa = badge(front, al)
        for q, s in DENSITY.items():
            px = int(108 * s); m, p = f'{src}/main/res/mipmap-{q}', f'{src}/prova/res/mipmap-{q}'
            png(f'{m}/{name}_background.png', g, px=px); png(f'{m}/{name}_foreground.png', front, al, px); png(f'{p}/{name}_foreground.png', pf, pa, px)
            if name == 'ic_launcher': png(f'{m}/ic_launcher_monochrome.png', np.repeat(one[..., None], 3, -1), one, px)
        for n in ((name, name + '_round') if name == 'ic_launcher' else (name,)): open(f'{src}/main/res/mipmap-anydpi-v26/{n}.xml', 'w').write(XML % (name, name))
        Image.fromarray((np.clip(over(g, front, al), 0, 1) * 255 + .5).astype(np.uint8)).save(f'/tmp/r3d/strati_{name}.png'); Image.fromarray((np.clip(over(g, pf, pa), 0, 1) * 255 + .5).astype(np.uint8)).save(f'/tmp/r3d/strati_{name}_prova.png')
    store(v[0], play); Image.fromarray((one * 255).astype(np.uint8)).save('/tmp/r3d/strati_mono.png')
