"""Тесты ходят в настоящий uvicorn по HTTP и WebSocket — так же, как клиенты."""
import asyncio
import json
import os
import socket
import sys
import tempfile
import threading
import time
from pathlib import Path

os.environ["DATABASE_URL"] = os.environ["TEST_DATABASE_URL"]  # никогда не рабочая база
os.environ["MYS_DATA"] = tempfile.mkdtemp(prefix="mys-test-")
os.environ["MYS_INSECURE_COOKIES"] = "1"
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import httpx  # noqa: E402
import pytest  # noqa: E402
import uvicorn  # noqa: E402
from websockets.sync.client import connect  # noqa: E402

from mys_server import auth, models  # noqa: E402
from mys_server.db import engine  # noqa: E402
from mys_server.main import app  # noqa: E402


async def _reset():
    async with engine.begin() as c:
        await c.run_sync(models.Base.metadata.drop_all)
        await c.run_sync(models.Base.metadata.create_all)
    await engine.dispose()


@pytest.fixture(scope="session")
def base():
    asyncio.run(_reset())
    auth.register_limit.limit = 10_000
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    server = uvicorn.Server(uvicorn.Config(app, port=port, log_level="warning"))
    t = threading.Thread(target=server.run, daemon=True)
    t.start()
    while not server.started:
        assert t.is_alive(), "сервер не запустился"
        time.sleep(0.05)
    yield f"127.0.0.1:{port}"
    server.should_exit = True
    t.join(5)


class Client(httpx.Client):
    def __init__(self, base, login=None):
        super().__init__(base_url=f"http://{base}/api", timeout=20)
        self.host, self.login, self.token = base, login, None
        if login:
            r = self.post("/auth/register", json={"username": login, "password": "secret"})
            assert r.status_code == 201, r.text
            self.token = r.json()["token"]
            self.headers["Authorization"] = f"Bearer {self.token}"

    def ok(self, method, url, status=200, **kw):
        r = self.request(method, url, **kw)
        assert r.status_code == status, (r.status_code, r.text)
        return r.json() if r.content else None

    def err(self, method, url, **kw):
        r = self.request(method, url, **kw)
        assert r.status_code >= 400, r.text
        return r.status_code, r.json()["error"]

    def room(self, *others, name="Комната"):
        room = self.ok("POST", "/rooms", 201, json={"name": name})
        for o in others:
            o.ok("POST", "/rooms/join", json={"code": room["code"]})
        return room["id"]

    def dialog(self, other):
        rid = self.ok("POST", "/dialogs", 201, json={"login": other.login})["id"]
        other.ok("POST", f"/rooms/{rid}/dialog", json={"action": "accept"})
        return rid

    def say(self, rid, body="", **kw):
        return self.ok("POST", "/messages", json={"room_id": rid, "body": body, **kw})

    def upload(self, rid, name, data, **options):
        u = self.ok("POST", f"/rooms/{rid}/uploads", 201, json={"name": name, "size": len(data), **options})
        offset = 0
        while offset < len(data):
            part = data[offset:offset + u["chunk"]]
            offset = self.ok("PUT", f"/uploads/{u['id']}", params={"offset": offset}, content=part)["offset"]
        return self.ok("POST", f"/uploads/{u['id']}/finish")

    def ws(self):
        sock = connect(f"ws://{self.host}/ws")
        sock.send(json.dumps({"type": "auth", "token": self.token}))
        assert json.loads(sock.recv(5)) == {"type": "ready"}
        return sock


def wait(sock, kind):
    """Дождаться кадра нужного типа."""
    while True:
        e = json.loads(sock.recv(5))
        if e["type"] == kind:
            return e


_n = 0


@pytest.fixture
def user(base):
    made = []

    def make():
        global _n
        _n += 1
        made.append(Client(base, f"user{_n}"))
        return made[-1]
    yield make
    for c in made:
        c.close()
