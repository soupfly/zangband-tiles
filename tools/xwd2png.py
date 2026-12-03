#!/usr/bin/env python3
"""Convert an X11 xwd dump (24/32-bit TrueColor) to PNG: xwd2png.py in.xwd out.png"""
import struct, sys
from PIL import Image
d = open(sys.argv[1], 'rb').read()
h = struct.unpack('>25I', d[:100])
hsize, w, ht, bpp, bpl, ncolors = h[0], h[4], h[5], h[11], h[12], h[19]
off = hsize + ncolors * 12
order = h[7]  # byte order 0 = LSB first
im = Image.frombuffer('RGBX', (w, ht), d[off:off + bpl * ht], 'raw', 'BGRX' if order == 0 else 'XRGB', bpl, 1)
im = im.convert('RGB')
if len(sys.argv) > 3:
    x, y, w2, h2 = (int(v) for v in sys.argv[3].split(','))
    im = im.crop((x, y, x + w2, y + h2))
im.save(sys.argv[2])
