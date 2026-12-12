"""Сообщения: лента, отправка, правка, ответы, пересылка, закреп, опросы, GIF, отложенные, поиск."""
import asyncio
import logging
import shutil
import uuid
from datetime import datetime, timedelta, timezone

from fastapi import APIRouter, Query, UploadFile
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field
from sqlalchemy import delete, select
from sqlalchemy.exc import IntegrityError

from . import config, media, preview, push
from .auth import ANON_RE, AnyCaller, Caller, UserCaller
from .db import DB, ApiError, Session
from .hub import hub
from .models import Gif, Member, Message, Room, Scheduled, Vote, utcnow
from .rooms import access, snippet

log = logging.getLogger("mys")
MAX_TEXT = 100_000
MAX_GIF = 20 * 1024 * 1024
SEARCH_PAGE = 30


# Сообщение для клиента

async def dump(db, msgs: list[Message], login: str | None) -> list[dict]:
    """Поля до ``reply_to`` — контракт установленных приложений, остальные новые."""
    refs = {m.reply_to for m in msgs if m.reply_to}
    quoted = {m.id: m for m in await db.scalars(select(Message).where(Message.id.in_(refs)))} if refs else {}
    polls = [m.id for m in msgs if m.poll]
    votes: dict[int, list[Vote]] = {i: [] for i in polls}
    if polls:
        for v in await db.scalars(select(Vote).where(Vote.message_id.in_(polls))):
            votes[v.message_id].append(v)
    out = []
    for m in msgs:
        ref = quoted.get(m.reply_to)
        item = {
            "id": m.id, "room_id": m.room_id, "sender": m.author, "body": m.text or "",
            "created_at": m.created_at.isoformat(), "client_msg_id": m.client_msg_id,
            "media": m.attachments[0]["file"] if m.attachments else None,
            "reply_to": {"id": ref.id, "sender": ref.author, "body": snippet(ref)} if ref else None,
            "attachments": m.attachments, "edited": m.edited_at is not None,
            "forwarded_from": m.forwarded_from, "preview": m.preview, "pinned": m.pinned_at is not None,
            "poll": None,
        }
        if m.poll:
            vs = votes[m.id]
            item["poll"] = {
                "question": m.poll["question"], "multiple": m.poll["multiple"], "closed": m.poll["closed"],
                "options": [{"text": t, "votes": sum(v.option == i for v in vs)}
                            for i, t in enumerate(m.poll["options"])],
                "voters": len({v.login for v in vs}),
                "mine": [v.option for v in vs if v.login == login],
            }
        out.append(item)
    return out


async def dump_one(db, m: Message, login: str | None) -> dict:
    return (await dump(db, [m], login))[0]


async def announce_update(db, m: Message) -> None:
    """Изменилось что-то кроме текста: превью, опрос, закреп. Свой голос клиент помнит сам."""
    item = await dump_one(db, m, None)
    if item["poll"]:
        del item["poll"]["mine"]
    hub.emit(m.room_id, "message_updated", message=item)


async def publish(db, m: Message) -> dict:
    """Записать сообщение и разослать его."""
    db.add(m)
    await db.flush()
    me = await db.scalar(select(Member).where(Member.room_id == m.room_id, Member.login == m.author))
    if me is not None:
        me.last_read = max(me.last_read or 0, m.id)  # написал — значит, прочитал
    await db.commit()
    item = await dump_one(db, m, m.author)
    hub.emit(m.room_id, "message", **{k: v for k, v in item.items() if k != "room_id"})
    if push.settings():
        spawn(push.wake(m.room_id, m.author))
    if m.text and not m.forwarded_from and (url := preview.first_url(m.text)):
        spawn(_add_preview(m.id, url))
    return item


_tasks: set[asyncio.Task] = set()


def spawn(coro) -> None:
    t = asyncio.create_task(coro)
    _tasks.add(t)
    t.add_done_callback(_tasks.discard)


async def _add_preview(message_id: int, url: str) -> None:
    try:
        data = await preview.fetch(url)
    except Exception as e:
        log.info("превью не получено: %s", type(e).__name__)  # адрес в журнал не пишем
        return
    if data is None:
        return
    async with Session() as db:
        m = await db.get(Message, message_id)
        if m is not None and preview.first_url(m.text) == url:
            m.preview = data
            await db.commit()
            await announce_update(db, m)


# Лента

router = APIRouter(prefix="/api", tags=["сообщения"])


@router.get("/rooms/{room_id}/messages")
async def history(room_id: int, db: DB, c: AnyCaller, after: int | None = None, before: int | None = None,
                  around: int | None = None, latest: bool = False, limit: int = 200):
    """``after`` — вперёд по курсору (приложения), ``before``/``latest``/``around`` — страницы ленты."""
    room, _ = await access(db, room_id, c)
    limit = min(limit, 200) if limit > 0 else 200
    q = select(Message).where(Message.room_id == room.id)
    if before is not None or latest:
        if before is not None:
            q = q.where(Message.id < before)
        rows = list(await db.scalars(q.order_by(Message.id.desc()).limit(limit + 1)))
        page = rows[:limit][::-1]
        return {"messages": await dump(db, page, c.login), "has_more": len(rows) > limit}
    if around is not None:
        older = list(await db.scalars(q.where(Message.id <= around).order_by(Message.id.desc()).limit(limit // 2 + 1)))
        newer = list(await db.scalars(q.where(Message.id > around).order_by(Message.id).limit(limit // 2 + 1)))
        page = older[:limit // 2][::-1] + newer[:limit // 2]
        return {"messages": await dump(db, page, c.login), "has_more": len(older) > limit // 2,
                "has_newer": len(newer) > limit // 2}
    if after is not None:
        q = q.where(Message.id > after)
    rows = list(await db.scalars(q.order_by(Message.id).limit(limit + 1)))
    page = rows[:limit]
    return {"messages": await dump(db, page, c.login), "next_cursor": page[-1].id if len(rows) > limit else None}


# Отправка

class PollIn(BaseModel):
    question: str = Field(min_length=1, max_length=300)
    options: list[str] = Field(min_length=2, max_length=10)
    multiple: bool = False


class MessageIn(BaseModel):
    room_id: int
    body: str | None = ""
    client_msg_id: str | None = Field(None, max_length=64)
    media: str | None = None                # одно вложение — так шлют установленные приложения
    attachments: list[str] | None = None    # альбом: имена из /uploads/{id}/finish
    reply_to: int | None = None
    poll: PollIn | None = None
    gif: int | None = None                  # id из «Моих GIF»
    send_at: datetime | None = None


async def build(db, room: Room, author: str, d: MessageIn) -> Message:
    body = d.body or ""
    if len(body) > MAX_TEXT:
        raise ApiError("too_long", 413)
    files = await media.attach(db, room, d.attachments or ([d.media] if d.media else []))
    if d.gif is not None:
        g = await db.get(Gif, d.gif)
        if g is None or g.login != author:
            raise ApiError("not_found", 404)
        files.append(await media.clone(db, config.GIFS / g.file, room, g.meta))
    poll = None
    if d.poll:
        options = [o.strip()[:100] for o in d.poll.options if o.strip()]
        if len(options) < 2 or not d.poll.question.strip():
            raise ApiError("bad_request", 400)
        poll = {"question": d.poll.question.strip(), "options": options,
                "multiple": d.poll.multiple, "closed": False}
        # Старые приложения опросов не знают — увидят вопрос и варианты текстом
        body = "Опрос: " + poll["question"] + "".join(f"\n{i}. {o}" for i, o in enumerate(options, 1))
    if not body.strip() and not files:
        raise ApiError("empty_message", 400)
    if d.reply_to:
        ref = await db.get(Message, d.reply_to)
        if ref is None or ref.room_id != room.id:
            raise ApiError("reply_not_found", 400)
    return Message(room_id=room.id, author=author, text=body, created_at=utcnow(), attachments=files,
                   reply_to=d.reply_to or None, client_msg_id=d.client_msg_id or None, poll=poll)


async def _by_client_id(db, room_id: int, client_msg_id: str) -> Message | None:
    return await db.scalar(select(Message).where(Message.room_id == room_id, Message.client_msg_id == client_msg_id))


@router.post("/messages")
async def send(d: MessageIn, db: DB, c: AnyCaller):
    """Отправить. Повтор с тем же ``client_msg_id`` вернёт уже записанное сообщение."""
    room, _ = await access(db, d.room_id, c, write=True)
    if d.client_msg_id and (known := await _by_client_id(db, room.id, d.client_msg_id)):
        return await dump_one(db, known, c.login)
    if d.send_at is not None:
        return await _schedule(db, room, c, d)
    m = await build(db, room, c.login, d)
    try:
        return await publish(db, m)
    except IntegrityError:  # два одинаковых запроса одновременно
        await db.rollback()
        known = d.client_msg_id and await _by_client_id(db, d.room_id, d.client_msg_id)
        if not known:
            raise
        return await dump_one(db, known, c.login)


async def _own(db, message_id: int, c: Caller) -> tuple[Message, Room]:
    m = await db.get(Message, message_id)
    if m is None:
        raise ApiError("not_found", 404)
    room, _ = await access(db, m.room_id, c)
    if m.author != c.login:
        raise ApiError("forbidden", 403)
    return m, room


class EditIn(BaseModel):
    body: str | None = ""


@router.post("/messages/{message_id}/edit")
async def edit(message_id: int, d: EditIn, db: DB, c: AnyCaller):
    m, _ = await _own(db, message_id, c)
    body = (d.body or "").strip()
    if not body:
        raise ApiError("empty_message", 400)
    if m.poll:
        raise ApiError("poll", 409)
    if len(body) > MAX_TEXT:
        raise ApiError("too_long", 413)
    had, url = m.preview, preview.first_url(body)
    if preview.first_url(m.text) != url:
        m.preview = None
    m.text, m.edited_at = body, utcnow()
    await db.commit()
    hub.emit(m.room_id, "message_edited", id=m.id, body=body)
    if had and not m.preview:
        await announce_update(db, m)
    if url and not m.preview:
        spawn(_add_preview(m.id, url))
    return {"ok": True, "id": m.id, "body": body}


@router.post("/messages/{message_id}/delete")
async def remove(message_id: int, db: DB, c: AnyCaller):
    m, room = await _own(db, message_id, c)
    files = m.attachments
    await db.delete(m)
    await db.commit()
    hub.emit(room.id, "message_deleted", id=message_id)
    await media.drop_unused(db, room, files)
    return {"ok": True}


class ForwardIn(BaseModel):
    ids: list[int] = Field(min_length=1, max_length=100)
    room_id: int


@router.post("/messages/forward")
async def forward(d: ForwardIn, db: DB, c: AnyCaller):
    """Переслать копии: правка или удаление оригинала их не меняет. Опросы уходят текстом."""
    target, _ = await access(db, d.room_id, c, write=True)
    out = []
    for m in list(await db.scalars(select(Message).where(Message.id.in_(d.ids)).order_by(Message.id))):
        src, _ = await access(db, m.room_id, c)
        files = [await media.clone(db, config.ROOMS / src.code / "media" / a["file"], target, a)
                 for a in m.attachments]
        out.append(await publish(db, Message(
            room_id=target.id, author=c.login, text=m.text, created_at=utcnow(), attachments=files,
            forwarded_from=m.forwarded_from or m.author, preview=m.preview)))
    if not out:
        raise ApiError("not_found", 404)
    return {"messages": out}


# Закреп

class PinIn(BaseModel):
    pinned: bool = True


@router.post("/messages/{message_id}/pin")
async def pin(message_id: int, d: PinIn, db: DB, c: UserCaller):
    """Закрепляет создатель комнаты, в диалоге — любой из двоих."""
    m = await db.get(Message, message_id)
    if m is None:
        raise ApiError("not_found", 404)
    room, _ = await access(db, m.room_id, c)
    if not room.is_dialog and room.creator_login != c.login:
        raise ApiError("forbidden", 403)
    m.pinned_at = utcnow() if d.pinned else None
    await db.commit()
    await announce_update(db, m)
    return {"ok": True}


@router.get("/rooms/{room_id}/pins")
async def pins(room_id: int, db: DB, c: AnyCaller):
    room, _ = await access(db, room_id, c)
    rows = list(await db.scalars(select(Message).where(
        Message.room_id == room.id, Message.pinned_at.is_not(None)).order_by(Message.pinned_at.desc()).limit(50)))
    return {"messages": await dump(db, rows, c.login)}


# Опросы

class VoteIn(BaseModel):
    options: list[int] = Field(max_length=10)  # пустой список — отозвать голос


@router.post("/messages/{message_id}/vote")
async def vote(message_id: int, d: VoteIn, db: DB, c: AnyCaller):
    """Голоса анонимны: сервер отдаёт только количество."""
    m = await db.get(Message, message_id, with_for_update=True)
    if m is None or not m.poll:
        raise ApiError("not_found", 404)
    await access(db, m.room_id, c)
    chosen = set(d.options)
    if m.poll["closed"]:
        raise ApiError("closed")
    if any(not 0 <= o < len(m.poll["options"]) for o in chosen) or (len(chosen) > 1 and not m.poll["multiple"]):
        raise ApiError("bad_request", 400)
    await db.execute(delete(Vote).where(Vote.message_id == m.id, Vote.login == c.login))
    db.add_all(Vote(message_id=m.id, login=c.login, option=o) for o in chosen)
    await db.commit()
    await announce_update(db, m)
    return await dump_one(db, m, c.login)


@router.post("/messages/{message_id}/close-poll")
async def close_poll(message_id: int, db: DB, c: AnyCaller):
    m, _ = await _own(db, message_id, c)
    if not m.poll:
        raise ApiError("not_found", 404)
    m.poll = {**m.poll, "closed": True}
    await db.commit()
    await announce_update(db, m)
    return await dump_one(db, m, c.login)


# «Мои GIF»

class GifIn(BaseModel):
    message_id: int
    file: str


async def _save_gif(db, login: str, src, meta: dict) -> dict:
    if meta["kind"] not in ("gif", "video") or meta["size"] > MAX_GIF:
        raise ApiError("bad_gif", 400)
    config.GIFS.mkdir(parents=True, exist_ok=True)
    name = f"{uuid.uuid4().hex}.{media.ext_of(meta['file'])}"
    await asyncio.to_thread(media.link_or_copy, src, config.GIFS / name)
    g = Gif(login=login, file=name, meta={**meta, "kind": "gif"})
    db.add(g)
    await db.commit()
    return {"id": g.id, **g.meta}


@router.get("/gifs")
async def my_gifs(db: DB, c: UserCaller):
    rows = await db.scalars(select(Gif).where(Gif.login == c.login).order_by(Gif.id.desc()))
    return {"gifs": [{"id": g.id, **g.meta} for g in rows]}


@router.post("/gifs", status_code=201)
async def save_gif(d: GifIn, db: DB, c: UserCaller):
    """Сохранить GIF или короткое видео из чата."""
    m = await db.get(Message, d.message_id)
    meta = next((a for a in m.attachments if a["file"] == d.file), None) if m else None
    if meta is None:
        raise ApiError("not_found", 404)
    room, _ = await access(db, m.room_id, c)
    src = config.ROOMS / room.code / "media" / meta["file"]
    if not src.is_file():
        raise ApiError("media_not_found", 400)
    return await _save_gif(db, c.login, src, meta)


@router.post("/gifs/upload", status_code=201)
async def upload_gif(db: DB, c: UserCaller, file: UploadFile):
    if media.ext_of(file.filename or "") not in ("gif", "mp4", "webm") or (file.size or 0) > MAX_GIF:
        raise ApiError("bad_gif", 400)
    config.UPLOADS.mkdir(parents=True, exist_ok=True)
    tmp = config.UPLOADS / media.stored_name(file.filename)
    try:
        with open(tmp, "wb") as f:
            await asyncio.to_thread(shutil.copyfileobj, file.file, f)
        if media.ext_of(tmp.name) == "mp4":
            await asyncio.to_thread(media.clean_video, tmp)
        return await _save_gif(db, c.login, tmp, await asyncio.to_thread(media.describe, tmp))
    finally:
        tmp.unlink(missing_ok=True)


async def _gif(db, gif_id: int, c: Caller) -> Gif:
    g = await db.get(Gif, gif_id)
    if g is None or g.login != c.login:
        raise ApiError("not_found", 404)
    return g


@router.get("/gifs/{gif_id}/file")
async def gif_file(gif_id: int, db: DB, c: UserCaller):
    g = await _gif(db, gif_id, c)
    return FileResponse(config.GIFS / g.file, media_type=g.meta["mime"],
                        headers={"X-Content-Type-Options": "nosniff",
                                 "Cache-Control": "private, max-age=31536000, immutable"})


@router.delete("/gifs/{gif_id}", status_code=204)
async def delete_gif(gif_id: int, db: DB, c: UserCaller):
    g = await _gif(db, gif_id, c)
    (config.GIFS / g.file).unlink(missing_ok=True)
    await db.delete(g)
    await db.commit()


# Отложенные

def _when(value: datetime) -> datetime:
    if value.tzinfo is not None:
        value = value.astimezone(timezone.utc).replace(tzinfo=None)
    if not utcnow() < value < utcnow() + timedelta(days=366):
        raise ApiError("bad_time", 400)
    return value


def _scheduled(s: Scheduled) -> dict:
    return {"id": s.id, "room_id": s.room_id, "send_at": s.send_at.isoformat(), "body": s.payload.get("body") or "",
            "attachments": len(s.payload.get("attachments") or []) + bool(s.payload.get("gif")), "poll": bool(s.payload.get("poll"))}


async def _schedule(db, room: Room, c: Caller, d: MessageIn) -> dict:
    when = _when(d.send_at)
    if d.gif is not None:
        await _gif(db, d.gif, c)
    # Ошибки показать сразу, а не в момент отправки; копию GIF сделаем, когда придёт время
    await build(db, room, c.login, d.model_copy(update={"gif": None, "body": d.body or ("GIF" if d.gif else "")}))
    payload = d.model_dump(mode="json", exclude={"send_at", "room_id", "client_msg_id"})
    s = Scheduled(room_id=d.room_id, author=c.login, payload=payload, send_at=when)
    db.add(s)
    await db.commit()
    return {"scheduled": _scheduled(s)}


class ScheduledPatch(BaseModel):
    body: str | None = None
    send_at: datetime | None = None


async def _own_scheduled(db, scheduled_id: int, c: Caller) -> Scheduled:
    s = await db.get(Scheduled, scheduled_id, with_for_update=True)
    if s is None or s.author != c.login:
        raise ApiError("not_found", 404)
    return s


@router.get("/rooms/{room_id}/scheduled")
async def list_scheduled(room_id: int, db: DB, c: AnyCaller):
    await access(db, room_id, c)
    rows = await db.scalars(select(Scheduled).where(
        Scheduled.room_id == room_id, Scheduled.author == c.login).order_by(Scheduled.send_at))
    return {"scheduled": [_scheduled(s) for s in rows]}


@router.patch("/scheduled/{scheduled_id}")
async def edit_scheduled(scheduled_id: int, d: ScheduledPatch, db: DB, c: AnyCaller):
    s = await _own_scheduled(db, scheduled_id, c)
    if d.body is not None:
        if not d.body.strip() and not s.payload.get("attachments") and not s.payload.get("gif"):
            raise ApiError("empty_message", 400)
        s.payload = {**s.payload, "body": d.body}
    if d.send_at is not None:
        s.send_at = _when(d.send_at)
    await db.commit()
    return _scheduled(s)


@router.delete("/scheduled/{scheduled_id}", status_code=204)
async def cancel_scheduled(scheduled_id: int, db: DB, c: AnyCaller):
    await db.delete(await _own_scheduled(db, scheduled_id, c))
    await db.commit()


async def send_due() -> int:
    """Отправить всё, чему пора. Удаление из очереди и публикация — одна транзакция."""
    sent = 0
    while True:
        async with Session() as db:
            s = await db.scalar(select(Scheduled).where(Scheduled.send_at <= utcnow())
                                .order_by(Scheduled.send_at).limit(1).with_for_update(skip_locked=True))
            if s is None:
                return sent
            await db.delete(s)
            await db.flush()
            try:
                d = MessageIn(room_id=s.room_id, **s.payload)
                room, _ = await access(db, s.room_id, Caller(s.author, bool(ANON_RE.fullmatch(s.author))), write=True)
                if d.reply_to and await db.get(Message, d.reply_to) is None:
                    d.reply_to = None  # цитату успели удалить — само сообщение важнее
                await publish(db, await build(db, room, s.author, d))
                sent += 1
            except (ApiError, ValueError) as e:  # вышел из комнаты, файл вычищен — отправить уже нельзя
                log.warning("отложенное сообщение %s не отправлено: %s", s.id, type(e).__name__)
                await db.commit()


# Поиск

@router.get("/search")
async def search(db: DB, c: AnyCaller, q: str = Query(min_length=2, max_length=100),
                 room_id: int | None = None, before: int | None = None):
    """Тексты зашифрованы, поэтому расшифровываем от новых к старым и сравниваем в памяти.

    Линейный просмотр; станет медленно на сотнях тысяч сообщений — слепой индекс."""
    if room_id is not None:
        await access(db, room_id, c)
        scope = [room_id]
    elif c.anon:
        raise ApiError("forbidden", 403)
    else:
        scope = list(await db.scalars(select(Member.room_id).where(
            Member.login == c.login, Member.role != "invited")))
    needle, found, cursor = q.casefold(), [], before
    while len(found) <= SEARCH_PAGE:
        page = select(Message).where(Message.room_id.in_(scope)).order_by(Message.id.desc()).limit(500)
        rows = list(await db.scalars(page if cursor is None else page.where(Message.id < cursor)))
        found += [m for m in rows if needle in (m.text or "").casefold()
                  or any(needle in a["name"].casefold() for a in m.attachments)]
        if len(rows) < 500:
            break
        cursor = rows[-1].id
        await asyncio.sleep(0)
    page = found[:SEARCH_PAGE]
    return {"messages": await dump(db, page, c.login),
            "next_before": page[-1].id if len(found) > SEARCH_PAGE else None}

