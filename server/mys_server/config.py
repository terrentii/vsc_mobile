"""Настройки из окружения и ключи сервера."""
import os
from functools import lru_cache
import secrets
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DATA = Path(os.environ.get("MYS_DATA") or ROOT / "data")
DATABASE_URL = os.environ.get("DATABASE_URL", "postgresql+asyncpg://mys@127.0.0.1:5432/mys")
ROOMS, GIFS, UPLOADS, AVATARS = DATA / "rooms", DATA / "gifs", DATA / "uploads", DATA / "avatars"
# За nginx всегда HTTPS; на localhost без TLS — MYS_INSECURE_COOKIES=1
COOKIE_SECURE = os.environ.get("MYS_INSECURE_COOKIES") != "1"
MAX_UPLOAD = int(os.environ.get("MYS_MAX_UPLOAD", 5 * 1024**3))
MAX_GUEST_UPLOAD = int(os.environ.get("MYS_MAX_GUEST_UPLOAD", 100 * 1024**2))
REGISTER_LIMIT = int(os.environ.get("MYS_REGISTER_LIMIT", 10))  # новых аккаунтов в час с одного адреса
# Медиа чистятся, когда диск занят больше этой доли (1 — не чистить никогда)
CLEANUP_THRESHOLD = float(os.environ.get("MEDIA_CLEANUP_THRESHOLD", "0.70"))
MESH_PUBLIC_URL = os.environ.get("MESH_PUBLIC_URL") or None


def key(env: str, filename: str, generate) -> str:
    """Ключ из окружения либо из файла в DATA; нет нигде — создать один раз."""
    if value := os.environ.get(env, "").strip():
        return value
    path = DATA / filename
    if path.exists() and (value := path.read_text().strip()):
        return value
    DATA.mkdir(parents=True, exist_ok=True)
    value = generate()
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as f:
        f.write(value)
    return value


@lru_cache(1)
def secret_key() -> str:
    return key("SECRET_KEY", ".secret_key", lambda: secrets.token_hex(32))
