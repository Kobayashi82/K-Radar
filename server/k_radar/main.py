"""K-Radar API (phase 1: registration, invites, pairing, friends, settings)."""

import base64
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

from . import __version__, config, db, fence, geo, push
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


def take_transfer(conn: sqlite3.Connection, code: str) -> int | None:
    """Consumes a valid transfer code (one use). Returns the account it moves, or None."""
    conn.execute("DELETE FROM transfers WHERE expires_at <= ?", (now(),))
    row = conn.execute("SELECT user_id FROM transfers WHERE code = ?", (code,)).fetchone()
    if row is None:
        return None
    conn.execute("DELETE FROM transfers WHERE code = ?", (code,))
    return row["user_id"]


def new_code(conn: sqlite3.Connection, table: str, user: int) -> tuple[str, int]:
    """A fresh one-use code in `invites` or `transfers` (never the same as one in the other table)."""
    conn.execute(f"DELETE FROM {table} WHERE expires_at <= ?", (now(),))
    expires = now() + config.INVITE_TTL_S
    while True:
        code = new_invite_code()
        taken = conn.execute(
            "SELECT 1 FROM invites WHERE code = ? UNION SELECT 1 FROM transfers WHERE code = ?", (code, code)
        ).fetchone()
        if not taken:
            conn.execute(f"INSERT INTO {table} (code, user_id, expires_at) VALUES (?, ?, ?)", (code, user, expires))
            return code, expires


# ── models ───────────────────────────────────────────────────────────


class RegisterIn(BaseModel):
    name: str = ""  # not needed when moving an account (it keeps its name)
    secret: str | None = None
    invite: str | None = None

    @field_validator("name")
    @classmethod
    def _name(cls, v: str) -> str:
        return check_name(v) if v.strip() else ""


class RegisterOut(BaseModel):
    user_id: int
    token: str
    ntfy_topic: str
    paired_with: int | None = None
    moved: bool = False  # an account moved from another phone (same user, same friends)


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


class LocationIn(BaseModel):
    lat: float = Field(ge=-90, le=90)
    lon: float = Field(ge=-180, le=180)
    accuracy_m: float = Field(gt=0, le=config.MAX_ACCURACY_M)


class FenceOut(BaseModel):
    lat: float
    lon: float
    radius_m: float


class AlertOut(BaseModel):
    friend_id: int
    name: str
    distance_m: float


class LocationOut(BaseModel):
    mode: str  # FENCE, NEAR, CLOSE, or GHOST (nothing is shared)
    fence: FenceOut | None = None
    interval_s: int
    high_accuracy: bool = False
    alerts: list[AlertOut] = []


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
        # -- A transfer code (the same field as an invite): this phone takes over that account
        if body.invite:
            moved = take_transfer(conn, normalize_code(body.invite))
            if moved is not None:
                token = secrets.token_urlsafe(32)
                topic = "kr-" + secrets.token_urlsafe(18)
                # -- One device per user (K-Radar.md §3): the old phone's token stops working now
                conn.execute(
                    "UPDATE devices SET token_hash = ?, ntfy_topic = ?, created_at = ?, last_seen = ? WHERE user_id = ?",
                    (hash_token(token), topic, now(), now(), moved),
                )
                forget_position(conn, moved)
                return RegisterOut(user_id=moved, token=token, ntfy_topic=topic, moved=True)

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

        if not body.name:
            raise HTTPException(422, "name required")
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
        code, expires = new_code(conn, "invites", user)
    return InviteOut(code=code, expires_at=expires)


@app.post("/transfer")
def create_transfer(user: User, conn: Conn) -> InviteOut:
    """A one-use code to move this account to another phone: entered there instead of an invite (10 min)."""
    with db.transaction(conn):
        code, expires = new_code(conn, "transfers", user)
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


class BleKey(BaseModel):
    friend_id: int
    key: str  # base64 of the pair's 32-byte key


@app.get("/ble-keys")
def ble_keys(user: User, conn: Conn) -> list[BleKey]:
    """
    The Bluetooth key of each pair this user is in (K-Radar.md phase 6): both phones of a pair advertise and look for
    HMAC-SHA256(key, window of 10 min) as a service UUID. Only the two members of a pair ever get its key. Friends in
    ghost mode are left out (they don't advertise either).
    """
    rows = conn.execute(
        """
        SELECT CASE WHEN pr.user_a = ? THEN pr.user_b ELSE pr.user_a END AS friend_id, pr.ble_key
        FROM pairs pr
        JOIN settings s ON s.user_id = CASE WHEN pr.user_a = ? THEN pr.user_b ELSE pr.user_a END AND s.ghost = 0
        WHERE pr.user_a = ? OR pr.user_b = ?
        """,
        (user, user, user, user),
    ).fetchall()
    return [BleKey(friend_id=r["friend_id"], key=base64.b64encode(r["ble_key"]).decode()) for r in rows]


class PushOut(BaseModel):
    url: str
    topic: str
    token: str


@app.get("/push")
def push_config(user: User, conn: Conn) -> PushOut | None:
    """Where this phone listens for pushes (ntfy): null if the server has none."""
    if not (push.available() and config.NTFY_APP_TOKEN):
        return None
    topic = conn.execute("SELECT ntfy_topic FROM devices WHERE user_id = ?", (user,)).fetchone()["ntfy_topic"]
    return PushOut(url=config.NTFY_PUBLIC_URL, topic=topic, token=config.NTFY_APP_TOKEN)


class RadarOpenIn(BaseModel):
    ids: list[int] = []


class RadarOpenOut(BaseModel):
    boosted: list[int] = []  # friends asked to go CLOSE (within NEAR_M)
    woken: list[int] = []  # friends asked for one report (NEAR_M – RADAR_FAR_M)


# -- (viewer, friend) -> last push for the radar (unix s): nobody can keep another phone busy
_radar_pushed: dict[tuple[int, int], int] = {}


@app.post("/radar/open")
def radar_open(body: RadarOpenIn, user: User, conn: Conn) -> RadarOpenOut:
    """
    The radar is open on these friends (empty = all); the app calls this on opening it and every minute while it stays
    open and in front (K-Radar.md §5.1, §5.4). Far (> RADAR_FAR_M): the last known position is enough. 1–50 km: one
    report. Within 1 km: CLOSE for RADAR_BOOST_S, renewed by the next call.
    """
    me = conn.execute("SELECT lat, lon FROM positions WHERE user_id = ?", (user,)).fetchone()
    out = RadarOpenOut()
    if me is None:
        return out
    wanted = set(body.ids)
    rows = conn.execute(
        """
        SELECT u.id, p.lat, p.lon
        FROM pairs pr
        JOIN users u ON u.id = CASE WHEN pr.user_a = ? THEN pr.user_b ELSE pr.user_a END
        JOIN settings s ON s.user_id = u.id AND s.ghost = 0
        JOIN positions p ON p.user_id = u.id
        WHERE pr.user_a = ? OR pr.user_b = ?
        """,
        (user, user, user),
    ).fetchall()
    t = now()
    for r in rows:
        if wanted and r["id"] not in wanted:
            continue
        if t - _radar_pushed.get((user, r["id"]), 0) < config.RADAR_WAKE_EVERY_S:
            continue
        d = geo.distance_m(me["lat"], me["lon"], r["lat"], r["lon"])
        if d < config.NEAR_M:
            out.boosted.append(r["id"])
        elif d < config.RADAR_FAR_M:
            out.woken.append(r["id"])
        else:
            continue
        _radar_pushed[(user, r["id"])] = t
    push.radar(out.boosted, t + config.RADAR_BOOST_S)
    push.wake(out.woken)
    return out


class RadarFriend(BaseModel):
    id: int
    name: str
    lat: float
    lon: float
    accuracy_m: float
    ts: int


@app.get("/radar")
def radar(user: User, conn: Conn, ids: str = "") -> list[RadarFriend]:
    """Last positions of the chosen friends (`ids=1,2`; empty = all), for the radar screen: the app works out
    distance and direction from its own fresh fix. Friends in ghost mode or never located are left out."""
    try:
        wanted = {int(x) for x in ids.split(",") if x.strip()}
    except ValueError:
        raise HTTPException(422, "ids: numbers separated by commas")
    rows = conn.execute(
        """
        SELECT u.id, u.name, p.lat, p.lon, p.accuracy_m, p.ts
        FROM pairs pr
        JOIN users u ON u.id = CASE WHEN pr.user_a = ? THEN pr.user_b ELSE pr.user_a END
        JOIN settings s ON s.user_id = u.id AND s.ghost = 0
        JOIN positions p ON p.user_id = u.id
        WHERE pr.user_a = ? OR pr.user_b = ?
        ORDER BY u.name COLLATE NOCASE
        """,
        (user, user, user),
    ).fetchall()
    return [RadarFriend(**dict(r)) for r in rows if not wanted or r["id"] in wanted]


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


def forget_position(conn: sqlite3.Connection, user: int) -> None:
    conn.execute("DELETE FROM positions WHERE user_id = ?", (user,))
    conn.execute("DELETE FROM fences WHERE user_id = ?", (user,))


@app.post("/location")
def location(body: LocationIn, user: User, conn: Conn) -> LocationOut:
    """A new position: returns the mode, the geofence and the interval (K-Radar.md §5), and the alerts for this user."""
    t = now()
    with db.transaction(conn):
        if conn.execute("SELECT ghost FROM settings WHERE user_id = ?", (user,)).fetchone()["ghost"]:
            forget_position(conn, user)
            return LocationOut(mode="GHOST", interval_s=config.HEARTBEAT_S)

        rows = conn.execute(
            """
            SELECT u.id, u.name, p.lat, p.lon, p.accuracy_m, p.ts,
                   f.lat AS f_lat, f.lon AS f_lon, f.acc_m AS f_acc, f.mode, f.radius_m, f.interval_s
            FROM pairs pr
            JOIN users u ON u.id = CASE WHEN pr.user_a = ? THEN pr.user_b ELSE pr.user_a END
            JOIN settings s ON s.user_id = u.id AND s.ghost = 0
            JOIN positions p ON p.user_id = u.id
            JOIN fences f ON f.user_id = u.id
            WHERE pr.user_a = ? OR pr.user_b = ?
            """,
            (user, user, user),
        ).fetchall()
        friends = [
            fence.State(r["id"], r["f_lat"], r["f_lon"], r["f_acc"], r["mode"], r["radius_m"], r["interval_s"])
            for r in rows
        ]
        me = fence.State(user, body.lat, body.lon, body.accuracy_m, fence.NEAR)
        d = fence.decide(me, friends)

        conn.execute(
            "INSERT OR REPLACE INTO positions (user_id, lat, lon, accuracy_m, ts) VALUES (?, ?, ?, ?, ?)",
            (user, body.lat, body.lon, body.accuracy_m, t),
        )
        conn.execute(
            "INSERT OR REPLACE INTO fences (user_id, lat, lon, radius_m, mode, ts, acc_m, interval_s) "
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            (user, body.lat, body.lon, d.radius, d.mode, t, body.accuracy_m,
             None if d.mode == fence.FENCE else d.interval_s),
        )

        # -- Alerts (§5.3), with the hysteresis state of every pair involved
        ids = [r["id"] for r in rows]
        armed = {}
        if ids:
            marks = ",".join("?" * len(ids))
            for r in conn.execute(
                f"SELECT user_id, other_id, armed FROM alert_state WHERE (user_id = ? AND other_id IN ({marks})) "
                f"OR (other_id = ? AND user_id IN ({marks}))",
                (user, *ids, user, *ids),
            ):
                armed[(r["user_id"], r["other_id"])] = bool(r["armed"])
        known = {r["id"]: (r["lat"], r["lon"], r["accuracy_m"], r["ts"]) for r in rows}
        alerts, refresh = fence.proximity(user, (body.lat, body.lon, body.accuracy_m), known, t, armed, push.available())
        conn.executemany(
            "INSERT OR REPLACE INTO alert_state (user_id, other_id, armed) VALUES (?, ?, ?)",
            [(a, b, int(v)) for (a, b), v in armed.items()],
        )

    names = {r["id"]: r["name"] for r in rows}
    my_name = None
    for a in alerts:
        if a.to != user:
            my_name = my_name or conn.execute("SELECT name FROM users WHERE id = ?", (user,)).fetchone()["name"]
            push.alert(a.to, my_name, a.distance_m)
    push.wake(sorted(set(d.wake) | set(refresh)))
    return LocationOut(
        mode=d.mode,
        fence=FenceOut(lat=body.lat, lon=body.lon, radius_m=round(d.radius, 1)) if d.radius else None,
        interval_s=d.interval_s,
        high_accuracy=d.high_accuracy or d.mode == fence.CLOSE,
        alerts=[AlertOut(friend_id=a.about, name=names[a.about], distance_m=round(a.distance_m)) for a in alerts
                if a.to == user],
    )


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
            # -- Ghost: the last position goes too (nobody sees it, and the fences of the others no longer count it)
            if body.ghost:
                forget_position(conn, user)
    return read_settings(conn, user)


def run() -> None:
    import uvicorn

    uvicorn.run(app, host=config.HOST, port=config.PORT, proxy_headers=False, server_header=False, log_level="warning")


if __name__ == "__main__":
    run()
