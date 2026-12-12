"""Перенос данных старого vsc_web (SQLite) в PostgreSQL.

    python tools/migrate_sqlite.py <каталог старого vsc_web>

В каталоге нужны ``app.db``, ``rooms/``, ``.message_key``, ``.secret_key``. Старые данные
только читаются. Целевая база должна быть пустой (после ``alembic upgrade head``).
Всё пишется одной транзакцией: любая ошибка или расхождение при сверке — откат.
"""
import asyncio
import filecmp
import os
import shutil
import sqlite3
import sys
from datetime import datetime
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from sqlalchemy import func, select, text  # noqa: E402

from mys_server import config, crypto, media  # noqa: E402
from mys_server.db import Session, engine  # noqa: E402
from mys_server.models import AnonIdentity, AuthToken, File, Member, Message, Room, User, utcnow  # noqa: E402


def die(msg: str):
    sys.exit(f"ОШИБКА: {msg}")


def ts(value) -> datetime:
    return datetime.fromisoformat(value) if value else utcnow()


def rows(db: sqlite3.Connection, table: str) -> list[dict]:
    if not db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", (table,)).fetchone():
        return []
    return [dict(r) for r in db.execute(f"SELECT * FROM {table} ORDER BY id")]  # имя — из кода ниже


def copy_files(old: Path) -> None:
    config.DATA.mkdir(parents=True, exist_ok=True)
    for name in (".message_key", ".secret_key"):
        src, dst = old / name, config.DATA / name
        if not src.exists():
            print(f"  ! нет {name}: " + ("тексты могут не расшифроваться" if "message" in name
                                          else "номера анонимов выдадутся заново"))
        elif dst.exists() and not filecmp.cmp(src, dst, shallow=False):
            die(f"{dst} уже есть и отличается от старого — уберите его, если новый сервер ещё не использовался")
        else:
            shutil.copyfile(src, dst)
            os.chmod(dst, 0o600)
    if (old / "rooms").is_dir():
        shutil.copytree(old / "rooms", config.ROOMS, dirs_exist_ok=True)


def attachment(code: str, name: str) -> dict:
    path = config.ROOMS / code / "media" / name
    if path.is_file():
        return media.describe(path)
    return {"file": name, "name": media.display_name(name), "mime": media.mime_of(name),
            "size": 0, "kind": "file", "missing": True}  # файл вычистила старая автоочистка


async def main(old: Path) -> None:
    if not (old / "app.db").is_file():
        die(f"нет {old / 'app.db'}")
    src = sqlite3.connect(f"file:{old / 'app.db'}?mode=ro", uri=True)
    src.row_factory = sqlite3.Row
    users, rooms_, members_, msgs = (rows(src, t) for t in ("users", "rooms", "room_members", "messages"))
    anons, tokens = rows(src, "anon_identities"), rows(src, "auth_tokens")

    async with Session() as db:
        if await db.scalar(select(func.count()).select_from(User)):
            die("в целевой базе уже есть пользователи — перенос только в пустую")

        print("Копирую ключи и медиа…")
        copy_files(old)
        broken = [m["id"] for m in msgs if (m["text"] or "").startswith(crypto.PREFIX)
                  and crypto.decrypt(m["text"]) == m["text"]]
        if broken:
            die(f"{len(broken)} сообщений не расшифровываются (первое id={broken[0]}): нужен верный .message_key")

        print("Переношу записи…")
        logins = {u["login"] for u in users}
        room_by_code = {r["room_id"]: r for r in rooms_}
        db.add_all(User(id=u["id"], login=u["login"], password_hash=u["password_hash"],
                        created_at=ts(u["created_at"]), share_read=bool(u.get("share_read", 1)),
                        share_online=bool(u.get("share_online", 1))) for u in users)
        db.add_all(Room(id=r["id"], code=r["room_id"], name=r["name"] or "", is_open=bool(r["is_open"]),
                        created_at=ts(r["created_at"]), creator_login=r["creator_login"],
                        personal_login=r.get("personal_login"), is_dialog=bool(r.get("is_dialog")),
                        dialog_proposed_by=r.get("dialog_proposed_by"), avatar=r.get("avatar"),
                        avatar_rev=r.get("avatar_rev") or 0) for r in rooms_)
        await db.flush()

        # Старый reply_to — порядковый номер сообщения в комнате, новый — его id
        order: dict[str, list[int]] = {}
        for m in msgs:
            order.setdefault(m["room_id"], []).append(m["id"])
        kept, files = [], {}
        for m in msgs:
            room = room_by_code.get(m["room_id"])
            if room is None:
                continue
            index, ids = m.get("reply_to"), order[m["room_id"]]
            atts = []
            if m.get("media"):
                key = (room["id"], m["media"])
                files.setdefault(key, attachment(m["room_id"], m["media"]))
                atts = [files[key]]
            kept.append((m, ids[index - 1] if index and 0 < index <= len(ids) else None))
            db.add(Message(id=m["id"], room_id=room["id"], author=m["author"], text=crypto.decrypt(m["text"]) or "",
                           created_at=ts(m["timestamp"]), client_msg_id=m.get("client_msg_id"), attachments=atts))
        await db.flush()
        for m, reply in kept:  # вторым проходом: цитируемое уже записано
            if reply:
                (await db.get(Message, m["id"])).reply_to = reply
        db.add_all(File(room_id=rid, file=name, meta=meta) for (rid, name), meta in files.items()
                   if not meta.get("missing"))

        members_ok = [m for m in members_ if m["room_id"] in room_by_code]
        for m in members_ok:
            ids = order.get(m["room_id"])
            db.add(Member(id=m["id"], room_id=room_by_code[m["room_id"]]["id"], login=m["login"],
                          joined_at=ts(m["joined_at"]), role=m["role"], title=m.get("title"),
                          avatar=m.get("avatar"), avatar_rev=m.get("avatar_rev") or 0,
                          # счётчик непрочитанного новый: вся старая история считается прочитанной
                          last_read=m.get("last_read") or (ids[-1] if ids else None)))
        db.add_all(AnonIdentity(id=a["id"], fingerprint=a["fingerprint"], first_seen=ts(a["first_seen"]))
                   for a in anons)
        tokens_ok = [t for t in tokens if t["login"] in logins]
        db.add_all(AuthToken(login=t["login"], token_hash=t["token_hash"], created_at=ts(t["created_at"]),
                             last_used=utcnow()) for t in tokens_ok)  # старый сервер эту дату не обновлял
        await db.flush()
        for table in ("users", "rooms", "messages", "room_members", "anon_identities"):
            await db.execute(text(f"SELECT setval(pg_get_serial_sequence('{table}', 'id'), "
                                  f"COALESCE((SELECT MAX(id) FROM {table}), 1), (SELECT COUNT(*) > 0 FROM {table}))"))

        print("Сверяю…")
        db.expire_all()
        for model, expected in ((User, users), (Room, rooms_), (Message, kept), (Member, members_ok),
                                (AnonIdentity, anons), (AuthToken, tokens_ok)):
            n = await db.scalar(select(func.count()).select_from(model))
            if n != len(expected):
                die(f"{model.__tablename__}: ожидалось {len(expected)}, в базе {n}")
            print(f"  {model.__tablename__:<16} {n}")
        stored = {m.id: m for m in await db.scalars(select(Message))}
        for m, reply in kept:
            new = stored[m["id"]]
            if (new.text, new.author, new.created_at, new.reply_to) != \
                    (crypto.decrypt(m["text"]) or "", m["author"], ts(m["timestamp"]), reply):
                die(f"сообщение {m['id']} изменилось при переносе")
        for value in await db.scalars(text("SELECT text FROM messages WHERE text <> ''")):
            if not value.startswith(crypto.PREFIX):
                die("в базе остался незашифрованный текст")
        await db.commit()

    print(f"Готово: {len(kept)} сообщений совпали дословно и зашифрованы.")
    for n, what in ((len(msgs) - len(kept), "сообщений без комнаты пропущено"),
                    (len(members_) - len(members_ok), "участников без комнаты пропущено"),
                    (sum(bool(f.get("missing")) for f in files.values()), "вложений нет на диске (запись сохранена)"),
                    (len(rows(src, "api_keys")), "ключей старого API для бота не перенесено")):
        if n:
            print(f"  ! {n} {what}")
    await engine.dispose()


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    asyncio.run(main(Path(sys.argv[1]).resolve()))
