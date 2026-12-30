"""Dall'immagine del motore 3D (luce vera) al PNG: esposizione, curva da pellicola, bagliore, sfondo."""
import sys, numpy as np
from scipy.ndimage import gaussian_filter
from PIL import Image
def load(p):
    a = np.fromfile(p, np.float32); n = int(round((a.size / 8) ** .5)); return a.reshape(n, n, 8)
def hexc(h): h = h.lstrip('#'); c = np.array([int(h[i:i + 2], 16) / 255 for i in (0, 2, 4)]); return np.where(c <= .04045, c / 12.92, ((c + .055) / 1.055) ** 2.4)
def film(x, e=1.0):
    x = np.maximum(x * e, 0); a, b, c, d, f = 2.51, .03, 2.43, .59, .14; y = np.clip(x * .62 * (a * x * .62 + b) / (x * .62 * (c * x * .62 + d) + f), 0, 1)
    return np.where(y <= .0031308, y * 12.92, 1.055 * y ** (1 / 2.4) - .055)
def bloom(rgb, k=.05):
    n = rgb.shape[0]; hot = np.minimum(np.maximum(rgb - 1.0, 0), 8); out = np.zeros_like(rgb)
    for s, w in ((.004, .5), (.014, .3), (.045, .2)): out += w * np.stack([gaussian_filter(hot[..., c], s * n) for c in range(3)], -1)
    return rgb + out * k * 6
def back(n, w, a, b, c, cx=-.28, cy=.42, r=1.35):
    y, x = np.mgrid[0:n, 0:n]; u = (x + .5) / n * 2 - 1; v = 1 - (y + .5) / n * 2; t = np.clip(np.hypot(u - cx, v - cy) / r, 0, 1)[..., None]
    A, B, C = hexc(a), hexc(b), hexc(c); return np.where(t < .5, A + (B - A) * t * 2, B + (C - B) * (t * 2 - 1))
def lights(n, seed=5, k=.55, wide=1.0):
    """Luci di Natale fuori fuoco: dischi morbidi verso i bordi, come nelle foto con lo sfondo sfocato. [wide] = quante volte
    l'immagine è più larga della parte che si vede: le luci stanno negli stessi posti, ma nessuna è tagliata."""
    g = np.random.default_rng(seed); out = np.zeros((n, n, 3)); y, x = np.mgrid[0:n, 0:n]; u = ((x + .5) / n * 2 - 1) * wide; v = (1 - (y + .5) / n * 2) * wide
    col = [hexc(c) for c in ('#ffb347', '#ff5a3c', '#ffd98a', '#4fd08a', '#ff8a5c')]
    for i in range(34):
        a = i / 34 * 2 * np.pi + g.uniform(-.1, .1); r = g.uniform(.72, 1.12); s = g.uniform(.045, .115); cx, cy = r * np.cos(a), r * np.sin(a); d = np.hypot(u - cx, v - cy) / s
        m = np.clip((1 - d) * s * n / wide * .22 + .5, 0, 1) * (.62 + .38 * np.clip(d, 0, 1) ** 3); out += (m * g.uniform(.10, .42) * k)[..., None] * col[int(g.integers(len(col)))]
    return out
def compose(p, bg=('#4a5069', '#272c3d', '#161924'), e=1.0, sh=.55, w=72, blo=.05, bokeh=0.0):
    a = load(p); n = a.shape[0]; rgb, al = a[..., :3], np.clip(a[..., 3:4], 0, 1); g = back(n, w, *bg)
    if bokeh: g = g + lights(n, k=bokeh)
    q = n / w; m = al[..., 0]; s = gaussian_filter(np.roll(m, (int(2.2 * q), int(.8 * q)), (0, 1)), 2.6 * q); s2 = gaussian_filter(np.roll(m, int(.6 * q), 0), .7 * q)
    g = g * (1 - sh * np.maximum(s, s2 * .8)[..., None]); return film(bloom(rgb + g * (1 - al), blo), e), al
if __name__ == '__main__':
    p, out = sys.argv[1:3]; e = float(sys.argv[3]) if len(sys.argv) > 3 else 1.0; fest = len(sys.argv) > 4
    im, al = compose(p, e=e, bg=('#1d5a4c', '#0d2f2c', '#04110f') if fest else ('#4a5069', '#272c3d', '#161924'), bokeh=.55 if fest else 0); Image.fromarray((im * 255 + .5).astype(np.uint8)).save(out)
