"""Будильник для приложений через Google (FCM), для тех, кто его включил.

Отправляем пустой сигнал: ни текста, ни имён, ни номера чата. Приложение просыпается и само забирает новое с сервера.
Нужны два файла из консоли Firebase в папке данных, без них всё остальное работает как обычно."""
import asyncio
import base64
import json
import logging
import time
from functools import lru_cache

import httpx
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding
from fastapi import APIRouter, Request
from pydantic import BaseModel, Field
from sqlalchemy import select, update

from . import config
from .auth import UserCaller, hash_token, raw_token
from .db import DB, ApiError, Session
from .models import AuthToken, Member

log = logging.getLogger("mys")
router = APIRouter(prefix="/api/push", tags=["уведомления"])
PACKAGE = "ru.mobile.mys"
KEY, APP = config.DATA / "firebase-key.json", config.DATA / "google-services.json"
client = httpx.AsyncClient(timeout=15)


@lru_cache(1)
def settings() -> dict | None:
    """Ключ сервера и то, что нужно приложению, чтобы получить свой адрес у Google."""
    if not (KEY.is_file() and APP.is_file()):
        return None
    app = json.loads(APP.read_text())
    mine = next(c for c in app["client"] if c["client_info"]["android_client_info"]["package_name"] == PACKAGE)
    return {"key": json.loads(KEY.read_text()), "app": {
        "project_id": app["project_info"]["project_id"], "sender_id": app["project_info"]["project_number"],
        "app_id": mine["client_info"]["mobilesdk_app_id"], "api_key": mine["api_key"][0]["current_key"]}}


_access: tuple[str, float] = ("", 0)
_access_lock = asyncio.Lock()


def _b64(data: bytes) -> bytes:
    return base64.urlsafe_b64encode(data).rstrip(b"=")


async def _access_token(key: dict) -> str:
    """Пропуск Google на час в обмен на запрос, подписанный ключом сервера."""
    global _access
    async with _access_lock:
        if _access[1] > time.time():
            return _access[0]
        now = int(time.time())
        claim = {"iss": key["client_email"], "aud": key["token_uri"], "iat": now, "exp": now + 3600,
                 "scope": "https://www.googleapis.com/auth/firebase.messaging"}
        body = b".".join(_b64(json.dumps(p).encode()) for p in ({"alg": "RS256", "typ": "JWT"}, claim))
        private = serialization.load_pem_private_key(key["private_key"].encode(), None)
        sign = _b64(private.sign(body, padding.PKCS1v15(), hashes.SHA256()))
        r = await client.post(key["token_uri"], data={
            "grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer", "assertion": (body + b"." + sign).decode()})
        r.raise_for_status()
        _access = r.json()["access_token"], now + 3000
        return _access[0]


async def wake(room_id: int, author: str) -> None:
    """Разбудить телефоны участников комнаты, кроме автора и тех, у кого чат в архиве."""
    s = settings()
    if s is None:
        return
    async with Session() as db:
        tokens = list(await db.scalars(select(AuthToken.push_token).join(Member, Member.login == AuthToken.login).where(
            Member.room_id == room_id, Member.login != author, Member.archived_at.is_(None), AuthToken.push_token.is_not(None))))
    if not tokens:
        return
    try:
        access = await _access_token(s["key"])
        url = f"https://fcm.googleapis.com/v1/projects/{s['key']['project_id']}/messages:send"
        answers = await asyncio.gather(*(client.post(url, headers={"Authorization": "Bearer " + access}, json={"message": {
            "token": t, "data": {"new": "1"}, "android": {"priority": "HIGH", "ttl": "86400s"}}}) for t in tokens))
    except Exception as e:
        log.warning("Google не принял сигнал: %s", type(e).__name__)
        return
    gone = [t for t, r in zip(tokens, answers) if r.status_code == 404]  # приложение удалили
    if gone:
        async with Session() as db:
            await db.execute(update(AuthToken).where(AuthToken.push_token.in_(gone)).values(push_token=None))
            await db.commit()
    if bad := {r.status_code for r in answers} - {200, 404}:
        log.warning("Google не принял сигнал: %s", bad)


class TokenIn(BaseModel):
    token: str | None = Field(None, min_length=1, max_length=512)


@router.get("/config")
async def push_config(_: UserCaller):
    if (s := settings()) is None:
        raise ApiError("push_off", 404)
    return s["app"]


@router.put("/token", status_code=204)
async def put_token(d: TokenIn, request: Request, db: DB, c: UserCaller):
    """Адрес телефона у Google; привязан к этому входу и исчезнет вместе с ним. null — больше не будить."""
    if d.token:  # на этом телефоне могли войти в другой аккаунт
        await db.execute(update(AuthToken).where(AuthToken.push_token == d.token).values(push_token=None))
    await db.execute(update(AuthToken).where(AuthToken.token_hash == hash_token(raw_token(request))).values(push_token=d.token))
    await db.commit()
