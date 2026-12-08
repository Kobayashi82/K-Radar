"""K-Radar API (phase 1: registration, invites, pairing, friends, settings)."""

import hashlib
import hmac
import secrets
import sqlite3
import time
from collections.abc import AsyncIterator, Iterator
from contextlib import asynccontextmanager
from typing import Annotated

from fastapi import Depends, FastAPI, Header, HTTPException, Request
from pydantic import BaseModel, Field, field_validator

from . import __version__, config, db, geo
from .ratelimit import FailureLimiter


@asynccontextmanager
async def lifespan(_: FastAPI) -> AsyncIterator[None]:
    db.migrate()
    yield


app = FastAPI(title="K-Radar", version=__version__, docs_url=None, redoc_url=None, openapi_url=None, lifespan=lifespan)
limiter = FailureLimiter()


# ── helpers ──────────────────────────────────────────────────────────


def now() -> int:
    return int(time.time())


def hash_token(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


def new_invite_code() -> str:
    return "".join(secrets.choice(config.INVITE_ALPHABET) for _ in range(config.INVITE_LENGTH))


def normalize_code(code: str) -> str:
    return code.strip().upper().replace("-", "").replace(" ", "")


def client_ip(request: Request) -> str:
    # -- Behind Caddy (on loopback) the real client is in X-Forwarded-For; Caddy overwrites what the client sends.
    host = request.client.host if request.client else ""
    if host in ("127.0.0.1", "::1"):
        forwarded = request.headers.get("x-forwarded-for", "")
        if forwarded:
            return forwarded.split(",")[0].strip()
    return host


def pair_key(a: int, b: int) -> tuple[int, int]:
    return (a, b) if a < b else (b, a)


def get_conn() -> Iterator[sqlite3.Connection]:
    conn = db.connect()
    try:
        yield conn
    finally:
        conn.close()


Conn = Annotated[sqlite3.Connection, Depends(get_conn)]


def current_user(conn: Conn, authorization: Annotated[str | None, Header()] = None) -> int:
    if not authorization or not authorization.lower().startswith("bearer "):
        raise HTTPException(401, "missing token")
    row = conn.execute(
        "SELECT user_id FROM devices WHERE token_hash = ?", (hash_token(authorization[7:].strip()),)
    ).fetchone()
    if row is None:
        raise HTTPException(401, "invalid token")
    conn.execute("UPDATE devices SET last_seen = ? WHERE user_id = ?", (now(), row["user_id"]))
    return row["user_id"]


User = Annotated[int, Depends(current_user)]


def check_name(v: str) -> str:
    v = " ".join(v.split())
    if not v:
        raise ValueError("empty name")
    if len(v) > config.NAME_MAX:
        raise ValueError("name too long")
    return v


def create_pair(conn: sqlite3.Connection, a: int, b: int) -> bool:
    """Pairs a and b (both directions armed for alerts). False if they already were."""
    ua, ub = pair_key(a, b)
    cur = conn.execute(
        "INSERT OR IGNORE INTO pairs (user_a, user_b, created_at, ble_key) VALUES (?, ?, ?, ?)",
        (ua, ub, now(), secrets.token_bytes(32)),
    )
    if cur.rowcount == 0:
        return False
    conn.executemany(
        "INSERT OR REPLACE INTO alert_state (user_id, other_id, armed) VALUES (?, ?, 1)", [(a, b), (b, a)]
    )
    return True


def take_invite(conn: sqlite3.Connection, code: str) -> int | None:
    """Consumes a valid invite (one use). Returns its owner, or None."""
    conn.execute("DELETE FROM invites WHERE expires_at <= ?", (now(),))
    row = conn.execute("SELECT user_id FROM invites WHERE code = ?", (code,)).fetchone()
    if row is None:
        return None
    conn.execute("DELETE FROM invites WHERE code = ?", (code,))
    return row["user_id"]


# ── models ───────────────────────────────────────────────────────────


class RegisterIn(BaseModel):
    name: str
    secret: str | None = None
    invite: str | None = None

    _name = field_validator("name")(check_name)


class RegisterOut(BaseModel):
    user_id: int
    token: str
    ntfy_topic: str
    paired_with: int | None = None


class InviteOut(BaseModel):
    code: str
    expires_at: int


class AcceptOut(BaseModel):
    friend_id: int
    name: str


class Friend(BaseModel):
    id: int
    name: str
    paired_at: int
    last_seen: int | None = None
    distance_m: float | None = None
    bearing_deg: float | None = None
    position_ts: int | None = None
    accuracy_m: float | None = None


class SettingsIn(BaseModel):
    name: str | None = None
    ghost: bool | None = None

    @field_validator("name")
    @classmethod
    def _name(cls, v: str | None) -> str | None:
        return None if v is None else check_name(v)


class SettingsOut(BaseModel):
    user_id: int
    name: str
    ghost: bool


class Health(BaseModel):
    ok: bool = True
    version: str = Field(default=__version__)


# ── routes ───────────────────────────────────────────────────────────


@app.get("/health")
def health() -> Health:
    return Health()


@app.post("/register")
def register(body: RegisterIn, request: Request, conn: Conn) -> RegisterOut:
    ip_key = f"ip:{client_ip(request)}"
    if limiter.blocked(ip_key):
        raise HTTPException(429, "too many attempts")

    with db.transaction(conn):
        # -- inviter: who invited (pair with them), 0 = the registration secret, None = refused
        inviter = None
        if body.invite:
            inviter = take_invite(conn, normalize_code(body.invite))
        elif body.secret and config.REGISTER_SECRET:
            if hmac.compare_digest(body.secret.encode(), config.REGISTER_SECRET.encode()):
                inviter = 0
        if inviter is None:
            limiter.fail(ip_key)
            raise HTTPException(403, "invalid secret or invite")

        t = now()
        user_id = conn.execute("INSERT INTO users (name, created_at) VALUES (?, ?)", (body.name, t)).lastrowid
        token = secrets.token_urlsafe(32)
        topic = "kr-" + secrets.token_urlsafe(18)
        conn.execute(
            "INSERT INTO devices (user_id, token_hash, ntfy_topic, created_at, last_seen) VALUES (?, ?, ?, ?, ?)",
            (user_id, hash_token(token), topic, t, t),
        )
        conn.execute("INSERT INTO settings (user_id) VALUES (?)", (user_id,))
        paired = None
        if inviter:
            create_pair(conn, user_id, inviter)
            paired = inviter
    return RegisterOut(user_id=user_id, token=token, ntfy_topic=topic, paired_with=paired)


@app.post("/invites")
def create_invite(user: User, conn: Conn) -> InviteOut:
    with db.transaction(conn):
        conn.execute("DELETE FROM invites WHERE expires_at <= ?", (now(),))
        expires = now() + config.INVITE_TTL_S
        while True:
            code = new_invite_code()
            try:
                conn.execute("INSERT INTO invites (code, user_id, expires_at) VALUES (?, ?, ?)", (code, user, expires))
                break
            except sqlite3.IntegrityError:
                continue
    return InviteOut(code=code, expires_at=expires)


@app.post("/invites/{code}/accept")
def accept_invite(code: str, user: User, request: Request, conn: Conn) -> AcceptOut:
    keys = (f"ip:{client_ip(request)}", f"user:{user}")
    if limiter.blocked(*keys):
        raise HTTPException(429, "too many attempts")
    with db.transaction(conn):
        code = normalize_code(code)
        row = conn.execute("SELECT user_id FROM invites WHERE code = ? AND expires_at > ?", (code, now())).fetchone()
        if row is None:
            limiter.fail(*keys)
            raise HTTPException(404, "invalid or expired code")
        inviter = row["user_id"]
        if inviter == user:
            raise HTTPException(400, "that is your own code")
        take_invite(conn, code)
        create_pair(conn, user, inviter)
        name = conn.execute("SELECT name FROM users WHERE id = ?", (inviter,)).fetchone()["name"]
    return AcceptOut(friend_id=inviter, name=name)


@app.get("/friends")
def friends(user: User, conn: Conn) -> list[Friend]:
    me = conn.execute("SELECT lat, lon FROM positions WHERE user_id = ?", (user,)).fetchone()
    rows = conn.execute(
        """
        SELECT u.id, u.name, pr.created_at AS paired_at, d.last_seen, s.ghost,
               p.lat, p.lon, p.accuracy_m, p.ts
        FROM pairs pr
        JOIN users u ON u.id = CASE WHEN pr.user_a = ? THEN pr.user_b ELSE pr.user_a END
        LEFT JOIN devices d ON d.user_id = u.id
        LEFT JOIN settings s ON s.user_id = u.id
        LEFT JOIN positions p ON p.user_id = u.id
        WHERE pr.user_a = ? OR pr.user_b = ?
        ORDER BY u.name COLLATE NOCASE
        """,
        (user, user, user),
    ).fetchall()
    out = []
    for r in rows:
        f = Friend(id=r["id"], name=r["name"], paired_at=r["paired_at"])
        # -- A friend in ghost mode: nothing but the name.
        if not r["ghost"]:
            f.last_seen = r["last_seen"]
            if r["lat"] is not None and me is not None:
                f.distance_m = round(geo.distance_m(me["lat"], me["lon"], r["lat"], r["lon"]), 1)
                f.bearing_deg = round(geo.bearing_deg(me["lat"], me["lon"], r["lat"], r["lon"]), 1)
                f.position_ts = r["ts"]
                f.accuracy_m = r["accuracy_m"]
        out.append(f)
    return out


@app.delete("/friends/{friend_id}", status_code=204)
def unpair(friend_id: int, user: User, conn: Conn) -> None:
    a, b = pair_key(user, friend_id)
    with db.transaction(conn):
        cur = conn.execute("DELETE FROM pairs WHERE user_a = ? AND user_b = ?", (a, b))
        if cur.rowcount == 0:
            raise HTTPException(404, "not paired")
        conn.execute(
            "DELETE FROM alert_state WHERE (user_id = ? AND other_id = ?) OR (user_id = ? AND other_id = ?)",
            (user, friend_id, friend_id, user),
        )


def read_settings(conn: sqlite3.Connection, user: int) -> SettingsOut:
    r = conn.execute(
        "SELECT u.id, u.name, s.ghost FROM users u JOIN settings s ON s.user_id = u.id WHERE u.id = ?", (user,)
    ).fetchone()
    return SettingsOut(user_id=r["id"], name=r["name"], ghost=bool(r["ghost"]))


@app.get("/settings")
def get_settings(user: User, conn: Conn) -> SettingsOut:
    return read_settings(conn, user)


@app.put("/settings")
def put_settings(body: SettingsIn, user: User, conn: Conn) -> SettingsOut:
    with db.transaction(conn):
        if body.name is not None:
            conn.execute("UPDATE users SET name = ? WHERE id = ?", (body.name, user))
        if body.ghost is not None:
            conn.execute("UPDATE settings SET ghost = ? WHERE user_id = ?", (int(body.ghost), user))
    return read_settings(conn, user)


def run() -> None:
    import uvicorn

    uvicorn.run(app, host=config.HOST, port=config.PORT, proxy_headers=False, server_header=False, log_level="warning")


if __name__ == "__main__":
    run()
