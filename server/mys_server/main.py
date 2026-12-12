"""Сборка приложения. Запуск: ``uvicorn mys_server.main:app`` (один процесс, см. hub.py)."""
import asyncio
import logging
from contextlib import asynccontextmanager

import asyncpg
from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse
from fastapi.staticfiles import StaticFiles

from sqlalchemy.exc import IntegrityError, StatementError

from . import auth, config, live, media, messages, push, rooms
from .db import ApiError, Session, engine

log = logging.getLogger("mys")
WEB = config.ROOT / "web"
MAX_BODY = 25 * 1024 * 1024


async def _background() -> None:
    tick = 0
    while True:
        try:
            await messages.send_due()
            if tick % 360 == 0:  # раз в полчаса
                async with Session() as db:
                    await media.drop_stale_uploads(db)
                    await media.drop_orphans(db)
                    await auth.drop_stale_tokens(db)
                await asyncio.to_thread(media.cleanup)
        except Exception:
            log.exception("фоновая задача")  # БД моргнула — следующий круг повторит
        tick += 1
        await asyncio.sleep(5)


@asynccontextmanager
async def lifespan(_: FastAPI):
    task = asyncio.create_task(_background())
    if not live.MESH:
        log.warning("libsodium не найден — /mesh выключен")
    yield
    task.cancel()
    await engine.dispose()


app = FastAPI(title="МЫС", version="2.0.0", lifespan=lifespan, docs_url=None, redoc_url=None)
for module in (auth, rooms, media, messages, push, live):
    app.include_router(module.router)


@app.exception_handler(ApiError)
async def _api_error(_: Request, e: ApiError):
    return JSONResponse({"error": e.code}, e.status)


@app.exception_handler(StatementError)
async def _db_error(_: Request, e: StatementError):
    if isinstance(e, IntegrityError):
        return JSONResponse({"error": "conflict"}, 409)
    # NUL или половина эмодзи в строке, слишком большой номер
    if isinstance(e.orig, UnicodeError) or isinstance(e.orig.__cause__, asyncpg.DataError):
        return JSONResponse({"error": "bad_request"}, 400)
    log.error("ошибка базы", exc_info=e)
    return JSONResponse({"error": "server"}, 500)


@app.exception_handler(RequestValidationError)
async def _bad_request(_: Request, e: RequestValidationError):
    return JSONResponse({"error": "bad_request"}, 400)


CSP = "; ".join((
    "default-src 'self'", "img-src 'self' data: blob:", "media-src 'self' blob:", "connect-src 'self'",
    "object-src 'none'", "base-uri 'none'", "form-action 'self'", "frame-ancestors 'none'"))


@app.middleware("http")
async def _guard(request: Request, call_next):
    """Предел размера запроса и защитные заголовки. Большие файлы идут кусками или через /media."""
    if request.method not in ("GET", "HEAD") and not request.url.path.endswith("/media") and (
            "transfer-encoding" in request.headers or int(request.headers.get("content-length", 0)) > MAX_BODY):
        return JSONResponse({"error": "too_large"}, 413)
    r = await call_next(request)
    h = r.headers
    h.setdefault("Content-Security-Policy", CSP)
    h.setdefault("X-Content-Type-Options", "nosniff")
    h.setdefault("Referrer-Policy", "no-referrer")  # ссылки из чата не выдают, откуда пришли
    h.setdefault("Permissions-Policy", "geolocation=(), camera=(), payment=(), microphone=(self)")
    if request.url.scheme == "https":
        h.setdefault("Strict-Transport-Security", "max-age=31536000; includeSubDomains")
    if request.url.path.startswith("/api/"):
        h.setdefault("Cache-Control", "no-store")
    elif request.url.path.startswith("/static/fonts/"):
        h.setdefault("Cache-Control", "public, max-age=2592000")
    else:
        h.setdefault("Cache-Control", "no-cache")  # проверка по ETag: обновление видно сразу
    return r


app.mount("/static", StaticFiles(directory=WEB / "static"), name="static")


@app.get("/sw.js", include_in_schema=False)
async def service_worker():
    return FileResponse(WEB / "static" / "sw.js", media_type="text/javascript")


@app.get("/", include_in_schema=False)
@app.get("/room/{code}", include_in_schema=False)  # старые ссылки на комнаты продолжают работать
async def index(code: str = ""):
    return FileResponse(WEB / "index.html")
