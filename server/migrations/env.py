import asyncio
import sys
from pathlib import Path

from alembic import context

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from mys_server.crypto import EncryptedJSON, EncryptedText  # noqa: E402
from mys_server.db import engine  # noqa: E402
from mys_server.models import Base  # noqa: E402


def _render(kind, obj, _):
    """В миграциях зашифрованные колонки — обычный текст: ключи им не нужны."""
    return "sa.Text()" if kind == "type" and isinstance(obj, (EncryptedText, EncryptedJSON)) else False


def _run(conn):
    context.configure(connection=conn, target_metadata=Base.metadata, render_item=_render)
    with context.begin_transaction():
        context.run_migrations()


async def main():
    async with engine.begin() as conn:
        await conn.run_sync(_run)
    await engine.dispose()


asyncio.run(main())
