"""Immagine finale in 4K: toglie la grana dal calcolo della luce, guidato da forma e profondità, poi compone.
finale.py immagine.raw uscita.png esposizione [festa]"""
import sys, numpy as np, cv2
from scipy.ndimage import gaussian_filter
from componi import *
cv2.setNumThreads(2)
def clean(a, rounds=(1, 2, 4), sigma=1.0):
    """Filtro a trous (come nei motori di resa in tempo reale): media solo tra punti della stessa superficie e di luce simile."""
    rgb = a[..., :3].astype(np.float32); al = a[..., 3]; nor = a[..., 4:7]; dep = a[..., 7]
    # le scintille isolate: un punto molto più chiaro di tutti i vicini
    top = np.stack([cv2.medianBlur(rgb[..., c], 5) for c in range(3)], -1)
    lum = lambda x: x @ np.float32([.2126, .7152, .0722])
    k = np.minimum(1, (lum(top) * 2.2 + .06) / np.maximum(lum(rgb), 1e-6))[..., None]; rgb = rgb * k
    x = np.log1p(rgb * 4)                       # in scala percettiva la grana pesa uguale nelle ombre e nelle luci
    v = cv2.GaussianBlur((lum(x) - cv2.GaussianBlur(lum(x), (0, 0), 1.2)) ** 2, (0, 0), 3.0)
    B = np.float32([1, 4, 6, 4, 1]) / 16
    for r in rounds:
        num = np.zeros_like(x); den = np.zeros(x.shape[:2], np.float32); lx = lum(cv2.GaussianBlur(x, (0, 0), .8 if r == 1 else .6)); s = 1 / (4.0 * sigma ** 2 * v + 1e-5)
        for i in range(-2, 3):
            for j in range(-2, 3):
                sh = lambda z: np.roll(z, (i * r, j * r), (0, 1))
                w = B[i + 2] * B[j + 2] * np.exp(-(sh(lx) - lx) ** 2 * s) * np.clip((sh(nor) * nor).sum(-1), 0, 1) ** 48 * np.exp(-np.abs(sh(dep) - dep) * 6 / r) * (np.abs(sh(al) - al) < .5)
                num += w[..., None] * sh(x); den += w
        ok = den > 1e-6; x[ok] = (num[ok] / den[ok][:, None]); v *= .35
    return np.expm1(x) / 4
if __name__ == '__main__':
    p, out = sys.argv[1:3]; e = float(sys.argv[3]); fest = len(sys.argv) > 4 and sys.argv[4] == 'festa'
    a = load(p).copy(); a[..., :3] = clean(a); a.tofile(p.replace('.raw', '_pulita.raw'))
    im, al = compose(p.replace('.raw', '_pulita.raw'), e=e, w=94 if fest else 72, bg=('#1d5a4c', '#0d2f2c', '#04110f') if fest else ('#4a5069', '#272c3d', '#161924'), bokeh=.55 if fest else 0)
    n = im.shape[0]; g = np.random.default_rng(1).normal(0, .35 / 255, (n, n, 1)); Image.fromarray((np.clip(im + g, 0, 1) * 255 + .5).astype(np.uint8)).save(out)
