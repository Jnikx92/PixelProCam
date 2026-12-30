"""Copertina 1024x500 per la scheda del Play Store: l'obiettivo di tre quarti su un tramonto di luci sfocate, nome e motto a sinistra.
copertina.py obiettivo.raw uscita.png unità_per_lato [bozza]"""
import sys, numpy as np, cv2
from scipy.ndimage import gaussian_filter
from PIL import Image, ImageDraw, ImageFont
from componi import load, hexc, bloom
F = '/mnt/skills/examples/canvas-design/canvas-fonts/'
W, H, Q = 1024, 500, 2
def to_srgb(x): x = np.clip(x, 0, 1); return np.where(x <= .0031308, x * 12.92, 1.055 * x ** (1 / 2.4) - .055)
def shoulder(x): a, b, c, d, f = 2.51, .03, 2.43, .59, .14; y = x * .62; return np.clip(y * (a * y + b) / (y * (c * y + d) + f), 0, 1)
def sunset(w, h):
    """Dal blu al rosa all'oro, gli stessi colori dell'anello dell'obiettivo."""
    y, x = np.mgrid[0:h, 0:w]; u, v = (x + .5) / w, (y + .5) / h; t = np.clip(u * .80 + v * .34 - .06, 0, 1)
    stops = [(0, '#2323b4'), (.24, '#4a22cf'), (.50, '#9a22cc'), (.74, '#ee3a86'), (.92, '#ff7a3c'), (1, '#ffae3f')]
    out = np.zeros((h, w, 3))
    for (a, ca), (b, cb) in zip(stops, stops[1:]):
        m = (t >= a) & (t <= b); k = ((t - a) / (b - a))[..., None]; k = k * k * (3 - 2 * k); out = np.where(m[..., None], hexc(ca) * (1 - k) + hexc(cb) * k, out)
    return out
def ripples(w, h, center, scale):
    """La forma della ghiera che si allarga dietro l'obiettivo, a strati: è la firma del logo, non un motivo qualsiasi."""
    y, x = np.mgrid[0:h, 0:w]; dx, dy = x + .5 - center[0] * Q, y + .5 - center[1] * Q; r, a = np.hypot(dx, dy), np.arctan2(-dy, dx); s = np.abs(np.sin(12 * (a - np.pi / 2) / 2)) ** 2.6
    lay = []
    for k, grow in ((.050, 2.42), (.060, 1.90), (.070, 1.50), (.085, 1.20)):
        edge = (32 - 1.7 * 1.5 * s) * scale * Q * grow; inside = np.clip(edge - r + .5, 0, 1); d = np.clip((edge - r) / (scale * Q * 9), 0, 1)
        far = np.clip((r - edge) / (scale * Q * 3.2), 0, 1); lay.append((k * inside * (.45 + .55 * np.exp(-d * 3.0)), (1 - inside) * np.exp(-far * 3.4) * (far < 1) * .20, inside * np.exp(-np.abs(edge - r - 1.4) / 1.3) * .22))
    return lay
def font(name, size): return ImageFont.truetype(F + name, size, layout_engine=ImageFont.Layout.BASIC)
def cover(raw, units, center=(748, 252), scale=8.9, e=1.12):
    w, h = W * Q, H * Q; g = sunset(w, h) * .92
    for k, dark, lit in ripples(w, h, center, scale): g = g * (1 - dark[..., None] * np.array([.9, 1, .7])); g = g + (np.array([1, .86, .97]) - g) * (k + lit * .5)[..., None]
    a = load(raw); n = a.shape[0]; size = int(round(units * scale * Q)); f = lambda z: cv2.resize(z, (size, size), interpolation=cv2.INTER_AREA if size < n else cv2.INTER_CUBIC)
    rgb, al = f(a[..., :3].copy()), np.clip(f(a[..., 3].copy()), 0, 1)
    x0, y0 = int(center[0] * Q - size / 2), int(center[1] * Q - size / 2); L = np.zeros((h, w, 3), np.float32); A = np.zeros((h, w), np.float32)
    X0, Y0, X1, Y1 = max(0, x0), max(0, y0), min(w, x0 + size), min(h, y0 + size); L[Y0:Y1, X0:X1] = rgb[Y0 - y0:Y1 - y0, X0 - x0:X1 - x0]; A[Y0:Y1, X0:X1] = al[Y0 - y0:Y1 - y0, X0 - x0:X1 - x0]
    sh = np.maximum(gaussian_filter(np.roll(A, (26 * Q, -10 * Q), (0, 1)), 30 * Q) * .62, gaussian_filter(np.roll(A, 8 * Q, 0), 8 * Q) * .45)[..., None]
    g = g * (1 - sh * np.array([.72, .80, .62])); lens = to_srgb(shoulder(bloom(L, .06) * e)); im = to_srgb(g) * (1 - A[..., None]) + lens * A[..., None]
    halo = bloom(L * A[..., None], .06) - L * A[..., None]; im = 1 - (1 - im) * (1 - np.clip(to_srgb(halo * .9) * (1 - A[..., None]) * .55, 0, 1))
    im = Image.fromarray((np.clip(im, 0, 1) * 255 + .5).astype(np.uint8)); return words(im)
def words(im):
    x = 84 * Q; big, small = font('Outfit-Bold.ttf', 96 * Q), font('Outfit-Bold.ttf', 30 * Q); s = Image.new('L', im.size, 0); d = ImageDraw.Draw(s); d.text((x - 5 * Q, 240 * Q), 'GcamPro', font=big, fill=255, anchor='ls')
    shade = Image.fromarray((gaussian_filter(np.asarray(s, np.float32), 9 * Q) * .30).astype(np.uint8)); im.paste((30, 10, 70), (0, 3 * Q), shade); ImageDraw.Draw(im).text((x - 5 * Q, 240 * Q), 'GcamPro', font=big, fill=(255, 252, 255), anchor='ls')
    t = 'Punta e scatta'; tw = int(small.getlength(t)); pill = (x, 276 * Q, x + tw + 52 * Q, 336 * Q); glass(im, pill); ImageDraw.Draw(im).text(((pill[0] + pill[2]) / 2, (pill[1] + pill[3]) / 2 + 1), t, font=small, fill=(255, 252, 255), anchor='mm')
    return im
def glass(im, box):
    """Capsula di vetro: dentro lo sfondo è sfocato e piegato verso il bordo, sul bordo corre la luce."""
    x0, y0, x1, y1 = box; r = (y1 - y0) / 2; p = 24; a = np.asarray(im, np.float32); reg = a[y0 - p:y1 + p, x0 - p:x1 + p]; h, w = reg.shape[:2]; y, x = np.mgrid[0:h, 0:w].astype(np.float32)
    cx = np.clip(x, p + r, w - p - r); dx, dy = x - cx, y - (h - 1) / 2; dist = np.hypot(dx, dy); inn = r - dist; m = np.clip(inn + .5, 0, 1); nx, ny = dx / np.maximum(dist, 1e-3), dy / np.maximum(dist, 1e-3)
    bend = np.clip(1 - inn / (r * .62), 0, 1) ** 2.2 * r * .85; b = cv2.GaussianBlur(reg, (0, 0), 3.0); q = cv2.remap(b, x + nx * bend, y + ny * bend, cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE); q = q + (255 - q) * .13
    rim = np.exp(-((inn - 2.2) / 1.6) ** 2); lit = np.clip(-(nx * .45 + ny * .9), 0, 1) ** 1.5 * .85 + np.clip(nx * .45 + ny * .9, 0, 1) ** 2 * .45 + .10; q = q + (255 - q) * (rim * lit)[..., None]
    sheen = np.clip(1 - (y - p) / (r * .9), 0, 1) ** 2 * .10; q = q + (255 - q) * sheen[..., None]
    a = a.copy(); a[y0 - p:y1 + p, x0 - p:x1 + p] = reg * (1 - m[..., None]) + q * m[..., None]; im.paste(Image.fromarray(np.clip(a, 0, 255).astype(np.uint8)))
if __name__ == '__main__':
    im = cover(sys.argv[1], float(sys.argv[3])); im.save(sys.argv[2].replace('.png', '_2x.png')); im.resize((W, H), Image.LANCZOS).save(sys.argv[2], optimize=True); print(im.size)
