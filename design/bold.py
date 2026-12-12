"""Полужирный ГОСТ для десктопа. Запуск:

    nix shell --impure --expr 'with import <nixpkgs> {}; python3.withPackages (p: [p.fonttools p.freetype-py])' -c python design/bold.py

Своего полужирного у шрифтов нет, а тот, что Flutter рисует на лету, сбивает привязку букв к точкам экрана,
и текст выходит мутным. Утолщаем сами контуры, и он остаётся чётким.
"""
import sys
from pathlib import Path

import freetype as ft
from fontTools.ttLib import TTFont
from fontTools.ttLib.tables._g_l_y_f import GlyphCoordinates

STRENGTH = float(sys.argv[1]) if len(sys.argv) > 1 else 1 / 26  # прибавка к толщине в долях кегля
root = Path(__file__).resolve().parent.parent
src, out = root / "server/web/static/fonts", root / "desktop/assets/fonts"

for name in ("gost-type-b", "gost-type-a"):
    path = src / f"{name}.ttf"
    font, face = TTFont(path), ft.Face(str(path))
    add = round(font["head"].unitsPerEm * STRENGTH)
    glyf, hmtx = font["glyf"], font["hmtx"]
    for g in font.getGlyphOrder():
        glyph = glyf[g]
        if glyph.numberOfContours <= 0:
            continue  # пустые и составные: части составных утолщаются сами
        face.load_glyph(font.getGlyphID(g), ft.FT_LOAD_NO_SCALE | ft.FT_LOAD_NO_BITMAP)
        ft.FT_Outline_Embolden(ft.byref(face.glyph.outline._FT_Outline), add)
        glyph.coordinates = GlyphCoordinates([(x - add // 2, y - add // 2) for x, y in face.glyph.outline.points])
        glyph.recalcBounds(glyf)
        if g == "bullet":  # им скрыт пароль, а в ГОСТе он стоит ниже середины строки
            glyph.coordinates.translate((0, (glyf["H"].yMax + glyf["H"].yMin - glyph.yMax - glyph.yMin) // 2))
            glyph.recalcBounds(glyf)
        hmtx[g] = (hmtx[g][0], glyph.xMin)
    for table in ("fpgm", "prep", "cvt ", "hdmx", "VDMX", "LTSH", "DSIG"):  # подсказки под прежнюю толщину
        if table in font:
            del font[table]
    for g in font.getGlyphOrder():
        if hasattr(glyf[g], "program"):
            glyf[g].removeHinting()
    font.save(out / f"{name}-bold.ttf")
