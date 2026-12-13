"""Живые соединения /ws: подписки на комнаты, рассылка, присутствие.

Состояние в памяти одного процесса — для двадцати человек достаточно;
понадобится несколько воркеров — переносить рассылку на LISTEN/NOTIFY PostgreSQL.
"""
import asyncio
import json
from collections import Counter, defaultdict

from fastapi import WebSocket


class Conn:
    def __init__(self, ws: WebSocket, login: str, anon: bool):
        self.ws, self.login, self.anon = ws, login, anon
        self.rooms: set[int] = set()
        self.active = False  # на экран сейчас смотрят
        self.queue: asyncio.Queue[str | None] = asyncio.Queue(maxsize=1000)

    def push(self, frame: str | None) -> None:
        try:
            self.queue.put_nowait(frame)
        except asyncio.QueueFull:  # клиент не читает: рвём, он переподключится и дозагрузит
            while not self.queue.empty():
                self.queue.get_nowait()
            self.queue.put_nowait(None)

    async def writer(self) -> None:
        try:
            while (frame := await self.queue.get()) is not None:
                await self.ws.send_text(frame)
            await self.ws.close(1013)
        except Exception:
            pass  # соединение умерло — читающая сторона /ws сама снимет подписки


class Hub:
    def __init__(self):
        self.conns: set[Conn] = set()
        self.subs: dict[int, set[Conn]] = defaultdict(set)
        self.online: Counter[str] = Counter()  # сколько устройств, на которые сейчас смотрят

    def add(self, conn: Conn, rooms) -> None:
        self.conns.add(conn)
        for room_id in rooms:
            self.watch(conn, room_id)

    def remove(self, conn: Conn) -> None:
        self.conns.discard(conn)
        for room_id in conn.rooms:
            self.subs[room_id].discard(conn)

    def watch(self, conn: Conn, room_id: int) -> None:
        conn.rooms.add(room_id)
        self.subs[room_id].add(conn)

    def _drop(self, conn: Conn, room_id: int) -> None:
        conn.rooms.discard(room_id)
        self.subs[room_id].discard(conn)

    def subscribe(self, login: str, room_id: int) -> None:
        for c in self.conns:
            if c.login == login:
                self.watch(c, room_id)

    def unsubscribe(self, login: str, room_id: int) -> None:
        for c in list(self.subs[room_id]):
            if c.login == login:
                self._drop(c, room_id)

    def kick(self, login: str) -> None:
        """Разорвать все соединения: у кого вход ещё действует, переподключатся сами."""
        for c in self.conns:
            if c.login == login:
                c.push(None)

    def drop_anons(self, room_id: int) -> None:
        for c in list(self.subs[room_id]):
            if c.anon:
                self._drop(c, room_id)

    def emit(self, room_id: int, kind: str, to: str | None = None, skip: str | None = None, **data) -> None:
        """Кадр всем подписчикам комнаты, только устройствам ``to`` или всем, кроме устройств ``skip``. Вызывать после commit."""
        frame = json.dumps({"room_id": room_id, "type": kind, **data}, ensure_ascii=False)
        for c in list(self.subs.get(room_id, ())):
            if (to is None or c.login == to) and (skip is None or c.login != skip):
                c.push(frame)


hub = Hub()
