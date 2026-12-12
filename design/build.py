"""tokens.json → темы клиентов. Запускать после правки токенов: python design/build.py"""
import json
from pathlib import Path

here = Path(__file__).resolve().parent
t = json.loads((here / "tokens.json").read_text())
css = ["/* Сгенерировано design/build.py из design/tokens.json — руками не править */", ":root {",
       "  color-scheme: light dark;"]
css += [f"  --font-{k}: {v};" for k, v in t["font"].items()]
css += [f"  --{k}: light-dark({v['light']}, {v['dark']});" for k, v in t["color"].items()]
css += ["}", ':root[data-theme="light"] { color-scheme: light; }', ':root[data-theme="dark"] { color-scheme: dark; }', ""]
for target in ("server/web/static", "landing"):
    (here.parent / target / "tokens.css").write_text("\n".join(css))


def flet(c: str) -> str:
    return "#" + c[7:9] + c[1:7] if len(c) == 9 else c  # в CSS прозрачность в конце, во Flet — в начале


py = ['"""Сгенерировано design/build.py из design/tokens.json — руками не править."""', ""]
for mode in ("light", "dark"):
    py += [f"{mode.upper()} = {{"] + [f'    "{k}": "{flet(v[mode])}",' for k, v in t["color"].items()] + ["}"]
(here.parent / "desktop/src/mys_desktop/tokens.py").write_text("\n".join(py) + "\n")


def camel(name: str) -> str:
    head, *rest = name.split("-")
    return head + "".join(w.capitalize() for w in rest)


def argb(c: str) -> str:
    return f"Color(0x{(c[7:9] or 'ff').upper()}{c[1:7].upper()})"


kt = ["// Сгенерировано design/build.py из design/tokens.json — руками не править.", "package ru.mobile.mys.ui", "",
      "import androidx.compose.ui.graphics.Color", "", "class MysColors("]
kt += [f"    val {camel(k)}: Color," for k in t["color"]] + [")"]
for mode in ("light", "dark"):
    kt += ["", f"val {mode.capitalize()} = MysColors("] + [f"    {camel(k)} = {argb(v[mode])}," for k, v in t["color"].items()] + [")"]
(here.parent / "android/app/src/main/kotlin/ru/mobile/mys/ui/Tokens.kt").write_text("\n".join(kt) + "\n")
