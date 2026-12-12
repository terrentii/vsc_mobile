"""Иконка приложения из знака МЫСа: desktop/assets/mys-app.png и mys.ico. Запуск: python design/icon.py (нужен Pillow)."""
import json
from pathlib import Path

from PIL import Image, ImageDraw

here = Path(__file__).resolve().parent
blue = json.loads((here / "tokens.json").read_text())["color"]["fill"]["light"]
N = 2048  # рисуем крупно, уменьшение даёт гладкие края


def draw(line: float) -> Image.Image:
    """line — толщина линий в долях стороны: мелким размерам нужна толще."""
    im = Image.new("RGBA", (N, N))
    d = ImageDraw.Draw(im)
    d.rounded_rectangle((N * .03, N * .03, N * .97, N * .97), N * .2, fill=blue)
    w, r = N * line, N * .355

    def dot(x, y, size):
        d.ellipse((x - size, y - size, x + size, y + size), fill="white")
    d.ellipse((N / 2 - r, N / 2 - r, N / 2 + r, N / 2 + r), outline="white", width=round(w))
    foot = (r - w / 2) * .64, (r - w / 2) * .77
    for side in (-1, 1):
        d.line((N / 2, N * .28, N / 2 + side * foot[0], N / 2 + foot[1]), fill="white", width=round(w * .85))
        dot(N / 2 + side * N * .105, N * .715, w * .42)
    dot(N / 2, N * .28, w * .55)
    return im


out = here.parent / "desktop/assets"
big, small = draw(.052), draw(.075)
big.resize((512, 512), Image.Resampling.LANCZOS).save(out / "mys-app.png")
pics = [(big if n >= 48 else small).resize((n, n), Image.Resampling.LANCZOS) for n in (256, 128, 64, 48, 32, 24, 16)]
pics[0].save(out / "mys.ico", append_images=pics[1:], sizes=[p.size for p in pics])
