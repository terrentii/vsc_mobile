import asyncio
import base64
import io
import json
import os
import time
import zipfile
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone

import asyncpg
import httpx
import pytest
from conftest import Client, wait
from PIL import Image
from websockets.exceptions import ConnectionClosed
from websockets.sync.client import connect


def jpeg(w=3000, h=2000, gps=True, orientation=None):
    exif = Image.Exif()
    exif[0x010F] = "SecretPhone"
    if orientation:
        exif[0x0112] = orientation
    out = io.BytesIO()
    Image.new("RGB", (w, h), "red").save(out, "JPEG", exif=exif)
    return out.getvalue()


# Вход

def test_auth_contract(base, user):
    a = user()
    c = Client(base)
    assert c.err("POST", "/auth/register", json={"username": a.login, "password": "secret"}) == (409, "username_taken")
    assert c.err("POST", "/auth/register", json={"username": "Anon5", "password": "secret"}) == (400, "invalid_username")
    assert c.err("POST", "/auth/register", json={"username": "okname", "password": "1"}) == (400, "weak_password")
    assert c.err("GET", "/rooms") == (401, "unauthorized")
    assert c.err("POST", "/auth/login", json="мусор") == (400, "bad_request")
    r = c.ok("POST", "/auth/login", json={"username": a.login, "password": "secret"})
    assert set(r) == {"token", "user"} and r["user"]["username"] == a.login
    rooms = a.ok("GET", "/rooms")["rooms"]
    assert [x["is_direct"] for x in rooms] == [True]  # «Избранное»
    a.ok("POST", "/auth/logout", 204)
    assert a.err("GET", "/rooms") == (401, "unauthorized")


def test_login_rate_limit(base, user):
    a = user()
    from mys_server.auth import login_limit
    try:
        for _ in range(5):
            assert a.err("POST", "/auth/login", json={"username": a.login, "password": "x"})[0] == 401
        a.ok("POST", "/auth/login", json={"username": a.login, "password": "secret"})  # удачный вход счёт не обнуляет
        with ThreadPoolExecutor(20) as pool:  # и одновременные попытки не проскакивают
            codes = list(pool.map(lambda _: httpx.post(f"http://{base}/api/auth/login", timeout=60, json={
                "username": a.login, "password": "x"}).status_code, range(20)))
        assert codes.count(401) == 5
        assert a.err("POST", "/auth/login", json={"username": a.login, "password": "secret"}) == (429, "rate_limited")
    finally:
        login_limit.hits.clear()


def test_web_cookie_and_csrf(base):
    c = Client(base)
    creds = {"username": "webuser", "password": "secret", "web": True}
    assert c.err("POST", "/auth/register", json=creds) == (403, "csrf")
    r = c.post("/auth/register", json=creds, headers={"X-MYS": "1"})
    assert r.status_code == 201 and "token" not in r.json()
    assert "httponly" in r.headers["set-cookie"].lower()
    assert c.ok("GET", "/session") == {"login": "webuser", "name": None, "anon": False, "avatar_rev": 0}
    assert c.err("POST", "/rooms", json={"name": "x"}) == (403, "csrf")
    assert c.post("/rooms", json={"name": "x"}, headers={"X-MYS": "1"}).status_code == 201
    cookie = {"Cookie": "mys_session=" + c.cookies["mys_session"]}
    for origin, first in ((f"http://{base}", "ready"), ("http://evil.example", "error")):
        with connect(f"ws://{base}/ws", origin=origin, additional_headers=cookie) as ws:
            ws.send('{"type":"auth"}')
            assert f'"{first}"' in ws.recv(5)


def test_anon(base, user):
    a = user()
    opened, closed = a.room(), a.room()
    a.ok("PATCH", f"/rooms/{closed}", json={"is_open": False})
    code = {r["id"]: r["code"] for r in a.ok("GET", "/rooms")["rooms"]}
    g = Client(base)
    g.headers["X-MYS"] = "1"
    assert g.err("POST", "/rooms/join", json={"code": code[closed]}) == (403, "forbidden")
    g.ok("POST", "/rooms/join", json={"code": code[opened]})
    me = g.ok("GET", "/session")
    assert me["anon"] and me["login"].startswith("Anon")
    assert g.say(opened, "привет")["sender"] == me["login"]
    assert g.err("GET", f"/rooms/{closed}/messages") == (403, "forbidden")
    assert g.err("POST", "/rooms", json={"name": "x"}) == (401, "unauthorized")
    a.ok("PATCH", f"/rooms/{opened}", json={"is_open": False})
    assert g.err("GET", f"/rooms/{opened}/messages") == (403, "forbidden")


# Сообщения

def test_messages_contract(user):
    a, b = user(), user()
    rid = a.room(b)
    with b.ws() as ws:
        m = a.say(rid, "первое", client_msg_id="id-1")
        e = wait(ws, "message")
        assert (e["id"], e["room_id"], e["body"], e["client_msg_id"]) == (m["id"], rid, "первое", "id-1")
        assert a.say(rid, "первое", client_msg_id="id-1")["id"] == m["id"]  # повтор не двоит
        r = b.say(rid, "ответ", reply_to=m["id"])
        assert r["reply_to"] == {"id": m["id"], "sender": a.login, "body": "первое"}
        wait(ws, "message")
        a.ok("POST", f"/messages/{m['id']}/edit", json={"body": "правка"})
        assert wait(ws, "message_edited") == {"room_id": rid, "type": "message_edited", "id": m["id"], "body": "правка"}
        assert b.err("POST", f"/messages/{m['id']}/edit", json={"body": "x"}) == (403, "forbidden")
        assert b.err("POST", f"/messages/{m['id']}/delete") == (403, "forbidden")
        a.ok("POST", f"/messages/{m['id']}/delete")
        assert wait(ws, "message_deleted")["id"] == m["id"]
    left = a.ok("GET", f"/rooms/{rid}/messages")
    assert [x["reply_to"] for x in left["messages"]] == [None] and left["next_cursor"] is None
    assert a.err("POST", "/messages", json={"room_id": rid, "body": "  "}) == (400, "empty_message")
    assert user().err("GET", f"/rooms/{rid}/messages") == (403, "forbidden")


def test_paging(user):
    a = user()
    rid = a.room()
    ids = [a.say(rid, str(i))["id"] for i in range(7)]
    got, cursor = [], None
    while True:
        page = a.ok("GET", f"/rooms/{rid}/messages", params={"limit": 3, **({"after": cursor} if cursor else {})})
        got += [m["id"] for m in page["messages"]]
        cursor = page["next_cursor"]
        if cursor is None:
            break
    assert got == ids
    last = a.ok("GET", f"/rooms/{rid}/messages", params={"latest": True, "limit": 3})
    assert [m["id"] for m in last["messages"]] == ids[-3:] and last["has_more"]
    prev = a.ok("GET", f"/rooms/{rid}/messages", params={"before": ids[2], "limit": 3})
    assert [m["id"] for m in prev["messages"]] == ids[:2] and not prev["has_more"]
    mid = a.ok("GET", f"/rooms/{rid}/messages", params={"around": ids[3], "limit": 4})
    assert ids[3] in [m["id"] for m in mid["messages"]] and mid["has_newer"]


def test_unread_and_pinned_chat(user):
    a, b = user(), user()
    rid = a.room(b)
    first = a.say(rid, "раз")["id"]
    a.say(rid, "два")
    view = b.ok("GET", f"/rooms/{rid}")
    assert view["unread"] == 2 and view["last_message"]["body"] == "два"
    assert a.ok("GET", f"/rooms/{rid}")["unread"] == 0
    b.ok("POST", f"/rooms/{rid}/read", 204, json={"message_id": first})
    assert b.ok("GET", f"/rooms/{rid}")["unread"] == 1
    b.ok("POST", f"/rooms/{rid}/read", 204, json={})
    assert b.ok("GET", f"/rooms/{rid}")["unread"] == 0
    assert b.ok("PATCH", f"/rooms/{rid}/me", json={"pinned": True})["pinned"]
    assert not a.ok("GET", f"/rooms/{rid}")["pinned"]


def test_archive_and_sync_between_devices(user):
    a, b = user(), user()
    rid = a.room(b)
    me = f"/rooms/{rid}/me"
    with b.ws() as ws, a.ws() as other:
        assert b.ok("PATCH", me, json={"pinned": True})["pinned"]
        assert wait(ws, "room_updated")["room_id"] == rid
        v = b.ok("PATCH", me, json={"archived": True})
        assert v["archived"] and not v["pinned"]
        assert wait(ws, "room_updated")["room_id"] == rid
        a.say(rid, "новое")
        assert json.loads(other.recv(5))["type"] != "room_updated"  # чужим личное не рассылается
    v = next(r for r in b.ok("GET", "/rooms")["rooms"] if r["id"] == rid)
    assert v["archived"] and v["unread"] == 1  # сообщение из архива не достаёт
    assert not a.ok("GET", f"/rooms/{rid}")["archived"]
    v = b.ok("PATCH", me, json={"pinned": True})
    assert v["pinned"] and not v["archived"]


def test_dialog_flow(user):
    a, b, stranger = user(), user(), user()
    rid = a.ok("POST", "/dialogs", 201, json={"login": b.login})["id"]
    assert a.ok("POST", "/dialogs", 200, json={"login": b.login})["id"] == rid
    assert a.err("POST", "/messages", json={"room_id": rid, "body": "рано"}) == (403, "pending_invite")
    assert b.ok("GET", f"/rooms/{rid}")["title"] == a.login
    with a.ws() as ws:
        v = b.ok("POST", f"/rooms/{rid}/dialog", json={"action": "accept"})
        assert v["is_dialog"] and v["peer"] == a.login and not v["is_open"]
        with b.ws() as bws:
            assert a.ok("GET", f"/rooms/{rid}")["peer_online"] is False  # соединение есть, но на экран не смотрят
            bws.send('{"type":"active","on":true}')
            assert wait(ws, "presence")["online"] is True
            with b.ws() as second:  # два устройства: отвели взгляд от одного — всё ещё в сети
                second.send('{"type":"active","on":true}')
                second.send('{"type":"active","on":false}')
            assert a.ok("GET", f"/rooms/{rid}")["peer_online"] is True
            bws.send('{"type":"active","on":false}')
            assert wait(ws, "presence")["online"] is False
            bws.send('{"type":"active","on":true}')
            assert wait(ws, "presence")["online"] is True
            bws.send(f'{{"type":"typing","room_id":{rid}}}')
            assert wait(ws, "typing")["login"] == b.login
            mid = a.say(rid, "привет")["id"]
            own = []
            while not own or own[-1] != "message":
                own.append(json.loads(bws.recv(5))["type"])
            assert "typing" not in own  # себе не приходит: телефон решил бы, что печатает собеседник
            b.ok("POST", f"/rooms/{rid}/read", 204, json={"message_id": mid})
            assert wait(ws, "read") == {"room_id": rid, "type": "read", "login": b.login, "message_id": mid}
            assert a.ok("GET", f"/rooms/{rid}")["peer_online"] is True
        assert wait(ws, "presence")["online"] is False
    assert a.ok("GET", f"/rooms/{rid}")["peer_read"] == mid
    b.ok("PATCH", "/me", json={"share_read": False, "share_online": False})
    v = a.ok("GET", f"/rooms/{rid}")
    assert v["peer_read"] is None and v["peer_online"] is None
    assert a.ok("PATCH", f"/rooms/{rid}/me", json={"title": "Друг"})["title"] == "Друг"
    assert b.ok("GET", f"/rooms/{rid}")["title"] == a.login
    assert a.err("POST", f"/rooms/{rid}/members", json={"login": stranger.login}) == (409, "dialog")
    assert not a.ok("POST", f"/rooms/{rid}/dialog", json={"action": "disable"})["is_dialog"]


def test_decline_removes_empty_invite(user):
    a, b = user(), user()
    rid = a.ok("POST", "/dialogs", 201, json={"login": b.login})["id"]
    assert b.ok("POST", f"/rooms/{rid}/dialog", json={"action": "decline"}) == {"deleted": True}
    assert a.err("GET", f"/rooms/{rid}") == (404, "not_found")


def test_members_and_removal(user):
    a, b = user(), user()
    rid = a.room(b)
    assert b.err("DELETE", f"/rooms/{rid}") == (403, "forbidden")
    with b.ws() as ws:
        a.ok("DELETE", f"/rooms/{rid}/members/{b.login}")
        wait(ws, "room_updated")
        a.say(rid, "секрет")
        with pytest.raises(TimeoutError):
            ws.recv(0.5)  # исключённому больше ничего не приходит
    assert b.err("GET", f"/rooms/{rid}") == (403, "forbidden")
    a.ok("DELETE", f"/rooms/{rid}", 204)
    assert a.err("GET", f"/rooms/{rid}") == (404, "not_found")


# Файлы

def test_photo_compressed_and_exif_removed(user):
    a = user()
    rid = a.room()
    photo = a.upload(rid, "фото.jpg", jpeg(orientation=6))
    assert (photo["w"], photo["h"]) == (1707, 2560) and photo["kind"] == "image" and photo["blur"].startswith("data:")
    original = a.upload(rid, "фото.jpg", jpeg(), as_file=True)
    assert (original["w"], original["h"], original["kind"]) == (3000, 2000, "file")
    for meta in (photo, original):
        r = a.get(f"/rooms/{rid}/media/{meta['file']}")
        assert r.status_code == 200 and b"SecretPhone" not in r.content
        assert "sandbox" in r.headers["content-security-policy"]
    thumb = a.get(f"/rooms/{rid}/media/{photo['file']}", params={"thumb": 1})
    assert thumb.headers["content-type"] == "image/webp"
    assert max(Image.open(io.BytesIO(thumb.content)).size) == 720


def test_resume_album_and_cleanup_of_files(user):
    a, b = user(), user()
    rid = a.room(b)
    data = bytes(range(256)) * 20_000  # больше одного куска
    u = a.ok("POST", f"/rooms/{rid}/uploads", 201, json={"name": "../../etc/архив.bin", "size": len(data)})
    a.ok("PUT", f"/uploads/{u['id']}", params={"offset": 0}, content=data[:u["chunk"]])
    assert a.err("POST", f"/uploads/{u['id']}/finish") == (409, "incomplete")
    assert b.err("GET", f"/uploads/{u['id']}") == (404, "not_found")
    offset = a.ok("GET", f"/uploads/{u['id']}")["offset"]
    assert offset == u["chunk"]
    assert a.ok("PUT", f"/uploads/{u['id']}", params={"offset": 0}, content=b"dup")["offset"] == offset
    a.ok("PUT", f"/uploads/{u['id']}", params={"offset": offset}, content=data[offset:])
    big = a.ok("POST", f"/uploads/{u['id']}/finish")
    assert big["name"] == "архив.bin" and big["size"] == len(data)
    assert a.get(f"/rooms/{rid}/media/{big['file']}").content == data
    part = a.get(f"/rooms/{rid}/media/{big['file']}", headers={"Range": "bytes=10-19"})
    assert part.status_code == 206 and part.content == data[10:20]

    pics = [a.upload(rid, f"{i}.jpg", jpeg(50, 50)) for i in range(2)]
    m = a.say(rid, attachments=[p["file"] for p in pics])
    assert m["media"] == pics[0]["file"] and len(m["attachments"]) == 2
    z = zipfile.ZipFile(io.BytesIO(b.get(f"/messages/{m['id']}/album.zip").content))
    assert z.namelist() == ["01_0.jpg", "02_1.jpg"]
    a.ok("POST", f"/messages/{m['id']}/delete")
    assert a.err("GET", f"/rooms/{rid}/media/{pics[0]['file']}") == (404, "not_found")
    assert a.err("POST", "/messages", json={"room_id": rid, "attachments": [pics[0]["file"]]}) == (400, "media_not_found")


def test_old_client_upload(user):
    a = user()
    rid = a.room()
    r = a.ok("POST", f"/rooms/{rid}/media", 201, files={"file": ("заметка.txt", b"hello", "text/plain")})
    assert r["ok"] and r["mime_type"] == "text/plain" and r["size"] == 5
    m = a.say(rid, "", media=r["filename"])
    assert m["media"] == r["filename"]
    got = a.get(f"/rooms/{rid}/media/{r['filename']}")
    assert got.headers["content-disposition"].startswith("attachment")


# Новое

def test_forward_is_a_copy(user):
    a, b = user(), user()
    src, dst = a.room(), a.room(b)
    f = a.upload(src, "a.jpg", jpeg(60, 60))
    m = a.say(src, "подпись", attachments=[f["file"]])
    out = a.ok("POST", "/messages/forward", json={"ids": [m["id"]], "room_id": dst})["messages"][0]
    assert out["forwarded_from"] == a.login and out["body"] == "подпись"
    a.ok("POST", f"/messages/{m['id']}/delete")
    assert b.get(f"/rooms/{dst}/media/{out['media']}").status_code == 200
    assert b.err("POST", "/messages/forward", json={"ids": [a.say(src, "чужое")["id"]], "room_id": dst})[0] == 403


def test_pins(user):
    a, b = user(), user()
    rid = a.room(b)
    m = a.say(rid, "важно")
    assert b.err("POST", f"/messages/{m['id']}/pin", json={}) == (403, "forbidden")
    a.ok("POST", f"/messages/{m['id']}/pin", json={})
    assert [x["id"] for x in b.ok("GET", f"/rooms/{rid}/pins")["messages"]] == [m["id"]]
    a.ok("POST", f"/messages/{m['id']}/pin", json={"pinned": False})
    assert b.ok("GET", f"/rooms/{rid}/pins")["messages"] == []


def test_poll(user):
    a, b = user(), user()
    rid = a.room(b)
    m = a.say(rid, poll={"question": "Куда?", "options": ["Лес", "Море"]})
    assert "1. Лес" in m["body"]  # старое приложение покажет опрос текстом
    with a.ws() as ws:
        p = b.ok("POST", f"/messages/{m['id']}/vote", json={"options": [1]})["poll"]
        assert [o["votes"] for o in p["options"]] == [0, 1] and p["mine"] == [1]
        e = wait(ws, "message_updated")["message"]["poll"]
        assert "mine" not in e and e["voters"] == 1
    assert b.err("POST", f"/messages/{m['id']}/vote", json={"options": [0, 1]}) == (400, "bad_request")
    assert b.ok("POST", f"/messages/{m['id']}/vote", json={"options": [0]})["poll"]["voters"] == 1
    assert a.ok("POST", f"/messages/{m['id']}/close-poll")["poll"]["closed"]
    assert b.err("POST", f"/messages/{m['id']}/vote", json={"options": [1]}) == (409, "closed")


def test_gifs(user):
    a, b = user(), user()
    rid = a.room(b)
    frames = [Image.new("P", (40, 40), i) for i in range(3)]
    out = io.BytesIO()
    frames[0].save(out, "GIF", save_all=True, append_images=frames[1:])
    g = a.ok("POST", "/gifs/upload", 201, files={"file": ("cat.gif", out.getvalue(), "image/gif")})
    assert g["kind"] == "gif" and b.err("GET", f"/gifs/{g['id']}/file") == (404, "not_found")
    m = a.say(rid, gif=g["id"])
    assert m["attachments"][0]["kind"] == "gif"
    saved = b.ok("POST", "/gifs", 201, json={"message_id": m["id"], "file": m["media"]})
    assert b.get(f"/gifs/{saved['id']}/file").content == a.get(f"/gifs/{g['id']}/file").content
    a.ok("DELETE", f"/gifs/{g['id']}", 204)
    assert b.get(f"/rooms/{rid}/media/{m['media']}").status_code == 200


def test_scheduled(user):
    a, b = user(), user()
    rid = a.room(b)
    soon = datetime.now(timezone.utc) + timedelta(seconds=2)
    s = a.say(rid, "позже", send_at=soon.isoformat())["scheduled"]
    drop = a.say(rid, "отменю", send_at=soon.isoformat())["scheduled"]
    assert len(a.ok("GET", f"/rooms/{rid}/scheduled")["scheduled"]) == 2
    assert b.ok("GET", f"/rooms/{rid}/scheduled")["scheduled"] == []
    assert b.err("DELETE", f"/scheduled/{s['id']}") == (404, "not_found")
    a.ok("PATCH", f"/scheduled/{s['id']}", json={"body": "позже!"})
    a.ok("DELETE", f"/scheduled/{drop['id']}", 204)
    assert a.err("POST", "/messages", json={"room_id": rid, "body": "x", "send_at": "2001-01-01T00:00:00Z"}) == (400, "bad_time")
    deadline = time.time() + 12
    while not (got := b.ok("GET", f"/rooms/{rid}/messages")["messages"]) and time.time() < deadline:
        time.sleep(0.5)
    assert [m["body"] for m in got] == ["позже!"]
    assert a.ok("GET", f"/rooms/{rid}/scheduled")["scheduled"] == []


def test_search(user):
    a, b = user(), user()
    rid, secret = a.room(b), a.room()
    a.say(rid, "Встретимся у МОРЯ завтра")
    a.say(secret, "море только моё")
    assert len(a.ok("GET", "/search", params={"q": "мор"})["messages"]) == 2
    assert [m["room_id"] for m in b.ok("GET", "/search", params={"q": "мор"})["messages"]] == [rid]
    assert b.err("GET", "/search", params={"q": "мор", "room_id": secret}) == (403, "forbidden")


def test_avatar(user):
    a, b = user(), user()
    rid = a.room(b)
    pic = {"file": ("a.jpg", jpeg(300, 500), "image/jpeg")}
    assert b.err("PUT", f"/rooms/{rid}/avatar", files=pic) == (403, "forbidden")
    assert a.ok("PUT", f"/rooms/{rid}/avatar", files=pic)["avatar_rev"] == 1
    assert Image.open(io.BytesIO(b.get(f"/rooms/{rid}/avatar").content)).size == (256, 256)
    assert a.err("PUT", f"/rooms/{rid}/avatar", files={"file": ("a.svg", b"<svg/>", "image/svg+xml")}) == (400, "bad_image")


def test_video_size(base, user):
    a = user()
    rid = a.dialog(user())
    meta = a.upload(rid, "v.mp4", b"0" * 50, w=720, h=1280)
    assert (meta["kind"], meta["w"], meta["h"]) == ("video", 720, 1280)
    assert "w" not in a.upload(rid, "v.mp4", b"0" * 50)  # старый клиент размеров не шлёт
    assert a.err("POST", f"/rooms/{rid}/uploads", json={"name": "v.mp4", "size": 5, "w": 0, "h": 5})[0] in (400, 422)


def test_profile_avatar(base, user):
    a, b, stranger = user(), user(), user()
    rid = a.dialog(b)
    pic = {"file": ("я.jpg", jpeg(300, 500), "image/jpeg")}
    with b.ws() as ws:
        assert a.ok("PUT", "/me/avatar", files=pic)["avatar_rev"] == 1
        assert wait(ws, "room_updated")["room_id"] == rid
    view = b.ok("GET", f"/rooms/{rid}")
    assert view["avatars"] == {a.login: 1} and view["avatar_rev"] and not view["own_avatar"]
    for url in (f"/users/{a.login}/avatar", f"/rooms/{rid}/avatar"):  # второй адрес знают старые приложения
        assert Image.open(io.BytesIO(b.get(url).content)).size == (256, 256)
    assert a.ok("GET", f"/rooms/{rid}")["avatar_rev"] == 0  # себя вместо собеседника не видим
    assert stranger.err("GET", f"/users/{a.login}/avatar") == (404, "not_found")
    assert b.ok("PUT", f"/rooms/{rid}/avatar", files=pic)["own_avatar"]
    b.ok("DELETE", f"/rooms/{rid}/avatar")
    assert a.ok("DELETE", "/me/avatar")["avatar_rev"] == 0
    assert b.ok("GET", f"/rooms/{rid}")["avatar_rev"] == 0
    assert b.err("GET", f"/rooms/{rid}/avatar") == (404, "not_found")


def test_display_name(user):
    a, b, c = user(), user(), user()
    rid, room = a.dialog(b), a.room(b)
    with b.ws() as ws:
        assert a.ok("PATCH", "/me", json={"name": "  Анна \u202e\n Мария\u200b "})["name"] == "Анна Мария"
        wait(ws, "room_updated")
    view = b.ok("GET", f"/rooms/{rid}")
    assert view["title"] == "Анна Мария" and view["peer"] == a.login and view["names"] == {a.login: "Анна Мария"}
    assert a.say(room, "привет")["sender"] == a.login  # приложения узнают своих по логину
    assert c.ok("PATCH", "/me", json={"name": "Анна Мария"})["name"] == "Анна Мария"
    for name in (b.login.upper(), "Anon7"):
        assert a.err("PATCH", "/me", json={"name": name}) == (409, "name_taken")
    assert a.err("PATCH", "/me", json={"name": "я" * 33}) == (400, "too_long")
    assert a.ok("PATCH", "/me", json={"share_read": True})["name"] == "Анна Мария"
    assert a.ok("PATCH", "/me", json={"name": ""})["name"] is None
    assert b.ok("GET", f"/rooms/{rid}")["title"] == a.login


# Соединения

def test_ws_rejects_bad_token(base):
    with connect(f"ws://{base}/ws") as ws:
        ws.send('{"type":"auth","token":"нет"}')
        assert '"unauthorized"' in ws.recv(5)
        with pytest.raises(ConnectionClosed):
            ws.recv(5)


def test_p2p_rendezvous(base):
    from mys_server.live import HELLO, PAIR, PEER_LEFT, RELAY, frame, frame_type
    hello = frame(HELLO, b"\x00\x04room\x01cand")
    with connect(f"ws://{base}/p2p") as one:
        one.send(hello)
        time.sleep(0.2)
        with connect(f"ws://{base}/p2p") as two:
            two.send(hello)
            pair1, pair2 = one.recv(5), two.recv(5)
            assert (frame_type(pair1), pair1[6], pair2[6]) == (PAIR, 0, 1) and pair1.endswith(b"cand")
            one.send(frame(RELAY, b"cipher"))
            assert two.recv(5) == frame(RELAY, b"cipher")
            with connect(f"ws://{base}/p2p") as three:
                three.send(hello)
                with pytest.raises(ConnectionClosed):
                    three.recv(5)
        assert frame_type(one.recv(5)) == PEER_LEFT


def test_preview_parse_and_ssrf():

    from mys_server import preview
    assert preview.first_url("смотри (https://a.ru/x?y=1).") == "https://a.ru/x?y=1"
    assert preview.first_url("```\nhttps://a.ru\n```") is None
    p = preview.parse('<title>T</title><meta property="og:title" content="Заголовок &amp; ко">')
    assert p["title"] == "Заголовок & ко"
    for url in ("http://127.0.0.1/", "http://localhost/", "http://169.254.169.254/", "http://[::1]/",
                "http://[::ffff:10.0.0.1]/", "http://8.8.8.8:22/", "file:///etc/passwd"):
        with pytest.raises((ValueError, OSError)):
            asyncio.run(preview.get(url, 100))


def test_csrf_not_bypassed_by_basic_auth(base, user):
    a = user()
    with httpx.Client(base_url=f"http://{base}/api") as web:
        web.post("/auth/login", headers={"X-MYS": "1"}, json={"username": a.login, "password": "secret", "web": True})
        assert web.post("/rooms", json={"name": "x"}, headers={"Authorization": "Basic YTpi"}).status_code == 403


def test_room_code_guessing_is_limited(user):
    from mys_server.rooms import join_limit
    a = user()
    try:
        codes = [a.err("POST", "/rooms/join", json={"code": f"{i:010}"})[0] for i in range(31)]
        assert codes == [404] * 30 + [429]
    finally:
        join_limit.hits.clear()


def test_bad_values_are_400(user):
    a = user()
    rid = a.room()
    for method, url, body in (("GET", "/rooms/99999999999999", None), ("POST", "/rooms", b'{"name": "a\\u0000b"}'),
                              ("POST", "/messages", b'{"room_id": %d, "body": "\\ud800"}' % rid)):
        assert a.err(method, url, content=body, headers={"Content-Type": "application/json"}) == (400, "bad_request")
    assert a.err("POST", "/messages", content=b" " * (25 * 2**20 + 1)) == (413, "too_large")


@pytest.mark.parametrize("fmt, name", [("MPO", "a.jpg"), ("TIFF", "b.tiff"), ("AVIF", "c.avif"), ("HEIF", "d.heic")])
def test_metadata_removed_from_phone_formats(user, fmt, name):
    a = user()
    rid = a.room()
    exif, buf = Image.Exif(), io.BytesIO()
    exif[0x0110] = "SecretPhone"
    more = {"save_all": True, "append_images": [Image.new("RGB", (64, 64), "blue")]} if fmt == "MPO" else {}
    Image.new("RGB", (64, 64), "red").save(buf, fmt, exif=exif.tobytes(), **more)
    assert b"SecretPhone" in buf.getvalue()
    for as_file in (False, True):
        f = a.upload(rid, name, buf.getvalue(), as_file=as_file)
        assert f["file"].endswith(".jpg") and f["w"] == 64
        assert b"SecretPhone" not in a.get(f"/rooms/{rid}/media/{f['file']}").content


def test_scheduled_queue_survives_repeated_client_id(user):
    a = user()
    rid = a.room()
    soon = (datetime.now(timezone.utc) + timedelta(seconds=1)).isoformat()
    a.say(rid, "потом", client_msg_id="same", send_at=soon)
    a.say(rid, "сейчас", client_msg_id="same")
    for _ in range(80):
        time.sleep(0.1)
        if len(a.ok("GET", f"/rooms/{rid}/messages")["messages"]) == 2:
            return
    raise AssertionError("отложенное не отправилось")


def test_idle_session_expires(user):
    a = user()
    a.ok("GET", "/rooms")

    async def age():
        c = await asyncpg.connect(os.environ["TEST_DATABASE_URL"].replace("+asyncpg", ""))
        await c.execute("UPDATE auth_tokens SET last_used = now() - interval '91 days' WHERE login = $1", a.login)
        await c.close()
    asyncio.run(age())
    assert a.err("GET", "/rooms") == (401, "unauthorized")


def test_files_without_message_are_removed(user):
    from sqlalchemy.ext.asyncio import AsyncSession, create_async_engine
    from mys_server import config, media
    a = user()
    rid = a.room()
    sent, planned, lost, fresh = (a.upload(rid, f"{n} с пробелом.zip", b"x" * 100)["file"]
                                  for n in ("sent", "planned", "lost", "fresh"))
    a.say(rid, attachments=[sent])
    a.say(rid, attachments=[planned], send_at=(datetime.now(timezone.utc) + timedelta(hours=1)).isoformat())
    paths = {n: next(config.ROOMS.glob(f"*/media/{n}")) for n in (sent, planned, lost, fresh)}
    for n in (sent, planned, lost):
        os.utime(paths[n], (time.time() - 90_000,) * 2)

    async def clean():
        engine = create_async_engine(os.environ["TEST_DATABASE_URL"])
        async with AsyncSession(engine) as db:
            await media.drop_orphans(db)
        await engine.dispose()
    asyncio.run(clean())
    assert {n for n, p in paths.items() if p.exists()} == {sent, planned, fresh}


def box(kind, *inside):
    body = b"".join(inside)
    return (len(body) + 8).to_bytes(4, "big") + kind + body


def test_video_metadata_removed(user):
    a = user()
    rid = a.room()
    frames = b"udta" + bytes(range(256)) * 50
    place = b"+55.7558+037.6173/ SecretPhone"
    video = (box(b"ftyp", b"qt  ") + (1).to_bytes(4, "big") + b"mdat" + (len(frames) + 16).to_bytes(8, "big") + frames
             + box(b"moov", box(b"mvhd", bytes(100)), box(b"trak", box(b"tkhd", bytes(84)), box(b"udta", place)),
                   box(b"meta", place), box(b"udta", box(b"\xa9xyz", place)), bytes(4)) + box(b"uuid", place))
    for name in ("a.mov", "b.mp4"):
        f = a.upload(rid, name, video, as_file=True)
        out = a.get(f"/rooms/{rid}/media/{f['file']}").content
        assert len(out) == len(video) and frames in out and b"SecretPhone" not in out and b"+55" not in out
    a.upload(rid, "broken.mp4", b"\0\0\0\x01moov")
    a.upload(rid, "empty-boxes.mp4", box(b"free") * 200_000)


def test_guest_upload_limits(base, user):
    from mys_server.media import guest_files
    a = user()
    rid = a.room()
    code = a.ok("GET", f"/rooms/{rid}")["code"]
    big = {"name": "a.bin", "size": 100 * 2**20 + 1}
    a.ok("POST", f"/rooms/{rid}/uploads", 201, json=big)
    with Client(base) as guest:
        guest.headers["X-MYS"] = "1"
        guest.ok("POST", "/rooms/join", json={"code": code})
        assert guest.err("POST", f"/rooms/{rid}/uploads", json=big) == (413, "guest_too_large")
        try:
            for _ in range(50):
                guest.ok("POST", f"/rooms/{rid}/uploads", 201, json={"name": "a", "size": 1})
            assert guest.err("POST", f"/rooms/{rid}/uploads", json={"name": "a", "size": 1})[0] == 429
        finally:
            guest_files.hits.clear()


def test_password_change_and_other_sessions(base, user):
    a = user()
    body = {"username": a.login, "password": "secret"}
    with Client(base) as other:
        def sign_in():
            other.token = other.ok("POST", "/auth/login", json=body)["token"]
            other.headers["Authorization"] = f"Bearer {other.token}"
        sign_in()
        sock = other.ws()
        assert a.err("POST", "/me/password", json={"current": "нет", "new": "fresh"}) == (403, "wrong_password")
        assert a.err("POST", "/me/password", json={"current": "secret", "new": "abc"}) == (400, "weak_password")
        other.ok("GET", "/rooms")
        a.ok("POST", "/me/password", 204, json={"current": "secret", "new": "fresh"})
        with pytest.raises(ConnectionClosed):
            while True:
                sock.recv(5)
        assert other.err("GET", "/rooms")[0] == 401
        a.ok("GET", "/rooms")
        assert other.err("POST", "/auth/login", json=body, headers={"Authorization": ""})[0] == 401
        body["password"] = "fresh"
        sign_in()
        a.ok("POST", "/auth/logout-others", 204)
        assert other.err("GET", "/rooms")[0] == 401
        a.ok("GET", "/rooms")


# Уведомления через Google

def test_push_is_empty_and_only_for_those_who_asked(base, user, monkeypatch):
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import padding, rsa
    from mys_server import push

    a, b, c = user(), user(), user()
    rid = a.room(b, c)
    assert b.err("GET", "/push/config") == (404, "push_off")
    assert Client(base).err("PUT", "/push/token", json={"token": "x"}) == (401, "unauthorized")

    private = rsa.generate_private_key(65537, 2048)
    pem = private.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()).decode()
    key = {"client_email": "server@x", "token_uri": "https://google.test/token", "project_id": "p", "private_key": pem}
    sent, status = [], [200]

    def google(r: httpx.Request):
        if r.url.path == "/token":
            body, sign = dict(httpx.QueryParams(r.content.decode()))["assertion"].rsplit(".", 1)
            private.public_key().verify(base64.urlsafe_b64decode(sign + "=="), body.encode(), padding.PKCS1v15(), hashes.SHA256())
            return httpx.Response(200, json={"access_token": "ok"})
        assert r.headers["Authorization"] == "Bearer ok"
        sent.append(json.loads(r.content)["message"])
        return httpx.Response(status[0], json={})

    monkeypatch.setattr(push, "client", httpx.AsyncClient(transport=httpx.MockTransport(google)))
    monkeypatch.setattr(push, "settings", lambda: {"key": key, "app": {"project_id": "p"}})

    def after(n):
        end = time.time() + 3
        while len(sent) < n and time.time() < end:
            time.sleep(0.02)
        time.sleep(0.2)
        return [m["token"] for m in sent]

    assert b.ok("GET", "/push/config") == {"project_id": "p"}
    a.ok("PUT", "/push/token", 204, json={"token": "phone-a"})
    b.ok("PUT", "/push/token", 204, json={"token": "phone-b"})
    a.say(rid, "секрет")
    assert after(1) == ["phone-b"]  # не автору и не тому, кто не включал
    assert sent[0]["data"] == {"new": "1"} and "секрет" not in json.dumps(sent, ensure_ascii=False)

    c.ok("PUT", "/push/token", 204, json={"token": "phone-b"})  # на телефоне сменили аккаунт
    a.say(rid, "2")
    assert after(2) == ["phone-b"] * 2

    status[0] = 404  # приложение удалили: адрес забываем
    a.say(rid, "3")
    assert len(after(3)) == 3
    a.say(rid, "4")
    assert len(after(4)) == 3

    status[0] = 200
    c.ok("PUT", "/push/token", 204, json={"token": "phone-c"})
    c.ok("PUT", "/push/token", 204, json={"token": None})
    a.say(rid, "5")
    assert len(after(4)) == 3
