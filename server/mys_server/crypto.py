"""Шифрование содержимого сообщений в БД (Fernet).

Формат прежний — ``enc1:<токен>``: строки из старой SQLite переносятся как есть,
нужен только тот же ``.message_key``. Значения без префикса — старый открытый текст.
"""
import json
from functools import lru_cache

from cryptography.fernet import Fernet, InvalidToken
from sqlalchemy.types import Text, TypeDecorator

from . import config

PREFIX = "enc1:"


@lru_cache(1)
def _fernet() -> Fernet:
    return Fernet(config.key("MESSAGE_ENCRYPTION_KEY", ".message_key",
                             lambda: Fernet.generate_key().decode()))


def encrypt(value: str | None) -> str | None:
    return PREFIX + _fernet().encrypt(value.encode()).decode() if value else value


def decrypt(value: str | None) -> str | None:
    if not value or not value.startswith(PREFIX):
        return value
    try:
        return _fernet().decrypt(value[len(PREFIX):].encode()).decode()
    except InvalidToken:
        return value  # чужой ключ: показываем как есть, комнату не роняем


class EncryptedText(TypeDecorator):
    impl = Text
    cache_ok = True

    def process_bind_param(self, value, dialect):
        return encrypt(value)

    def process_result_value(self, value, dialect):
        return decrypt(value)


class EncryptedJSON(TypeDecorator):
    impl = Text
    cache_ok = True

    def process_bind_param(self, value, dialect):
        return None if value is None else encrypt(json.dumps(value, ensure_ascii=False))

    def process_result_value(self, value, dialect):
        return None if value is None else json.loads(decrypt(value))
