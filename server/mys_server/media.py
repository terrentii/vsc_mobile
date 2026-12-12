"""Файлы: загрузка частями с докачкой, обработка фото, превью, отдача, чистка диска.

Раскладка на диске прежняя: ``rooms/<код>/media/<uuid>_<имя>`` — каталог со старого
сервера подходит как есть. Превью лежат рядом, в ``rooms/<код>/thumbs/``.
"""
import asyncio
import base64
import io
import os
import re
import shutil
import tempfile
import time
import uuid
import zipfile
from datetime import timedelta
from pathlib import Path

from fastapi import APIRouter, Request
from fastapi.responses import FileResponse
from PIL import Image, ImageOps
from pillow_heif import register_heif_opener
from pydantic import BaseModel, Field
from sqlalchemy import delete, func, select
from starlette.background import BackgroundTask
from starlette.datastructures import UploadFile

from . import config
from .auth import AnyCaller, Caller, Limiter, client_ip
from .db import DB, ApiError
from .models import File, Message, Room, Scheduled, Upload, utcnow

register_heif_opener()  # HEIC с айфонов
Image.MAX_IMAGE_PIXELS = 80_000_000  # Pillow отказывает при двукратном превышении
heavy = asyncio.Semaphore(2)  # столько картинок разом: распакованная занимает до полугигабайта
PHOTO_SIDE, THUMB_SIDE = 2560, 720
CHUNK = 4 * 1024 * 1024
MAX_PER_MESSAGE = 10
guest_files = Limiter(50, 3600)  # иначе гость забил бы диск множеством мелких файлов

# SVG намеренно нет: в нём бывает JS, отдача inline = stored XSS.
EXT_TO_MIME = {
    "jpg": "image/jpeg", "jpeg": "image/jpeg", "png": "image/png", "gif": "image/gif",
    "webp": "image/webp", "bmp": "image/bmp", "tiff": "image/tiff", "tif": "image/tiff",
    "mp4": "video/mp4", "webm": "video/webm", "mov": "video/quicktime", "avi": "video/x-msvideo",
    "mp3": "audio/mpeg", "ogg": "audio/ogg", "wav": "audio/wav", "weba": "audio/webm", "m4a": "audio/mp4",
    "pdf": "application/pdf", "txt": "text/plain", "csv": "text/csv",
    "zip": "application/zip", "rar": "application/vnd.rar",
    "doc": "application/msword", "xls": "application/vnd.ms-excel",
    "docx": "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "xlsx": "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "appimage": "application/x-executable",
}
PHOTO_EXTS = {e for e, m in EXT_TO_MIME.items() if m.startswith("image/")} | {"heic", "heif", "avif"}
VIDEO_EXTS = {"mp4", "mov", "m4v", "3gp", "m4a"}
_KEEP = {"JPEG", "PNG", "WEBP"}  # эти форматы умеем пересохранять


def ext_of(name: str) -> str:
    return name.rsplit(".", 1)[-1].lower() if "." in name else ""


def mime_of(name: str) -> str:
    return EXT_TO_MIME.get(ext_of(name), "application/octet-stream")


def is_inline(mime: str) -> bool:
    return mime.startswith(("image/", "video/", "audio/")) or mime == "application/pdf"


def room_dir(room: Room, sub: str = "media") -> Path:
    path = config.ROOMS / room.code / sub
    path.mkdir(parents=True, exist_ok=True)
    return path


def display_name(file: str) -> str:
    return file.partition("_")[2] or file


def stored_name(name: str) -> str:
    """``<uuid>_<имя>`` без путей и управляющих символов, не длиннее 150 байт имени."""
    base = re.sub(r"[^\w.\- ()]", "_", os.path.basename(name.replace("\\", "/"))).strip(" .") or "file"
    stem, dot, ext = base.rpartition(".")
    if not dot:
        stem, ext = base, ""
    while len(stem.encode()) > 120:
        stem = stem[:-1]
    return f"{uuid.uuid4().hex}_{stem}{dot}{ext[:20].lower()}"


# Обработка (в потоке: Pillow блокирует)

def _opened(path: Path, strict: bool = False):
    try:
        img = Image.open(path)
        img.load()
        return img
    except Image.DecompressionBombError:
        if strict:  # метаданные из такого не убрать, поэтому не принимаем
            path.unlink()
            raise ApiError("too_large", 413) from None
    except (OSError, ValueError, SyntaxError):
        pass
    return None


def clean_photo(path: Path, compress: bool) -> Path:
    """Убрать EXIF (геометка, модель телефона); ``compress`` — ещё и ужать до 2560 px.

    Возвращает итоговый путь: сжатое фото, а также HEIC, TIFF и AVIF становятся JPEG (с прозрачностью — PNG).
    MPO — это JPEG с камеры телефона, внутри которого лежит вторая картинка; оставляем первую."""
    img = _opened(path, strict=True)
    if img is None or (getattr(img, "is_animated", False) and img.format != "MPO"):
        return path
    fmt, rotated = img.format, img.getexif().get(0x0112, 1) != 1
    icc = img.info.get("icc_profile")
    if not compress and fmt in _KEEP:
        opts = {"quality": "keep"} if fmt == "JPEG" and not rotated else {"quality": 95}
        if fmt == "WEBP":
            opts = {"quality": 95}
        elif fmt == "PNG":
            opts = {}
        out = ImageOps.exif_transpose(img) if rotated else img
        out.info = {}
        out.save(path, fmt, icc_profile=icc, exif=b"", **opts)
        return path
    out = ImageOps.exif_transpose(img)
    if compress:
        out.thumbnail((PHOTO_SIDE, PHOTO_SIDE), Image.LANCZOS)
    alpha = out.mode in ("RGBA", "LA", "PA") or "transparency" in out.info
    out.info = {}
    if alpha:
        target = path if fmt in _KEEP else path.with_suffix(".png")
        out.convert("RGBA").save(target, fmt if fmt in _KEEP else "PNG", icc_profile=icc, exif=b"")
    else:
        target = path.with_suffix(".jpg")
        out.convert("RGB").save(target, "JPEG", quality=85 if compress else 95, optimize=True, progressive=True, exif=b"")
    if target != path:
        path.unlink()
    return target


def clean_video(path: Path) -> None:
    """Стереть из MP4 и MOV место съёмки, модель телефона и прочие подписи.

    Файл состоит из вложенных блоков «размер, тип, содержимое». Блоки с подписями на месте
    превращаются в пустые (free): размер файла и смещения кадров не меняются."""
    left = 100_000  # блоков; файл из миллиардов пустых блоков не должен занять сервер надолго

    def walk(f, pos: int, end: int, top: bool) -> None:
        nonlocal left
        while pos + 8 <= end and left > 0:
            left -= 1
            f.seek(pos)
            head = f.read(16)
            size, kind, skip = int.from_bytes(head[:4], "big"), head[4:8], 8
            if size == 1:
                size, skip = int.from_bytes(head[8:], "big"), 16
            elif size == 0 and top:
                size = end - pos
            if size < skip or pos + size > end:
                return
            if kind in (b"udta", b"meta", b"uuid"):
                f.seek(pos + 4)
                f.write(b"free")
                f.seek(pos + skip)
                for i in range(0, size - skip, CHUNK):
                    f.write(bytes(min(CHUNK, size - skip - i)))
            elif kind in (b"moov", b"trak", b"mdia", b"minf", b"moof", b"traf"):
                walk(f, pos + skip, pos + size, False)
            pos += size

    with open(path, "r+b") as f:
        walk(f, 0, path.stat().st_size, True)


def describe(path: Path, options: dict | None = None) -> dict:
    """Описание файла для сообщения: имя, тип, размер, габариты и размытая заглушка."""
    o = options or {}
    mime = mime_of(path.name)
    kind = mime.split("/")[0] if mime.startswith(("image/", "video/", "audio/")) else "file"
    meta = {"file": path.name, "name": display_name(path.name), "mime": mime, "size": path.stat().st_size}
    if kind == "image" and (img := _opened(path)) is not None:
        if mime == "image/gif":
            kind = "gif"
        shown = ImageOps.exif_transpose(img)
        meta["w"], meta["h"] = shown.size
        tiny = shown.convert("RGB")
        tiny.thumbnail((16, 16))
        buf = io.BytesIO()
        tiny.save(buf, "WEBP", quality=40)
        meta["blur"] = "data:image/webp;base64," + base64.b64encode(buf.getvalue()).decode()
    elif kind == "image":
        kind = "file"  # не открылось — показываем как обычный файл
    if kind == "video" and o.get("w") and o.get("h"):
        meta["w"], meta["h"] = o["w"], o["h"]
    if kind == "audio" and o.get("peaks"):
        kind = "voice"
        meta["peaks"], meta["duration"] = o["peaks"], o.get("duration")
    return {**meta, "kind": "file" if o.get("as_file") and kind in ("image", "gif") else kind}


def make_thumb(src: Path, dst: Path) -> None:
    img = _opened(src)
    if img is None:
        return
    out = ImageOps.exif_transpose(img)
    out.thumbnail((THUMB_SIDE, THUMB_SIDE), Image.LANCZOS)
    if out.mode not in ("RGB", "RGBA"):
        out = out.convert("RGBA" if "transparency" in out.info else "RGB")
    tmp = dst.with_name(f"{dst.name}.{uuid.uuid4().hex}")  # два запроса сразу не испортят файл
    out.save(tmp, "WEBP", quality=80)
    tmp.replace(dst)


async def store(db, room: Room, tmp: Path, name: str, options: dict) -> dict:
    """Готовый файл → в медиа комнаты (с обработкой) и в таблицу files."""
    def work() -> dict:
        dst = room_dir(room) / stored_name(name)
        shutil.move(tmp, dst)
        if ext_of(name) in PHOTO_EXTS:
            dst = clean_photo(dst, compress=not options.get("as_file"))
        elif ext_of(name) in VIDEO_EXTS:
            clean_video(dst)
        return describe(dst, options)

    async with heavy:
        meta = await asyncio.to_thread(work)
    db.add(File(room_id=room.id, file=meta["file"], meta=meta))
    await db.commit()
    asyncio.get_running_loop().run_in_executor(None, cleanup)
    return meta


async def attach(db, room: Room, names: list[str]) -> list[dict]:
    """Имена загруженных файлов → описания для сообщения."""
    if len(names) > MAX_PER_MESSAGE:
        raise ApiError("too_many_files", 400)
    rows = await db.scalars(select(File).where(File.room_id == room.id, File.file.in_(names)))
    found = {f.file: f.meta for f in rows}
    if any(n not in found or not (config.ROOMS / room.code / "media" / n).is_file() for n in names):
        raise ApiError("media_not_found", 400)
    return [found[n] for n in names]


def link_or_copy(src: Path, dst: Path) -> None:
    try:
        os.link(src, dst)
    except OSError:
        shutil.copyfile(src, dst)


async def clone(db, src: Path, room: Room, meta: dict) -> dict:
    """Тот же файл в другой комнате: жёсткая ссылка, место не тратится."""
    if not src.is_file():
        raise ApiError("media_not_found", 400)
    dst = room_dir(room) / stored_name(meta["name"])
    await asyncio.to_thread(link_or_copy, src, dst)
    meta = {**meta, "file": dst.name}
    db.add(File(room_id=room.id, file=dst.name, meta=meta))
    return meta


async def drop_unused(db, room: Room, attachments: list[dict]) -> None:
    """Сообщение удалено — удалить и его файлы, если на них никто больше не ссылается."""
    for a in attachments:
        used = await db.scalar(select(Message.id).where(
            Message.room_id == room.id, Message.attachments.contains([{"file": a["file"]}])).limit(1))
        if used:
            continue
        await db.execute(delete(File).where(File.room_id == room.id, File.file == a["file"]))
        for path in (config.ROOMS / room.code / "media" / a["file"],
                     config.ROOMS / room.code / "thumbs" / (a["file"] + ".webp")):
            path.unlink(missing_ok=True)
    await db.commit()


router = APIRouter(prefix="/api", tags=["файлы"])


class UploadStart(BaseModel):
    name: str = Field(min_length=1, max_length=1000)
    size: int = Field(gt=0)
    as_file: bool = False                 # оригинал без сжатия
    duration: float | None = Field(None, ge=0, le=36000)
    peaks: list[int] | None = Field(None, max_length=100)  # волна голосового, 0…100
    w: int | None = Field(None, ge=1, le=16384)  # габариты видео: измеряет клиент
    h: int | None = Field(None, ge=1, le=16384)


async def _writable(db, room_id: int, c) -> Room:
    from .rooms import access
    room, _ = await access(db, room_id, c, write=True)
    return room


def _check_size(size: int, c: Caller, request: Request) -> None:
    if c.anon:
        if size > config.MAX_GUEST_UPLOAD:
            raise ApiError("guest_too_large", 413)
        guest_files.take(client_ip(request))
    elif size > config.MAX_UPLOAD:
        raise ApiError("too_large", 413)


async def _upload(db, upload_id: str, c) -> tuple[Upload, Path]:
    u = await db.get(Upload, upload_id)
    if u is None or u.login != c.login:
        raise ApiError("not_found", 404)
    return u, config.UPLOADS / u.id


@router.post("/rooms/{room_id}/uploads", status_code=201)
async def upload_start(room_id: int, d: UploadStart, request: Request, db: DB, c: AnyCaller):
    """Начать загрузку. Дальше — PUT кусков по ``chunk`` байт и ``finish``."""
    room = await _writable(db, room_id, c)
    _check_size(d.size, c, request)
    options = {"as_file": d.as_file, "duration": d.duration, "w": d.w, "h": d.h,
               "peaks": [max(0, min(100, p)) for p in d.peaks or []]}
    name = d.name if len(d.name) <= 200 else d.name[-200:]
    u = Upload(id=uuid.uuid4().hex, room_id=room.id, login=c.login, name=name, size=d.size, options=options)
    db.add(u)
    await db.commit()
    config.UPLOADS.mkdir(parents=True, exist_ok=True)
    (config.UPLOADS / u.id).touch()
    return {"id": u.id, "offset": 0, "chunk": CHUNK}


@router.get("/uploads/{upload_id}")
async def upload_state(upload_id: str, db: DB, c: AnyCaller):
    """Сколько уже принято — чтобы продолжить после обрыва."""
    u, path = await _upload(db, upload_id, c)
    return {"id": u.id, "offset": path.stat().st_size, "size": u.size, "chunk": CHUNK}


@router.put("/uploads/{upload_id}")
async def upload_chunk(upload_id: str, offset: int, request: Request, db: DB, c: AnyCaller):
    u, path = await _upload(db, upload_id, c)
    have = path.stat().st_size
    if offset != have:
        return {"offset": have}  # повтор или пропуск: клиент продолжит с верного места
    data = bytearray()  # кусок целиком в памяти: оборванный запрос не портит файл
    async for part in request.stream():
        data += part
        if len(data) > CHUNK or have + len(data) > u.size:
            raise ApiError("too_large", 413)
    if path.stat().st_size != have:
        return {"offset": path.stat().st_size}  # параллельный повтор того же куска
    with open(path, "ab") as f:
        f.write(data)
    return {"offset": have + len(data)}


@router.post("/uploads/{upload_id}/finish")
async def upload_finish(upload_id: str, db: DB, c: AnyCaller):
    u, path = await _upload(db, upload_id, c)
    room = await _writable(db, u.room_id, c)
    if path.stat().st_size != u.size:
        raise ApiError("incomplete", 409)
    await db.delete(u)
    return await store(db, room, path, u.name, u.options)


@router.delete("/uploads/{upload_id}", status_code=204)
async def upload_cancel(upload_id: str, db: DB, c: AnyCaller):
    u, path = await _upload(db, upload_id, c)
    path.unlink(missing_ok=True)
    await db.delete(u)
    await db.commit()


@router.post("/rooms/{room_id}/media", status_code=201)
async def upload_simple(room_id: int, request: Request, db: DB, c: AnyCaller):
    """Загрузка одним запросом — её используют установленные десктоп и Android.

    Форма читается здесь, а не параметром: иначе сервер принял бы гигабайты до проверки доступа."""
    room = await _writable(db, room_id, c)
    if "content-length" not in request.headers:  # без размера предел не проверить
        raise ApiError("bad_request", 411)
    _check_size(int(request.headers["content-length"]) - 10_000, c, request)  # с запасом на обёртку формы
    file = (await request.form(max_files=1)).get("file")
    if not isinstance(file, UploadFile) or not file.filename:
        raise ApiError("no_file", 400)
    config.UPLOADS.mkdir(parents=True, exist_ok=True)
    tmp = config.UPLOADS / uuid.uuid4().hex
    with open(tmp, "wb") as f:
        await asyncio.to_thread(shutil.copyfileobj, file.file, f)
    meta = await store(db, room, tmp, file.filename, {})
    return {"ok": True, "filename": meta["file"], "mime_type": meta["mime"], "size": meta["size"]}


def _serve(path: Path, mime: str, name: str, attachment: bool) -> FileResponse:
    return FileResponse(path, media_type=mime, filename=name,
                        content_disposition_type="attachment" if attachment else "inline",
                        headers={"X-Content-Type-Options": "nosniff",
                                 "Content-Security-Policy": "default-src 'none'; sandbox",
                                 "Cache-Control": "private, max-age=31536000, immutable"})


@router.get("/rooms/{room_id}/media/{filename}")
async def download(room_id: int, filename: str, db: DB, c: AnyCaller, download: bool = False, thumb: bool = False):
    """Файл целиком или частью (Range). ``thumb=1`` — превью для ленты, ``download=1`` — сохранить."""
    from .rooms import access
    room, _ = await access(db, room_id, c)
    if os.path.basename(filename) != filename or filename.startswith("."):
        raise ApiError("not_found", 404)
    path = config.ROOMS / room.code / "media" / filename
    if not path.is_file():
        raise ApiError("not_found", 404)
    mime = mime_of(filename)
    if thumb and mime.startswith("image/"):
        small = room_dir(room, "thumbs") / (filename + ".webp")
        if not small.is_file():
            async with heavy:
                await asyncio.to_thread(make_thumb, path, small)
        if small.is_file():
            return _serve(small, "image/webp", "thumb.webp", False)
    return _serve(path, mime, display_name(filename), download or not is_inline(mime))


@router.get("/messages/{message_id}/album.zip")
async def album(message_id: int, db: DB, c: AnyCaller):
    """«Сохранить альбом»: все вложения сообщения одним архивом."""
    from .rooms import access
    m = await db.get(Message, message_id)
    if m is None or not m.attachments:
        raise ApiError("not_found", 404)
    room, _ = await access(db, m.room_id, c)
    fd, tmp = tempfile.mkstemp(suffix=".zip")

    def pack():
        with os.fdopen(fd, "wb") as f, zipfile.ZipFile(f, "w", zipfile.ZIP_STORED) as z:
            for i, a in enumerate(m.attachments, 1):
                src = config.ROOMS / room.code / "media" / a["file"]
                if src.is_file():
                    z.write(src, f"{i:02d}_{a['name']}")

    await asyncio.to_thread(pack)
    return FileResponse(tmp, media_type="application/zip", filename=f"mys-album-{message_id}.zip",
                        background=BackgroundTask(os.unlink, tmp))


# Чистка

def cleanup(threshold: float | None = None) -> list[Path]:
    """Диск занят выше порога — удалить старые медиа: сначала не фото, потом фото."""
    limit = config.CLEANUP_THRESHOLD if threshold is None else threshold
    if not config.ROOMS.is_dir() or limit >= 1:
        return []
    usage = shutil.disk_usage(config.ROOMS)
    excess = usage.used - int(usage.total * limit)
    if excess <= 0:
        return []
    files = [(ext_of(p.name) in PHOTO_EXTS, p.stat().st_mtime, p) for p in config.ROOMS.glob("*/media/*")]
    removed = []
    for _, _, path in sorted(files):
        if excess <= 0:
            break
        excess -= path.stat().st_size
        path.unlink(missing_ok=True)
        removed.append(path)
    return removed


async def drop_stale_uploads(db) -> None:
    """Брошенные загрузки старше суток."""
    old = list(await db.scalars(select(Upload).where(Upload.created_at < utcnow() - timedelta(days=1))))
    for u in old:
        (config.UPLOADS / u.id).unlink(missing_ok=True)
        await db.delete(u)
    await db.commit()


async def drop_orphans(db) -> None:
    """Файл загрузили, а сообщение так и не отправили: через сутки удалить."""
    planned = {(s.room_id, name) for s in await db.scalars(select(Scheduled))
               for name in [*(s.payload.get("attachments") or []), s.payload.get("media")]}
    sent = select(Message.id).where(Message.room_id == File.room_id, Message.attachments.contains(
        func.jsonb_build_array(func.jsonb_build_object("file", File.file)))).exists()
    for f, code in (await db.execute(select(File, Room.code).join(Room, Room.id == File.room_id).where(~sent))).all():
        path = config.ROOMS / code / "media" / f.file
        if (f.room_id, f.file) in planned or (path.is_file() and path.stat().st_mtime > time.time() - 86400):
            continue
        path.unlink(missing_ok=True)
        (config.ROOMS / code / "thumbs" / (f.file + ".webp")).unlink(missing_ok=True)
        await db.delete(f)
    await db.commit()


def png_square(data: bytes, side: int = 256) -> bytes:
    """Аватарка: квадрат PNG без метаданных."""
    try:
        img = Image.open(io.BytesIO(data))
        if img.format not in ("PNG", "JPEG", "WEBP"):
            raise ApiError("bad_image", 400)
        img = ImageOps.fit(ImageOps.exif_transpose(img).convert("RGBA"), (side, side), Image.LANCZOS)
    except (OSError, ValueError, SyntaxError, Image.DecompressionBombError):
        raise ApiError("bad_image", 400) from None
    out = io.BytesIO()
    img.save(out, "PNG")
    return out.getvalue()

