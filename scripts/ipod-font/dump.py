"""Rasterize Chicago Kare glyphs to pixel art (64 font units per pixel)."""
import sys
from fontTools.ttLib import TTFont
from fontTools.pens.pointInsidePen import PointInsidePen

PX = 64

def raster(font, name):
    gs = font.getGlyphSet()
    adv = font['hmtx'][name][0] // PX
    rows = []
    for py in range(11, -4, -1):  # y from cap+2 down to descender
        row = ''
        for px in range(adv):
            pen = PointInsidePen(gs, (px * PX + PX / 2, py * PX + PX / 2))
            gs[name].draw(pen)
            row += '#' if pen.getResult() else '.'
        rows.append(row)
    return rows

if __name__ == '__main__':
    f = TTFont(sys.argv[1])
    cm = f.getBestCmap()
    chars = sys.argv[2]
    grids = [raster(f, cm[ord(c)]) for c in chars]
    for r in range(len(grids[0])):
        print(' '.join(g[r] for g in grids), '  ', 11 - r)
