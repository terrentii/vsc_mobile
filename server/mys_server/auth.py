"""Кто вызывает: Bearer (приложения), кука сессии (веб) или подписанная кука анонима."""
import asyncio
import hashlib
import hmac
import re
import secrets
import time
from collections import defaultdict
from datetime import timedelta
from typing import Annotated, NamedTuple

from fastapi import APIRouter, Depends, Request, Response
from pydantic import BaseModel
from sqlalchemy import delete, select
from starlette.requests import HTTPConnection
from werkzeug.security import check_password_hash, generate_password_hash

from . import config
from .db import DB, ApiError
from .hub import hub
from .models import AnonIdentity, AuthToken, User, utcnow

LOGIN_RE = re.compile(r"[a-zA-Zа-яА-ЯёЁ0-9_]{3,32}")
ANON_RE = re.compile(r"anon\d+", re.I)
MIN_PASSWORD = 4
SESSION_COOKIE, ANON_COOKIE = "mys_session", "vsc_anon"
SESSION_AGE = 90 * 24 * 3600  # вход живёт 90 дней с последнего посещения


class Caller(NamedTuple):
    login: str
    anon: bool


class Limiter:
    """Не больше ``limit`` событий за ``window`` секунд на ключ.

    Попытка засчитывается до проверки пароля, иначе сотня одновременных запросов прошла бы вся."""

    def __init__(self, limit: int, window: float):
        self.limit, self.window = limit, window
        self.hits: dict[str, list[float]] = defaultdict(list)

    def take(self, key: str) -> None:
        now = time.monotonic()
        self.hits[key] = [t for t in self.hits[key] if now - t < self.window]
        if len(self.hits[key]) >= self.limit:
            raise ApiError("rate_limited", 429)
        self.hits[key].append(now)

    def refund(self, key: str) -> None:
        """Вернуть одну попытку. Не все: иначе вход в свой аккаунт обнулял бы подбор чужого."""
        if self.hits[key]:
            self.hits[key].pop()


login_limit = Limiter(10, 600)
register_limit = Limiter(config.REGISTER_LIMIT, 3600)
anon_limit = Limiter(30, 3600)


def client_ip(request: Request) -> str:
    return request.client.host if request.client else "?"


def hash_token(raw: str) -> str:
    return hashlib.sha256(raw.encode()).hexdigest()


async def login_by_token(db, raw: str | None) -> str | None:
    if not raw:
        return None
    t = await db.scalar(select(AuthToken).where(AuthToken.token_hash == hash_token(raw)))
    if t is None or (idle := utcnow() - t.last_used) > timedelta(seconds=SESSION_AGE):
        return None
    login = t.login
    if idle > timedelta(days=1):
        t.last_used = utcnow()
        await db.commit()
    return login


async def drop_stale_tokens(db) -> None:
    await db.execute(delete(AuthToken).where(AuthToken.last_used < utcnow() - timedelta(seconds=SESSION_AGE)))
    await db.commit()


# Аноним: кука ``<fingerprint>.<подпись>``, формат старого сервера

def _sign(fp: str) -> str:
    return hmac.new(config.secret_key().encode(), fp.encode(), hashlib.sha256).hexdigest()[:32]


async def _anon_login(db, cookie: str | None) -> str | None:
    fp, _, sig = (cookie or "").rpartition(".")
    if not re.fullmatch(r"[0-9a-f]{32}", fp) or not hmac.compare_digest(sig.encode(), _sign(fp).encode()):
        return None
    n = await db.scalar(select(AnonIdentity.id).where(AnonIdentity.fingerprint == fp))
    return f"Anon{n}" if n else None


async def create_anon(db, request: Request, response: Response) -> Caller:
    """Номер выдаётся при первом входе в комнату, а не каждому открывшему сайт."""
    anon_limit.take(client_ip(request))
    fp = secrets.token_hex(16)
    identity = AnonIdentity(fingerprint=fp)
    db.add(identity)
    await db.commit()
    response.set_cookie(ANON_COOKIE, f"{fp}.{_sign(fp)}", max_age=365 * 24 * 3600,
                        httponly=True, samesite="lax", secure=config.COOKIE_SECURE)
    return Caller(f"Anon{identity.id}", True)


# Зависимости

def raw_token(conn: HTTPConnection) -> str:
    header = conn.headers.get("authorization", "")
    return header[7:].strip() if header.startswith("Bearer ") else conn.cookies.get(SESSION_COOKIE, "")


async def identify(conn: HTTPConnection, db) -> Caller | None:
    if login := await login_by_token(db, raw_token(conn)):
        return Caller(login, False)
    if conn.headers.get("authorization", "").startswith("Bearer "):
        return None
    if login := await _anon_login(db, conn.cookies.get(ANON_COOKIE)):
        return Caller(login, True)
    return None


def check_csrf(request: Request) -> None:
    """Куки браузер шлёт сам, а свой заголовок чужой сайт добавить не может (CORS)."""
    if request.headers.get("x-mys") != "1":
        raise ApiError("csrf", 403)


async def _maybe(request: Request, db: DB) -> Caller | None:
    c = await identify(request, db)
    if request.method not in ("GET", "HEAD") and request.cookies \
            and not request.headers.get("authorization", "").startswith("Bearer "):  # Basic браузер шлёт и сам
        check_csrf(request)
    return c


async def _any(c: Annotated[Caller | None, Depends(_maybe)]) -> Caller:
    if c is None:
        raise ApiError("unauthorized", 401)
    return c


async def _user(c: Annotated[Caller, Depends(_any)]) -> Caller:
    if c.anon:
        raise ApiError("unauthorized", 401)
    return c


MaybeCaller = Annotated[Caller | None, Depends(_maybe)]
AnyCaller = Annotated[Caller, Depends(_any)]    # вошедший или аноним
UserCaller = Annotated[Caller, Depends(_user)]  # только вошедший


# Вход

router = APIRouter(prefix="/api", tags=["вход"])


class Credentials(BaseModel):
    username: str = ""
    password: str = ""
    web: bool = False  # веб просит куку вместо токена в ответе


def _set_session(response: Response, raw: str) -> None:
    response.set_cookie(SESSION_COOKIE, raw, max_age=SESSION_AGE, httponly=True,
                        samesite="lax", secure=config.COOKIE_SECURE)


async def _sign_in(db, user: User, web: bool, response: Response) -> dict:
    from .rooms import ensure_personal  # rooms импортирует этот модуль
    await ensure_personal(db, user.login)
    raw = secrets.token_urlsafe(32)
    db.add(AuthToken(login=user.login, token_hash=hash_token(raw)))
    await db.commit()
    out = {"user": {"id": user.id, "username": user.login}}
    if web:
        _set_session(response, raw)
    else:
        out["token"] = raw
    return out


@router.post("/auth/register", status_code=201)
async def register(d: Credentials, request: Request, response: Response, db: DB, _: MaybeCaller):
    if d.web:
        check_csrf(request)
    if not LOGIN_RE.fullmatch(d.username) or ANON_RE.fullmatch(d.username):
        raise ApiError("invalid_username", 400)
    if len(d.password) < MIN_PASSWORD:
        raise ApiError("weak_password", 400)
    if await db.scalar(select(User.id).where(User.login == d.username)):
        raise ApiError("username_taken", 409)
    register_limit.take(client_ip(request))
    user = User(login=d.username, password_hash=await asyncio.to_thread(generate_password_hash, d.password))
    db.add(user)
    await db.flush()
    return await _sign_in(db, user, d.web, response)


@router.post("/auth/login")
async def login(d: Credentials, request: Request, response: Response, db: DB, _: MaybeCaller):
    if d.web:
        check_csrf(request)
    ip = client_ip(request)
    login_limit.take(ip)
    user = await db.scalar(select(User).where(User.login == d.username))
    if user is None or not await asyncio.to_thread(check_password_hash, user.password_hash, d.password):
        raise ApiError("invalid_credentials", 401)
    login_limit.refund(ip)
    return await _sign_in(db, user, d.web, response)


@router.post("/auth/logout", status_code=204)
async def logout(request: Request, db: DB, c: UserCaller):
    await db.execute(delete(AuthToken).where(AuthToken.token_hash == hash_token(raw_token(request))))
    await db.commit()
    hub.kick(c.login)
    response = Response(status_code=204)
    response.delete_cookie(SESSION_COOKIE)
    return response


async def _drop_other_sessions(db, login: str, request: Request) -> None:
    await db.execute(delete(AuthToken).where(
        AuthToken.login == login, AuthToken.token_hash != hash_token(raw_token(request))))
    await db.commit()
    hub.kick(login)


@router.post("/auth/logout-others", status_code=204)
async def logout_others(request: Request, db: DB, c: UserCaller):
    await _drop_other_sessions(db, c.login, request)


class PasswordIn(BaseModel):
    current: str
    new: str


@router.post("/me/password", status_code=204)
async def change_password(d: PasswordIn, request: Request, db: DB, c: UserCaller):
    """Сменить пароль. На других устройствах после этого нужно войти заново."""
    if len(d.new) < MIN_PASSWORD:
        raise ApiError("weak_password", 400)
    key = "пароль:" + c.login
    login_limit.take(key)
    user = await db.scalar(select(User).where(User.login == c.login))
    if not await asyncio.to_thread(check_password_hash, user.password_hash, d.current):
        raise ApiError("wrong_password", 403)
    login_limit.refund(key)
    user.password_hash = await asyncio.to_thread(generate_password_hash, d.new)
    await _drop_other_sessions(db, c.login, request)


@router.get("/session")
async def session(c: MaybeCaller, db: DB, request: Request, response: Response):
    """Кто я — для веб-клиента при открытии страницы."""
    if c and not c.anon and (raw := request.cookies.get(SESSION_COOKIE)):
        _set_session(response, raw)  # срок куки отсчитывается от последнего посещения
    rev, name = 0, None
    if c and not c.anon:
        u = await db.scalar(select(User).where(User.login == c.login))
        rev, name = u.avatar_rev if u.avatar else 0, u.name
    return {"login": c.login if c else None, "name": name, "anon": c is None or c.anon, "avatar_rev": rev}
