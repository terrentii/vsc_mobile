"""Демо-данные для проверки приложений: python server/tools/seed_demo.py [http://localhost:8000]

Аккаунты demo, alex и mira с паролем demo, комната, диалог и приглашение. Печатает номер диалога demo и alex.
С ffmpeg в PATH добавляет в диалог видео и GIF. Запускать один раз на пустой базе."""
import io
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

import httpx
from PIL import Image, ImageDraw

BASE = (sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8000").rstrip("/") + "/api"


def api(token, method, path, data=None, **kw):
    r = httpx.request(method, BASE + path, json=data, headers={"Authorization": f"Bearer {token}"} if token else {}, timeout=30, **kw)
    r.raise_for_status()
    return r.json() if r.content else None


def upload(token, room, name, data, **extra):
    u = api(token, "POST", f"/rooms/{room}/uploads", {"name": name, "size": len(data), **extra})
    api(token, "PUT", f"/uploads/{u['id']}?offset=0", content=data)  # демо-файлы меньше одного куска
    return api(token, "POST", f"/uploads/{u['id']}/finish", {})["file"]


demo, alex, mira = (api(None, "POST", "/auth/register", {"username": u, "password": "demo"})["token"] for u in ("demo", "alex", "mira"))

face = Image.new("RGB", (512, 512), "#b0703c")
ImageDraw.Draw(face).ellipse((156, 90, 356, 290), "white")
ImageDraw.Draw(face).ellipse((80, 310, 432, 700), "white")
png = io.BytesIO()
face.save(png, "PNG")
api(demo, "PUT", "/me/avatar", files={"file": ("avatar.png", png.getvalue())})

room = api(demo, "POST", "/rooms", {"name": "Проект МЫС"})
for t in (alex, mira):
    api(t, "POST", "/rooms/join", {"code": room["code"]})
for who, text in ((demo, "Запуск локально:\n```\nnix develop path:. -c ./server/dev.sh\n```"), (alex, "Вместе быстрее"), (mira, "Мне нравится")):
    api(who, "POST", "/messages", {"room_id": room["id"], "body": text})

dialog = api(demo, "POST", "/dialogs", {"login": "alex"})["id"]
api(alex, "POST", f"/rooms/{dialog}/dialog", {"action": "accept"})
api(alex, "POST", "/messages", {"room_id": dialog, "body": "Привет! Посмотри, как идёт работа"})
api(demo, "POST", "/messages", {"room_id": dialog, "body": "Привет"})
if shutil.which("ffmpeg"):
    with tempfile.TemporaryDirectory() as d:
        clip, gif = Path(d, "clip.mp4"), Path(d, "anim.gif")
        run = ["ffmpeg", "-y", "-loglevel", "error"]
        subprocess.run([*run, "-f", "lavfi", "-i", "testsrc=size=640x360:rate=15:duration=3", "-f", "lavfi", "-i", "sine=duration=3",
                        "-pix_fmt", "yuv420p", "-c:v", "libx264", "-c:a", "aac", clip], check=True)
        subprocess.run([*run, "-f", "lavfi", "-i", "testsrc2=size=240x180:rate=8:duration=2", gif], check=True)
        api(demo, "POST", "/messages", {"room_id": dialog, "attachments": [upload(demo, dialog, "clip.mp4", clip.read_bytes(), w=640, h=360)]})
        m = api(demo, "POST", "/messages", {"room_id": dialog, "attachments": [upload(demo, dialog, "anim.gif", gif.read_bytes())]})
        api(demo, "POST", "/gifs", {"message_id": m["id"], "file": m["attachments"][0]["file"]})

api(mira, "POST", "/dialogs", {"login": "demo"})
print(dialog)
