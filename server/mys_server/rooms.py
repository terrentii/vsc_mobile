"""Комнаты и диалоги: доступ, состав, настройки, аватарки, прочтение, присутствие.

Правила диалогов те же, что на старом сервере.
"""
import asyncio
import random
import shutil
import time
import unicodedata
import uuid

from fastapi import APIRouter, Request, Response, UploadFile
from fastapi.responses import FileResponse
from pydantic import BaseModel
from sqlalchemy import and_, func, or_, select

from . import config, media
from .auth import ANON_RE, AnyCaller, Caller, Limiter, MaybeCaller, UserCaller, client_ip, create_anon
from .db import DB, ApiError, Session
from .hub import hub
from .models import Member, Message, Room, User, utcnow

MAX_TITLE = 64
AVATAR_MAX = 5 * 1024 * 1024
TYPING_MIN_GAP = 2.0
PEER_REV = 1_000_000  # номера фото собеседника не должны совпасть с номерами картинок самой комнаты
invite_limit = Limiter(20, 86400)
join_limit = Limiter(30, 600)  # промахи: код из десяти цифр, перебирать его нельзя давать


# Доступ и состав

async def member_of(db, room_id: int, login: str) -> Member | None:
    return await db.scalar(select(Member).where(Member.room_id == room_id, Member.login == login))


async def members(db, room_id: int) -> list[Member]:
    return list(await db.scalars(select(Member).where(Member.room_id == room_id).order_by(Member.id)))


async def access(db, room_id: int, c: Caller, write: bool = False) -> tuple[Room, Member | None]:
    """Комната, если вызывающему в неё можно: участник, а аноним — в любую открытую."""
    room = await db.get(Room, room_id)
    if room is None:
        raise ApiError("not_found", 404)
    me = None if c.anon else await member_of(db, room_id, c.login)
    if me is None and not (c.anon and room.is_open and not room.personal_login):
        raise ApiError("forbidden", 403)
    if write and await has_invited(db, room_id):
        raise ApiError("pending_invite", 403)  # писать можно после принятия приглашения
    return room, me


async def has_invited(db, room_id: int) -> bool:
    return await db.scalar(select(Member.id).where(
        Member.room_id == room_id, Member.role == "invited").limit(1)) is not None


async def new_code(db) -> str:
    while True:
        code = "".join(random.SystemRandom().choices("0123456789", k=10))
        if not await db.scalar(select(Room.id).where(Room.code == code)):
            return code


async def ensure_personal(db, login: str) -> None:
    """Личная комната «Избранное» — у каждого пользователя."""
    if await db.scalar(select(Room.id).where(Room.personal_login == login)):
        return
    room = Room(code=await new_code(db), name="Избранное", is_open=False, creator_login=login, personal_login=login)
    db.add(room)
    await db.flush()
    db.add(Member(room_id=room.id, login=login, role="godfather"))


async def last_id(db, room_id: int) -> int | None:
    return await db.scalar(select(func.max(Message.id)).where(Message.room_id == room_id))


async def membership_changed(db, room: Room) -> None:
    """Состав изменился: предложение сгорает, диалог без пары выключается. До commit."""
    await db.flush()
    room.dialog_proposed_by = None
    if room.is_dialog and len(await members(db, room.id)) != 2:
        room.is_dialog = False


# Комната глазами пользователя

def snippet(m: Message) -> str:
    """Одна строка о сообщении: для цитаты и списка бесед."""
    if m.text:
        return m.text[:60]
    kinds = [a["kind"] for a in m.attachments or []]
    if len(kinds) > 1:
        return f"Альбом, {len(kinds)}"
    if not kinds:
        return ""
    return {"image": "Изображение", "gif": "GIF", "voice": "Голосовое сообщение",
            "video": "Видео"}.get(kinds[0]) or m.attachments[0]["name"]


async def views(db, rooms: list[Room], login: str) -> list[dict]:
    """Описания комнат одним набором запросов (а не по нескольку на каждую)."""
    ids = [r.id for r in rooms]
    if not ids:
        return []
    by_room: dict[int, list[Member]] = {i: [] for i in ids}
    for m in await db.scalars(select(Member).where(Member.room_id.in_(ids)).order_by(Member.id)):
        by_room[m.room_id].append(m)
    newest = select(func.max(Message.id)).where(Message.room_id.in_(ids)).group_by(Message.room_id)
    last = {m.room_id: m for m in await db.scalars(select(Message).where(Message.id.in_(newest)))}
    unread = dict((await db.execute(
        select(Message.room_id, func.count()).join(
            Member, and_(Member.room_id == Message.room_id, Member.login == login))
        .where(Message.room_id.in_(ids), Message.author != login,
               Message.id > func.coalesce(Member.last_read, 0))
        .group_by(Message.room_id))).all())
    logins = {m.login for ms in by_room.values() for m in ms}
    users = {u.login: u for u in await db.scalars(select(User).where(User.login.in_(logins)))}

    def shown(m: Member | None) -> str | None:
        return m and ((u := users.get(m.login)) and u.name or m.login)

    out = []
    for room in rooms:
        ms = by_room[room.id]
        me = next((m for m in ms if m.login == login), None)
        others = [m for m in ms if m.login != login]
        peer = others[0] if len(ms) == 2 and len(others) == 1 and not room.personal_login else None
        pending = any(m.role == "invited" for m in ms)
        if room.is_dialog:
            title = (me and me.title) or shown(peer)
            rev = me.avatar_rev if me and me.avatar else 0
        else:  # приглашение без названия — показываем того, кто на другом конце
            title = room.name or (shown(peer) if room.dialog_proposed_by and pending else None)
            rev = room.avatar_rev if room.avatar else 0
        peer_user = users.get(peer.login) if room.is_dialog and peer else None
        own_avatar = rev > 0
        # Своей картинки у диалога нет — показываем фото собеседника (его видят и старые приложения)
        if not rev and peer and (room.is_dialog or pending) and (u := users.get(peer.login)) and u.avatar:
            rev = PEER_REV + u.avatar_rev
        msg = last.get(room.id)
        out.append({
            "id": room.id, "code": room.code, "name": room.name or None,
            "is_direct": room.personal_login is not None,
            "updated_at": (msg.created_at if msg else room.created_at).isoformat(),
            "is_open": room.is_open, "is_dialog": room.is_dialog,
            "dialog_proposed_by": room.dialog_proposed_by, "pending_invite": pending,
            "role": me.role if me else None, "creator": room.creator_login, "title": title or None, "avatar_rev": rev,
            "own_avatar": own_avatar,
            "avatars": {m.login: u.avatar_rev for m in ms if (u := users.get(m.login)) and u.avatar},
            "names": {m.login: u.name for m in ms if (u := users.get(m.login)) and u.name},
            "peer": peer.login if peer else None,
            "peer_read": peer.last_read if peer_user and peer_user.share_read else None,
            "peer_online": hub.online[peer.login] > 0 if peer_user and peer_user.share_online else None,
            "members": len(ms),
            "unread": unread.get(room.id, 0), "last_read": me.last_read if me else None,
            "pinned": bool(me and me.pinned_at), "archived": bool(me and me.archived_at),
            "last_message": {"id": msg.id, "sender": msg.author, "body": snippet(msg)} if msg else None,
        })
    return out


async def view(db, room: Room, login: str) -> dict:
    return (await views(db, [room], login))[0]


# API: список, создание, вход

router = APIRouter(prefix="/api", tags=["комнаты"])


class RoomIn(BaseModel):
    name: str | None = None


class JoinIn(BaseModel):
    code: str | int = ""


class LoginIn(BaseModel):
    login: str | None = None


class RoomPatch(BaseModel):
    name: str | None = None
    is_open: bool | None = None


class MePatch(BaseModel):
    title: str | None = None
    pinned: bool | None = None
    archived: bool | None = None


class ActionIn(BaseModel):
    action: str = ""


class ReadIn(BaseModel):
    message_id: int | None = None


class MeIn(BaseModel):
    name: str | None = None
    share_read: bool | None = None
    share_online: bool | None = None


@router.get("/rooms")
async def list_rooms(db: DB, c: AnyCaller):
    rooms = [] if c.anon else list(await db.scalars(
        select(Room).join(Member, Member.room_id == Room.id).where(Member.login == c.login).order_by(Room.id)))
    return {"rooms": await views(db, rooms, c.login)}


@router.post("/rooms", status_code=201)
async def create_room(d: RoomIn, db: DB, c: UserCaller):
    room = Room(code=await new_code(db), name=(d.name or "").strip()[:MAX_TITLE], creator_login=c.login)
    db.add(room)
    await db.flush()
    db.add(Member(room_id=room.id, login=c.login, role="godfather"))
    await db.commit()
    hub.subscribe(c.login, room.id)
    return await view(db, room, c.login)


@router.post("/rooms/join")
async def join_room(d: JoinIn, request: Request, response: Response, db: DB, c: MaybeCaller):
    """Войти по коду. Гость без аккаунта получает здесь свой номер AnonN."""
    if c is None and request.headers.get("authorization"):
        raise ApiError("unauthorized", 401)
    code = str(d.code).strip()
    if len(code) != 10 or not code.isascii() or not code.isdigit():
        raise ApiError("bad_request", 400)
    join_limit.take(client_ip(request))
    room = await db.scalar(select(Room).where(Room.code == code))
    if room is None:
        raise ApiError("not_found", 404)
    join_limit.refund(client_ip(request))
    me = await member_of(db, room.id, c.login) if c and not c.anon else None
    if me is None and (not room.is_open or room.personal_login):
        raise ApiError("forbidden", 403)
    if c is None:
        c = await create_anon(db, request, response)
    if me is None and not c.anon:
        db.add(Member(room_id=room.id, login=c.login, role="visitor", last_read=await last_id(db, room.id)))
        await membership_changed(db, room)  # третий участник — предложение диалога сгорает
        await db.commit()
        hub.emit(room.id, "room_updated")
    if not c.anon:
        hub.subscribe(c.login, room.id)
    return await view(db, room, c.login)


@router.get("/rooms/{room_id}")
async def get_room(room_id: int, db: DB, c: AnyCaller):
    room, _ = await access(db, room_id, c)
    out = await view(db, room, c.login)
    out["member_list"] = [{"login": m.login, "role": m.role} for m in await members(db, room.id)]
    return out


# Настройки и состав

async def _owned(db, room_id: int, c: Caller) -> Room:
    room, _ = await access(db, room_id, c)
    if room.creator_login != c.login:
        raise ApiError("forbidden", 403)
    return room


@router.patch("/rooms/{room_id}")
async def update_room(room_id: int, d: RoomPatch, db: DB, c: UserCaller):
    room = await _owned(db, room_id, c)
    if room.is_dialog and d.is_open is not None:
        raise ApiError("dialog")
    if room.personal_login and d.is_open:
        raise ApiError("forbidden", 403)
    if d.name is not None:
        room.name = d.name.strip()[:MAX_TITLE]
    if d.is_open is not None:
        room.is_open = d.is_open
    await db.commit()
    hub.emit(room.id, "room_updated")
    if not room.is_open:
        hub.drop_anons(room.id)
    return await view(db, room, c.login)


@router.delete("/rooms/{room_id}", status_code=204)
async def remove_room(room_id: int, db: DB, c: UserCaller):
    room = await _owned(db, room_id, c)
    if room.personal_login:
        raise ApiError("forbidden", 403)
    await delete_room(db, room)


async def delete_room(db, room: Room) -> None:
    room_id, code = room.id, room.code
    await db.delete(room)  # сообщения, участники, файлы — ON DELETE CASCADE
    await db.commit()
    hub.emit(room_id, "room_removed")
    for c in list(hub.subs.pop(room_id, ())):
        c.rooms.discard(room_id)
    await asyncio.to_thread(shutil.rmtree, config.ROOMS / code, ignore_errors=True)


@router.post("/rooms/{room_id}/members")
async def add_member(room_id: int, d: LoginIn, db: DB, c: UserCaller):
    room = await _owned(db, room_id, c)
    if room.is_dialog:
        raise ApiError("dialog")
    if room.personal_login:
        raise ApiError("forbidden", 403)
    login = (d.login or "").strip()
    if not await db.scalar(select(User.id).where(User.login == login)):
        raise ApiError("user_not_found", 404)
    if await member_of(db, room.id, login) is None:
        db.add(Member(room_id=room.id, login=login, role="member", last_read=await last_id(db, room.id)))
        await membership_changed(db, room)
        await db.commit()
        hub.subscribe(login, room.id)
        hub.emit(room.id, "room_updated")
    return await view(db, room, c.login)


async def _drop_member(db, room: Room, m: Member) -> None:
    login = m.login
    await db.delete(m)
    await membership_changed(db, room)
    await db.commit()
    hub.emit(room.id, "room_updated")
    hub.unsubscribe(login, room.id)


@router.delete("/rooms/{room_id}/members/{login}")
async def remove_member(room_id: int, login: str, db: DB, c: UserCaller):
    room = await _owned(db, room_id, c)
    if room.is_dialog:
        raise ApiError("dialog")
    if login == c.login:
        raise ApiError("self", 400)
    m = await member_of(db, room.id, login)
    if m is None:
        raise ApiError("not_member", 404)
    await _drop_member(db, room, m)
    return await view(db, room, c.login)


@router.post("/rooms/{room_id}/leave", status_code=204)
async def leave(room_id: int, db: DB, c: UserCaller):
    room, me = await access(db, room_id, c)
    if room.creator_login == c.login:
        raise ApiError("creator")
    await _drop_member(db, room, me)


@router.patch("/rooms/{room_id}/me")
async def update_me_in_room(room_id: int, d: MePatch, db: DB, c: UserCaller):
    """Личное для вызывающего: закрепить чат, убрать в архив, своё название диалога."""
    room, me = await access(db, room_id, c)
    if d.pinned is not None:
        me.pinned_at = utcnow() if d.pinned else None
        if d.pinned:
            me.archived_at = None
    if d.archived is not None:
        me.archived_at = utcnow() if d.archived else None
        if d.archived:
            me.pinned_at = None
    if "title" in d.model_fields_set or d.pinned is None and d.archived is None:
        if not room.is_dialog:
            raise ApiError("not_dialog")
        me.title = (d.title or "").strip()[:MAX_TITLE] or None
    await db.commit()
    hub.emit(room.id, "room_updated", to=c.login)  # остальные устройства этого же человека
    return await view(db, room, c.login)


# Диалоги

def _accept(room: Room, ms: list[Member]) -> None:
    room.is_dialog, room.is_open, room.dialog_proposed_by = True, False, None
    for m in ms:
        if m.role == "invited":
            m.role = "member"


@router.post("/rooms/{room_id}/dialog")
async def dialog_action(room_id: int, d: ActionIn, db: DB, c: UserCaller):
    room, _ = await access(db, room_id, c)
    ms = await members(db, room.id)
    invited = next((m for m in ms if m.role == "invited"), None)
    proposed = room.dialog_proposed_by
    if d.action == "propose":
        if room.is_dialog:
            raise ApiError("already_dialog")
        if room.personal_login or len(ms) != 2 or invited:
            raise ApiError("not_eligible")
        if proposed and proposed != c.login:
            _accept(room, ms)  # встречное предложение — согласие
        else:
            room.dialog_proposed_by = c.login
    elif d.action == "accept":
        if not proposed or proposed == c.login:
            raise ApiError("no_proposal")
        if room.personal_login or len(ms) != 2:
            raise ApiError("not_eligible")
        _accept(room, ms)
    elif d.action == "decline":
        if not proposed:
            raise ApiError("no_proposal")
        room.dialog_proposed_by = None
        if invited is not None:
            if await last_id(db, room.id) is None:
                await delete_room(db, room)
                return {"deleted": True}
            await db.delete(invited)
            hub.unsubscribe(invited.login, room.id)
    elif d.action == "disable":
        if not room.is_dialog:
            raise ApiError("not_dialog")
        room.is_dialog = False
    else:
        raise ApiError("bad_request", 400)
    await db.commit()
    hub.emit(room.id, "room_updated")
    if not room.is_open:
        hub.drop_anons(room.id)
    return await view(db, room, c.login)


@router.post("/dialogs", status_code=201)
async def invite(d: LoginIn, response: Response, db: DB, c: UserCaller):
    """«Написать пользователю». Уже есть диалог или приглашение — вернётся он (200)."""
    login = (d.login or "").strip()
    if login == c.login:
        raise ApiError("self", 400)
    if not await db.scalar(select(User.id).where(User.login == login)):
        raise ApiError("user_not_found", 404)
    mine = select(Member.room_id).where(Member.login == c.login)
    theirs = select(Member.room_id).where(Member.login == login)
    pending = select(Member.room_id).where(Member.role == "invited")
    for room in await db.scalars(select(Room).where(
            Room.id.in_(mine), Room.id.in_(theirs), or_(Room.is_dialog, Room.id.in_(pending)))):
        if len(await members(db, room.id)) == 2:
            response.status_code = 200
            return await view(db, room, c.login)
    invite_limit.take(c.login)
    room = Room(code=await new_code(db), is_open=False, creator_login=c.login, dialog_proposed_by=c.login)
    db.add(room)
    await db.flush()
    db.add_all([Member(room_id=room.id, login=c.login, role="godfather"),
                Member(room_id=room.id, login=login, role="invited")])
    await db.commit()
    hub.subscribe(c.login, room.id)
    hub.subscribe(login, room.id)
    hub.emit(room.id, "room_updated")
    return await view(db, room, c.login)


# Аватарки

async def _avatar_owner(db, room_id: int, c: Caller) -> tuple[Room, Room | Member]:
    """В диалоге аватарка у каждого своя, в комнате — общая, меняет создатель."""
    room, me = await access(db, room_id, c)
    if room.is_dialog:
        return room, me
    if room.creator_login != c.login:
        raise ApiError("forbidden", 403)
    return room, room


async def _set_avatar(db, room: Room, owner, name: str | None) -> None:
    folder = media.room_dir(room, "avatars")
    if owner.avatar:
        (folder / owner.avatar).unlink(missing_ok=True)
    owner.avatar = name
    owner.avatar_rev += 1
    await db.commit()
    if owner is room:
        hub.emit(room.id, "room_updated")


async def _save_png(file: UploadFile | None, folder) -> str:
    if file is None:
        raise ApiError("bad_request", 400)
    data = await file.read(AVATAR_MAX + 1)
    if len(data) > AVATAR_MAX:
        raise ApiError("too_large", 413)
    async with media.heavy:
        png = await asyncio.to_thread(media.png_square, data)
    name = uuid.uuid4().hex + ".png"
    folder.mkdir(parents=True, exist_ok=True)
    (folder / name).write_bytes(png)
    return name


@router.put("/rooms/{room_id}/avatar")
async def put_avatar(room_id: int, db: DB, c: UserCaller, file: UploadFile | None = None):
    room, owner = await _avatar_owner(db, room_id, c)
    await _set_avatar(db, room, owner, await _save_png(file, media.room_dir(room, "avatars")))
    return await view(db, room, c.login)


@router.delete("/rooms/{room_id}/avatar")
async def drop_avatar(room_id: int, db: DB, c: UserCaller):
    room, owner = await _avatar_owner(db, room_id, c)
    await _set_avatar(db, room, owner, None)
    return await view(db, room, c.login)


@router.get("/rooms/{room_id}/avatar")
async def get_avatar(room_id: int, db: DB, c: AnyCaller, rev: int | None = None):
    room, me = await access(db, room_id, c)
    owner = me if room.is_dialog else room
    path = config.ROOMS / room.code / "avatars" / owner.avatar if owner.avatar else None
    if path is None and (room.is_dialog or await has_invited(db, room.id)):
        peer = await db.scalar(select(User).join(Member, Member.login == User.login).where(
            Member.room_id == room.id, User.login != c.login))
        path = config.AVATARS / peer.avatar if peer and peer.avatar else None
    return _avatar_file(path, rev)


def _avatar_file(path, rev: int | None) -> FileResponse:
    if path is None or not path.is_file():
        raise ApiError("not_found", 404)
    cache = "private, max-age=31536000, immutable" if rev else "no-cache"  # с rev адрес уникален
    return FileResponse(path, media_type="image/png",
                        headers={"X-Content-Type-Options": "nosniff", "Cache-Control": cache})


async def _profile_changed(db, login: str) -> None:
    for room_id in await db.scalars(select(Member.room_id).where(Member.login == login)):
        hub.emit(room_id, "room_updated")


async def _clean_name(db, raw: str, login: str) -> str | None:
    """Имя без невидимых знаков: ими подделывают чужие имена и ломают направление текста."""
    name = " ".join("".join(" " if ch.isspace() else ch for ch in unicodedata.normalize("NFC", raw)
                            if ch.isspace() or unicodedata.category(ch)[0] != "C").split())
    if not name or name == login:
        return None
    if len(name) > 32:
        raise ApiError("too_long", 400)
    if ANON_RE.fullmatch(name) or await db.scalar(
            select(User.id).where(func.lower(User.login) == name.lower(), User.login != login).limit(1)):
        raise ApiError("name_taken", 409)  # совпадать с именами можно, с чужим логином нельзя
    return name


async def _set_my_avatar(db, login: str, name: str | None) -> dict:
    u = await db.scalar(select(User).where(User.login == login))
    old, u.avatar = u.avatar, name
    u.avatar_rev += 1
    await db.commit()
    if old:
        (config.AVATARS / old).unlink(missing_ok=True)
    await _profile_changed(db, login)
    return _me(u)


@router.put("/me/avatar")
async def put_my_avatar(db: DB, c: UserCaller, file: UploadFile | None = None):
    """Фото профиля: его видят во всех чатах пользователя."""
    return await _set_my_avatar(db, c.login, await _save_png(file, config.AVATARS))


@router.delete("/me/avatar")
async def drop_my_avatar(db: DB, c: UserCaller):
    return await _set_my_avatar(db, c.login, None)


@router.get("/users/{login}/avatar")
async def user_avatar(login: str, db: DB, c: AnyCaller, rev: int | None = None):
    """Фото видно только тем, с кем есть общий чат (гостю — участникам открытых комнат)."""
    if login != c.login:
        if c.anon:
            common = Room.is_open & Room.personal_login.is_(None)
        else:
            common = Room.id.in_(select(Member.room_id).where(Member.login == c.login))
        if not await db.scalar(select(Member.id).join(Room, Room.id == Member.room_id)
                               .where(Member.login == login, common).limit(1)):
            raise ApiError("not_found", 404)
    u = await db.scalar(select(User).where(User.login == login))
    return _avatar_file(config.AVATARS / u.avatar if u and u.avatar else None, rev)


# Прочтение, «печатает», присутствие

@router.post("/rooms/{room_id}/read", status_code=204)
async def mark_read(room_id: int, d: ReadIn, db: DB, c: UserCaller):
    """Прочитано до ``message_id`` включительно; без него — всё."""
    room, me = await access(db, room_id, c)
    target = d.message_id
    if target is None:
        target = await last_id(db, room.id)
    else:
        m = await db.get(Message, target)
        if m is None or m.room_id != room.id:
            raise ApiError("not_found", 404)
    if target is None or (me.last_read or 0) >= target:
        return
    me.last_read = target
    await db.commit()
    if room.is_dialog and await db.scalar(select(User.share_read).where(User.login == c.login)):
        hub.emit(room.id, "read", login=c.login, message_id=target)


_typing_at: dict[tuple[int, str], float] = {}


async def typing(db, room_id: int, login: str) -> None:
    room = await db.get(Room, room_id)
    if room is None or not room.is_dialog or await member_of(db, room_id, login) is None:
        return
    now = time.monotonic()
    if now - _typing_at.get((room_id, login), float("-inf")) >= TYPING_MIN_GAP:
        _typing_at[room_id, login] = now
        hub.emit(room_id, "typing", skip=login, login=login)


async def presence(login: str, online: bool, force: bool = False) -> None:
    async with Session() as db:
        if not force and not await db.scalar(select(User.share_online).where(User.login == login)):
            return
        for room_id in await db.scalars(select(Room.id).join(Member, Member.room_id == Room.id)
                                        .where(Room.is_dialog, Member.login == login)):
            hub.emit(room_id, "presence", login=login, online=online)


def _me(u: User) -> dict:
    return {"login": u.login, "name": u.name, "share_read": u.share_read, "share_online": u.share_online,
            "avatar_rev": u.avatar_rev if u.avatar else 0}


@router.get("/me")
async def me(db: DB, c: UserCaller):
    return _me(await db.scalar(select(User).where(User.login == c.login)))


@router.patch("/me")
async def update_me(d: MeIn, db: DB, c: UserCaller):
    u = await db.scalar(select(User).where(User.login == c.login))
    was = u.share_online
    if d.share_read is not None:
        u.share_read = d.share_read
    if d.share_online is not None:
        u.share_online = d.share_online
    if d.name is not None:
        u.name = await _clean_name(db, d.name, u.login)
    await db.commit()
    if d.name is not None:
        await _profile_changed(db, u.login)
    if was != u.share_online and hub.online[c.login]:
        await presence(c.login, u.share_online, force=True)  # скрыл — для собеседника «не в сети»
    return _me(u)

