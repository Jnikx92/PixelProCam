"""Le scritte incise sull'anello, svolte in una striscia: la usa scena.cpp."""
import sys, numpy as np
from PIL import Image, ImageDraw, ImageFont
W, H = 16384, 224
F = '/mnt/skills/examples/canvas-design/canvas-fonts/'
im = Image.new('L', (W, H), 0); d = ImageDraw.Draw(im)
def put(t, at, size, font='Outfit-Bold.ttf', gap=0.0, fill=255):
    f = ImageFont.truetype(F + font, size); ws = [d.textlength(c, font=f) for c in t]; g = gap * size
    x = at * W - (sum(ws) + g * (len(t) - 1)) / 2
    for c, w in zip(t, ws): d.text((x, H / 2), c, font=f, fill=fill, anchor='lm'); x += w + g
put('GCAMPRO', .5, 196, gap=.24)
put('0.5x – 120x', .5 + .245, 150, 'Outfit-Regular.ttf', .10, 205)
put('0.5x – 120x', .5 - .245, 150, 'Outfit-Regular.ttf', .10, 205)
np.asarray(im, np.uint8).tofile('/tmp/r3d/testo.raw'); print(im.size)
