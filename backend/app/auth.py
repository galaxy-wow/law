"""Local development account service using FastAPI Users and SQLite.

Use one FastAPI lifespan per process. Never mount the upstream generic user
management router here. The app exposes only its own narrow profile endpoints.
"""

import base64
import hashlib
import hmac
import os
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Depends, FastAPI, HTTPException, Response
from fastapi_users import (
    BaseUserManager,
    FastAPIUsers,
    UUIDIDMixin,
    exceptions,
    schemas,
)
from fastapi_users.authentication import AuthenticationBackend, BearerTransport
from fastapi_users.authentication.strategy.db import DatabaseStrategy
from fastapi_users_db_sqlalchemy import (
    SQLAlchemyBaseUserTableUUID,
    SQLAlchemyUserDatabase,
)
from fastapi_users_db_sqlalchemy.access_token import (
    SQLAlchemyAccessTokenDatabase,
    SQLAlchemyBaseAccessTokenTableUUID,
)
from pydantic import (
    BaseModel,
    ConfigDict,
    EmailStr,
    SecretStr,
    StringConstraints,
    field_validator,
)
from sqlalchemy import String, URL, delete, event, text
from . import config
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import (
    AsyncEngine,
    AsyncSession,
    async_sessionmaker,
    create_async_engine,
)
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column
from starlette.concurrency import run_in_threadpool


LIFETIME = 24 * 60 * 60
_engine: AsyncEngine | None = None
_sessions: async_sessionmaker[AsyncSession] | None = None
_pepper: bytes | None = None


class Base(DeclarativeBase):
    pass


class User(SQLAlchemyBaseUserTableUUID, Base):
    display_name: Mapped[str] = mapped_column(String(32), default="明路用户")


class Token(SQLAlchemyBaseAccessTokenTableUUID, Base):
    pass


async def init_auth() -> None:
    global _engine, _sessions, _pepper
    if _engine is not None:
        raise RuntimeError("Only one account database may be open per process")
    location = config.path("MINGLU_AUTH_DB","minglu-auth.sqlite3")
    if location == config.path("MINGLU_DB","public.db"):
        raise ValueError("Account database and law database must be separate")
    location.parent.mkdir(parents=True, exist_ok=True)
    secret = os.environ.get("MINGLU_AUTH_SECRET") or None
    if secret is not None and len(secret.encode()) < 32:
        raise ValueError(
            "MINGLU_AUTH_SECRET must contain at least 32 bytes if supplied"
        )
    url = URL.create("sqlite+aiosqlite", database=str(location))
    engine = create_async_engine(url, hide_parameters=True)

    @event.listens_for(engine.sync_engine, "connect")
    def foreign_keys(connection, _):
        connection.execute("PRAGMA foreign_keys=ON")

    try:
        async with engine.begin() as connection:
            await connection.run_sync(Base.metadata.create_all)
            cutoff = datetime.now(timezone.utc) - timedelta(seconds=LIFETIME)
            await connection.execute(delete(Token).where(Token.created_at < cutoff))
    except BaseException:
        await engine.dispose()
        raise
    _engine = engine
    _sessions = async_sessionmaker(engine, expire_on_commit=False)
    _pepper = secret.encode() if secret else None


async def ready():
    if _engine is None or _sessions is None:
        return False
    try:
        async with _engine.connect() as connection:
            await connection.execute(text("SELECT id FROM user LIMIT 1"))
            await connection.execute(text("SELECT created_at FROM accesstoken LIMIT 1"))
            return True
    except Exception:
        return False


async def close_auth() -> None:
    global _engine, _sessions, _pepper
    if _engine is not None:
        await _engine.dispose()
    _engine = _sessions = _pepper = None


async def db_session():
    if _sessions is None:
        raise RuntimeError("Call init_auth in the FastAPI lifespan")
    async with _sessions() as session:
        yield session


def token_digest(raw: str) -> str:
    # DatabaseStrategy issues random bearer tokens. Never persist their raw value.
    data = raw.encode()
    digest = (
        hmac.digest(_pepper, data, "sha256")
        if _pepper
        else hashlib.sha256(data).digest()
    )
    return base64.urlsafe_b64encode(digest).rstrip(b"=").decode("ascii")


class SessionStore(SQLAlchemyAccessTokenDatabase[Token]):
    async def create(self, create_dict):
        raw = create_dict["token"]
        stored = await super().create({**create_dict, "token": token_digest(raw)})
        # This transient object is only used by DatabaseStrategy.write_token.
        return Token(token=raw, user_id=stored.user_id, created_at=stored.created_at)

    async def get_by_token(self, token, max_age=None):
        return await super().get_by_token(token_digest(token), max_age)


class Manager(UUIDIDMixin, BaseUserManager[User, UUID]):
    async def validate_password(self, password, user):
        if not 10 <= len(password) <= 128 or not password.strip():
            raise exceptions.InvalidPasswordException(
                reason="密码须为 10 到 128 个字符，不能全为空白。"
            )

    async def create(self, *args, **kwargs):
        try:
            return await super().create(*args, **kwargs)
        except IntegrityError as exc:
            # The same email may be registered concurrently.
            if "UNIQUE constraint failed: user.email" in str(exc.orig):
                raise exceptions.UserAlreadyExists() from None
            raise


async def get_manager(session: AsyncSession = Depends(db_session)):
    return Manager(SQLAlchemyUserDatabase(session, User))


async def get_strategy(session: AsyncSession = Depends(db_session)):
    return DatabaseStrategy(SessionStore(session, Token), lifetime_seconds=LIFETIME)


_backend = AuthenticationBackend(
    name="minglu",
    transport=BearerTransport(tokenUrl="auth/login"),
    get_strategy=get_strategy,
)
_auth = FastAPIUsers[User, UUID](get_manager, [_backend])
current_user = _auth.current_user(active=True)


async def model_owner(request):
    scheme, _, token = request.headers.get("authorization","").partition(" ")
    if scheme.lower() != "bearer" or not token or _sessions is None:
        return None
    async with _sessions() as session:
        strategy = await get_strategy(session)
        owner = await strategy.read_token(token,await get_manager(session))
        return owner.id if owner and owner.is_active else None
DisplayName = Annotated[
    str, StringConstraints(strip_whitespace=True, min_length=1, max_length=32)
]


class Signup(schemas.CreateUpdateDictModel):
    model_config = ConfigDict(extra="forbid")
    email: EmailStr
    password: str
    display_name: DisplayName = "明路用户"

    @field_validator("email")
    @classmethod
    def normalize_email(cls, value):
        return value.lower()


class Profile(BaseModel):
    model_config = ConfigDict(from_attributes=True)
    id: UUID
    email: EmailStr
    display_name: str
    is_verified: bool


class Rename(BaseModel):
    model_config = ConfigDict(extra="forbid")
    display_name: DisplayName


class Confirmation(BaseModel):
    model_config = ConfigDict(extra="forbid")
    password: SecretStr


_profiles = APIRouter(prefix="/users", tags=["account"])


@_profiles.get("/me", response_model=Profile)
async def me(user: User = Depends(current_user)):
    return user


@_profiles.post("/me/name", response_model=Profile)
@_profiles.patch("/me", response_model=Profile)
async def rename(
    data: Rename,
    user: User = Depends(current_user),
    session: AsyncSession = Depends(db_session),
):
    user.display_name = data.display_name
    await session.commit()
    return user


@_profiles.delete("/me", status_code=204)
async def delete_me(
    data: Confirmation,
    user: User = Depends(current_user),
    session: AsyncSession = Depends(db_session),
    manager: Manager = Depends(get_manager),
):
    ok, _ = await run_in_threadpool(
        manager.password_helper.verify_and_update,
        data.password.get_secret_value(),
        user.hashed_password,
    )
    if not ok:
        raise HTTPException(status_code=403, detail="PASSWORD_CONFIRMATION_FAILED")
    # One transaction, scoped to the authenticated subject. Other accounts stay intact.
    await session.execute(delete(Token).where(Token.user_id == user.id))
    await session.delete(user)
    await session.commit()
    return Response(status_code=204)


def mount_auth(app: FastAPI) -> None:
    app.include_router(
        _auth.get_register_router(Profile, Signup), prefix="/auth", tags=["account"]
    )
    app.include_router(
        _auth.get_auth_router(_backend), prefix="/auth", tags=["account"]
    )
    app.include_router(_profiles)
