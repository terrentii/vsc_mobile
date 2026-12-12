"""Файлы старого vsc_web, которых нет ни в одном сообщении: открыть их из чата нельзя.

    ssh сервер python3 - < tools/media_unused.py            показать
    ssh сервер python3 - --delete < tools/media_unused.py   удалить
"""
import sqlite3
import subprocess
import sys
import time
from collections import defaultdict
from pathlib import Path

args = [a for a in sys.argv[1:] if a != "--delete"]
if args:
    old = Path(args[0])
else:
    old = Path(subprocess.run(["systemctl", "show", "vsc", "-p", "WorkingDirectory", "--value"],
                              capture_output=True, text=True).stdout.strip() or Path.home() / "vsc")
db = sqlite3.connect(f"file:{old / 'app.db'}?mode=ro", uri=True)
rooms = dict(db.execute("SELECT room_id, id FROM rooms"))
# Свежие не трогаем: сообщение к ним, возможно, ещё пишут
day_ago = time.time() - 86400
on_disk = [p for code in rooms for p in (old / "rooms" / code / "media").glob("*")
           if p.is_file() and not p.is_symlink() and p.stat().st_mtime < day_ago]
used = set(db.execute("SELECT room_id, media FROM messages WHERE media IS NOT NULL"))
unused = [p for p in on_disk if (p.parent.parent.name, p.name) not in used]

groups = defaultdict(lambda: [0, 0])
for p in unused:
    g = groups[rooms[p.parent.parent.name], p.name.partition("_")[2] or p.name]
    g[0] += p.stat().st_size
    g[1] += 1
for (room, name), (size, n) in sorted(groups.items(), key=lambda x: -x[1][0])[:40]:
    print(f"{size / 2**20:8.0f} МБ  копий {n:<5} комната №{room}  {name}")
if len(groups) > 40:
    print(f"… и ещё имён: {len(groups) - 40}")
total = f"{len(unused)} файлов, {sum(p.stat().st_size for p in unused) / 2**30:.1f} ГБ"
if "--delete" in sys.argv:
    for p in unused:
        p.unlink()
    print(f"\nУдалено: {total}")
else:
    print(f"\nНе нужны: {total}. Ничего не удалено")
