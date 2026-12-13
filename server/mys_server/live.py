"""WebSocket: /ws (события «Центра»), /p2p (рандеву и слепой relay), /mesh (публичный узел)."""
import asyncio
import json
import sys
from dataclasses import dataclass
from urllib.parse import urlsplit

from fastapi import APIRouter, WebSocket, WebSocketDisconnect
from sqlalchemy import select

from . import config
from .auth import Caller, identify, login_by_token
from .db import ApiError, Session
from .hub import Conn, hub
from .models import Member
from .rooms import access, presence, typing

router = APIRouter()


# /ws

def _same_origin(ws: WebSocket) -> bool:
    """Кука приложена браузером — значит, страница обязана быть нашей."""
    origin = ws.headers.get("origin")
    return bool(origin) and urlsplit(origin).netloc == ws.headers.get("host")


async def _who(ws: WebSocket, frame: dict) -> Caller | None:
    async with Session() as db:
        if token := frame.get("token"):
            login = await login_by_token(db, str(token))
            return Caller(login, False) if login else None
        return await identify(ws, db) if _same_origin(ws) else None


async def _look(conn: Conn, on: bool) -> None:
    """«В сети» — это когда смотрят на экран: приложение держит соединение и в фоне."""
    if conn.anon or conn.active == on:
        return
    conn.active = on
    was = hub.online[conn.login] > 0
    hub.online[conn.login] += 1 if on else -1
    now = hub.online[conn.login] > 0
    if not now:
        del hub.online[conn.login]
    if was != now:
        await presence(conn.login, now)


@router.websocket("/ws")
async def events(ws: WebSocket):
    """Первый кадр ``{"type":"auth","token":…}`` (веб — без токена, по куке) → ``ready`` → события."""
    await ws.accept()
    try:
        first = json.loads(await asyncio.wait_for(ws.receive_text(), 60))
    except WebSocketDisconnect:
        return
    except (ValueError, KeyError, TimeoutError):
        await ws.send_json({"type": "error", "code": "bad_request"})
        return await ws.close()
    c = await _who(ws, first) if isinstance(first, dict) and first.get("type") == "auth" else None
    if c is None:
        await ws.send_json({"type": "error", "code": "unauthorized"})
        return await ws.close()

    conn = Conn(ws, c.login, c.anon)
    conn.push('{"type": "ready"}')
    async with Session() as db:
        rooms = [] if c.anon else await db.scalars(select(Member.room_id).where(Member.login == c.login))
        hub.add(conn, rooms)
    writer = asyncio.create_task(conn.writer())
    try:
        while True:
            try:
                frame = json.loads(await ws.receive_text())
                kind = frame.get("type")
                room_id = 0 if kind == "active" else int(frame.get("room_id"))
            except (ValueError, TypeError, AttributeError, KeyError):
                continue  # незнакомый кадр — не повод рвать соединение
            if kind == "active":
                await _look(conn, frame.get("on") is True)
                continue
            async with Session() as db:
                if kind == "typing":
                    await typing(db, room_id, c.login)
                elif kind == "watch":  # аноним не участник: подписывается на открытую комнату сам
                    try:
                        await access(db, room_id, c)
                        hub.watch(conn, room_id)
                    except ApiError:
                        pass
    except WebSocketDisconnect:
        pass
    finally:
        writer.cancel()
        hub.remove(conn)
        await _look(conn, False)


# /p2p: сервер видит только room_id и шифротекст, ничего не хранит

HELLO, PAIR, RELAY, PEER_LEFT = 1, 2, 5, 9
HEADER = 6


def frame(kind: int, payload: bytes = b"") -> bytes:
    return bytes([kind, 0]) + len(payload).to_bytes(4, "big") + payload


def frame_type(buf: bytes) -> int | None:
    if len(buf) < HEADER or len(buf) < HEADER + int.from_bytes(buf[2:6], "big"):
        return None
    return buf[0]


def parse_hello(buf: bytes) -> tuple[bytes, bytes]:
    """(room_id, кандидаты как есть): ``u16 len | room_id | u8 count | кандидаты…``."""
    body = buf[HEADER:HEADER + int.from_bytes(buf[2:6], "big")]
    n = int.from_bytes(body[:2], "big")
    if n == 0 or len(body) < 2 + n + 1:
        raise ValueError("битый HELLO")
    return body[2:2 + n], body[2 + n:]


@dataclass(eq=False)
class Peer:
    ws: WebSocket
    role: int            # 0 — INITIATOR (вошёл первым), 1 — RESPONDER
    candidates: bytes


p2p_rooms: dict[bytes, list[Peer]] = {}


async def _send(peer: Peer, data: bytes) -> None:
    try:
        await peer.ws.send_bytes(data)
    except Exception:
        pass  # пир отвалился — его собственный цикл приберёт комнату


@router.websocket("/p2p")
async def p2p(ws: WebSocket):
    await ws.accept()
    room_id = me = None
    try:
        hello = await asyncio.wait_for(ws.receive_bytes(), 60)
        if frame_type(hello) != HELLO:
            return await ws.close()
        room_id, candidates = parse_hello(hello)
        room = p2p_rooms.setdefault(room_id, [])
        if len(room) >= 2:
            return await ws.close()
        role = 1 - room[0].role if room else 0  # вернувшемуся — свободная роль
        me = Peer(ws, role, candidates)
        room.append(me)
        if len(room) == 2:
            a, b = room
            await _send(a, frame(PAIR, bytes([a.role]) + b.candidates))
            await _send(b, frame(PAIR, bytes([b.role]) + a.candidates))
        while True:
            data = await ws.receive_bytes()
            if frame_type(data) == RELAY:
                for other in room:
                    if other is not me:
                        await _send(other, data)
    except (WebSocketDisconnect, KeyError, ValueError, TimeoutError, RuntimeError):
        pass
    finally:
        if me is not None:
            room = p2p_rooms[room_id]
            room.remove(me)
            if not room:
                del p2p_rooms[room_id]
            for other in list(room):  # иначе «в сети» у собеседника зависло бы навсегда
                await _send(other, frame(PEER_LEFT))


# /mesh: узел живёт в этом же процессе, отдельный демон больше не нужен
# Код — копия из vsc_desktop; переедет на общий пакет core/, когда тот появится.

sys.path.append(str(config.ROOT / "mesh"))
try:
    from mys_mesh.node import MeshConfig, MeshNode
    from mys_mesh.wire import MAX_FRAME, Wire, WireClosed

    class _WsWire(Wire):
        def __init__(self, ws: WebSocket):
            self.ws = ws

        async def send(self, data: bytes) -> None:
            try:
                await self.ws.send_bytes(data)
            except Exception as e:
                raise WireClosed("ws закрыт") from e

        async def recv(self) -> bytes:
            try:
                data = await self.ws.receive_bytes()
            except Exception as e:
                raise WireClosed("ws закрыт") from e
            if len(data) > MAX_FRAME:
                raise WireClosed("кадр больше MAX_FRAME")
            return data

        async def close(self) -> None:
            try:
                await self.ws.close()
            except Exception:
                pass

    _node: MeshNode | None = None

    @router.websocket("/mesh")
    async def mesh(ws: WebSocket):
        global _node
        await ws.accept()
        if _node is None:
            _node = MeshNode(MeshConfig(relay=True, public_url=config.MESH_PUBLIC_URL))
        wire = _WsWire(ws)
        try:
            await _node.serve(wire)
        except Exception:
            pass  # битый или чужой линк — просто закрыт
        finally:
            await wire.close()

    MESH = True
except (ImportError, OSError, RuntimeError):  # нет libsodium — сервер работает без mesh
    MESH = False
