"""Модели БД. Время — UTC без пояса (так его отдаёт API: клиенты считают его UTC)."""
from datetime import datetime, timezone

from sqlalchemy import BigInteger, ForeignKey, Index, String, UniqueConstraint
from sqlalchemy.dialects.postgresql import JSONB
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column

from .crypto import EncryptedJSON, EncryptedText


def utcnow() -> datetime:
    return datetime.now(timezone.utc).replace(tzinfo=None)


class Base(DeclarativeBase):
    pass


class User(Base):
    __tablename__ = "users"
    id: Mapped[int] = mapped_column(primary_key=True)
    login: Mapped[str] = mapped_column(String(64), unique=True)
    password_hash: Mapped[str] = mapped_column(String(256))
    created_at: Mapped[datetime] = mapped_column(default=utcnow)
    share_read: Mapped[bool] = mapped_column(default=True)
    share_online: Mapped[bool] = mapped_column(default=True)
    avatar: Mapped[str | None] = mapped_column(String(64))           # файл в data/avatars
    avatar_rev: Mapped[int] = mapped_column(default=0, server_default="0")
    name: Mapped[str | None] = mapped_column(String(32))             # как показывать; у разных людей может совпадать


class Room(Base):
    __tablename__ = "rooms"
    id: Mapped[int] = mapped_column(primary_key=True)
    code: Mapped[str] = mapped_column(String(10), unique=True)
    name: Mapped[str] = mapped_column(String(64), default="")
    is_open: Mapped[bool] = mapped_column(default=True)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)
    creator_login: Mapped[str] = mapped_column(String(64))
    personal_login: Mapped[str | None] = mapped_column(String(64), unique=True)
    is_dialog: Mapped[bool] = mapped_column(default=False)
    dialog_proposed_by: Mapped[str | None] = mapped_column(String(64))
    avatar: Mapped[str | None] = mapped_column(String(64))
    avatar_rev: Mapped[int] = mapped_column(default=0)


class Member(Base):
    __tablename__ = "room_members"
    __table_args__ = (UniqueConstraint("room_id", "login", name="uq_room_member"),)
    id: Mapped[int] = mapped_column(primary_key=True)
    room_id: Mapped[int] = mapped_column(ForeignKey("rooms.id", ondelete="CASCADE"))
    login: Mapped[str] = mapped_column(String(64), index=True)
    joined_at: Mapped[datetime] = mapped_column(default=utcnow)
    role: Mapped[str] = mapped_column(String(20), default="member")  # godfather/member/visitor/invited
    title: Mapped[str | None] = mapped_column(String(64))            # своё название диалога
    avatar: Mapped[str | None] = mapped_column(String(64))
    avatar_rev: Mapped[int] = mapped_column(default=0)
    last_read: Mapped[int | None]                                    # Message.id
    pinned_at: Mapped[datetime | None]                               # закреплённый чат
    archived_at: Mapped[datetime | None]                             # чат убран в архив


class Message(Base):
    __tablename__ = "messages"
    __table_args__ = (
        UniqueConstraint("room_id", "client_msg_id", name="uq_msg_client_id"),
        Index("ix_messages_room_id_id", "room_id", "id"),
    )
    id: Mapped[int] = mapped_column(primary_key=True)
    room_id: Mapped[int] = mapped_column(ForeignKey("rooms.id", ondelete="CASCADE"))
    author: Mapped[str] = mapped_column(String(64))
    text: Mapped[str] = mapped_column(EncryptedText, default="")
    created_at: Mapped[datetime] = mapped_column(default=utcnow)
    edited_at: Mapped[datetime | None]
    reply_to: Mapped[int | None] = mapped_column(ForeignKey("messages.id", ondelete="SET NULL"), index=True)
    client_msg_id: Mapped[str | None] = mapped_column(String(64))
    attachments: Mapped[list] = mapped_column(JSONB, default=list)   # см. media.describe
    forwarded_from: Mapped[str | None] = mapped_column(String(64))
    poll: Mapped[dict | None] = mapped_column(EncryptedJSON)         # {question, options, multiple, closed}
    preview: Mapped[dict | None] = mapped_column(EncryptedJSON)      # {url, title, description, image}
    pinned_at: Mapped[datetime | None]


class Vote(Base):
    __tablename__ = "poll_votes"
    message_id: Mapped[int] = mapped_column(ForeignKey("messages.id", ondelete="CASCADE"), primary_key=True)
    login: Mapped[str] = mapped_column(String(64), primary_key=True)
    option: Mapped[int] = mapped_column(primary_key=True)


class File(Base):
    """Загруженный в комнату файл; сообщение ссылается на него по имени."""
    __tablename__ = "files"
    __table_args__ = (UniqueConstraint("room_id", "file", name="uq_room_file"),)
    id: Mapped[int] = mapped_column(primary_key=True)
    room_id: Mapped[int] = mapped_column(ForeignKey("rooms.id", ondelete="CASCADE"))
    file: Mapped[str] = mapped_column(String(256))
    meta: Mapped[dict] = mapped_column(JSONB)


class Upload(Base):
    """Незаконченная загрузка частями; сколько принято — размер файла в uploads/."""
    __tablename__ = "uploads"
    id: Mapped[str] = mapped_column(String(32), primary_key=True)
    room_id: Mapped[int] = mapped_column(ForeignKey("rooms.id", ondelete="CASCADE"))
    login: Mapped[str] = mapped_column(String(64))
    name: Mapped[str] = mapped_column(String(200))
    size: Mapped[int] = mapped_column(BigInteger)
    options: Mapped[dict] = mapped_column(JSONB, default=dict)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class Scheduled(Base):
    __tablename__ = "scheduled_messages"
    id: Mapped[int] = mapped_column(primary_key=True)
    room_id: Mapped[int] = mapped_column(ForeignKey("rooms.id", ondelete="CASCADE"))
    author: Mapped[str] = mapped_column(String(64))
    payload: Mapped[dict] = mapped_column(EncryptedJSON)
    send_at: Mapped[datetime] = mapped_column(index=True)


class Gif(Base):
    __tablename__ = "gifs"
    id: Mapped[int] = mapped_column(primary_key=True)
    login: Mapped[str] = mapped_column(String(64), index=True)
    file: Mapped[str] = mapped_column(String(64))
    meta: Mapped[dict] = mapped_column(JSONB)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)


class AnonIdentity(Base):
    __tablename__ = "anon_identities"
    id: Mapped[int] = mapped_column(primary_key=True)  # это и есть номер анона
    fingerprint: Mapped[str] = mapped_column(String(64), unique=True)
    first_seen: Mapped[datetime] = mapped_column(default=utcnow)


class AuthToken(Base):
    """Вход в аккаунт: Bearer у приложений, кука у веба. Хранится только SHA-256."""
    __tablename__ = "auth_tokens"
    id: Mapped[int] = mapped_column(primary_key=True)
    login: Mapped[str] = mapped_column(String(64), ForeignKey("users.login", ondelete="CASCADE"), index=True)
    token_hash: Mapped[str] = mapped_column(String(64), unique=True)
    created_at: Mapped[datetime] = mapped_column(default=utcnow)
    last_used: Mapped[datetime] = mapped_column(default=utcnow)
    push_token: Mapped[str | None] = mapped_column(String(512))      # куда слать сигнал через Google, если включили
