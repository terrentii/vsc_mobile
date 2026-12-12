from typing import Annotated

from fastapi import Depends
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine

from . import config

engine = create_async_engine(config.DATABASE_URL, pool_pre_ping=True,
                             hide_parameters=True)  # иначе тексты сообщений попали бы в журнал ошибок
Session = async_sessionmaker(engine, expire_on_commit=False)


async def _session():
    async with Session() as s:
        yield s


DB = Annotated[AsyncSession, Depends(_session)]


class ApiError(Exception):
    """Ошибка для клиента: ``{"error": code}`` с HTTP-статусом."""

    def __init__(self, code: str, status: int = 409):
        super().__init__(code)
        self.code, self.status = code, status
