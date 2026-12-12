"""Что занимает место в rooms/ старого vsc_web. Ничего не меняет.

    ssh сервер python3 - < tools/media_report.py

Коды комнат и имена файлов не выводит: код даёт вход в комнату.
"""
import shutil
import sqlite3
import subprocess
import sys
from collections import defaultdict
from datetime import datetime
from pathlib import Path

if len(sys.argv) > 1:
    old = Path(sys.argv[1])
else:
    found = subprocess.run(["systemctl", "show", "vsc", "-p", "WorkingDirectory", "--value"],
                           capture_output=True, text=True).stdout.strip()
    old = Path(found or Path.home() / "vsc")
db = sqlite3.connect(f"file:{old / 'app.db'}?mode=ro", uri=True)
rooms = {code: (n, dialog) for n, code, dialog in db.execute("SELECT id, room_id, is_dialog FROM rooms")}
count = dict(db.execute("SELECT room_id, COUNT(*) FROM messages GROUP BY room_id"))
used = set(db.execute("SELECT room_id, media FROM messages WHERE media IS NOT NULL"))

files = []
for p in (old / "rooms").rglob("*"):
    if p.is_file() and not p.is_symlink():
        st = p.stat()
        code, *rest = p.relative_to(old / "rooms").parts
        if code not in rooms:
            state = "комната удалена"
        elif rest[:1] == ["media"] and (code, p.name) not in used:
            state = "нет в сообщениях"
        else:
            state = "используется"
        files.append((st.st_size, st.st_mtime, p.suffix.lower()[:8] or "без типа", code, state))


def mb(n):
    return f"{n / 2**20:>10,.0f} МБ".replace(",", " ")


def table(title, key, limit=12, by_name=False):
    groups = defaultdict(lambda: [0, 0])
    for f in files:
        g = groups[key(f)]
        g[0] += f[0]
        g[1] += 1
    order = sorted(groups.items(), key=(lambda x: x[0]) if by_name else (lambda x: -x[1][0]))
    print(f"\n{title}")
    for name, (size, n) in order[-limit:] if by_name else order[:limit]:
        print(f"{mb(size)}  файлов {n:<6} {name}")


def room(f):
    if f[3] not in rooms:
        return "удалённая комната"
    n, dialog = rooms[f[3]]
    return f"{'диалог' if dialog else 'комната'} №{n}, сообщений {count.get(f[3], 0)}"


disk = shutil.disk_usage(old)
print(f"Диск: {mb(disk.total).strip()}, занято {disk.used * 100 // disk.total}%, свободно {mb(disk.free).strip()}")
print(f"Файлы чатов: {mb(sum(f[0] for f in files)).strip()}, штук {len(files)}")
table("Нужны ли они", lambda f: f[4])
table("По комнатам", room)
table("По типам", lambda f: f[2])
table("По месяцам", lambda f: datetime.fromtimestamp(f[1]).strftime("%Y-%m"), by_name=True)
print("\nСамые большие")
for size, mtime, ext, code, state in sorted(files, reverse=True)[:15]:
    print(f"{mb(size)}  {datetime.fromtimestamp(mtime):%Y-%m-%d}  {ext:<9} {state}")
