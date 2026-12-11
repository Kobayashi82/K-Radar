"""K-Radar API: registration, invites, groups, friends, positions, alerts, radar, settings.

Who sees whom (phase 7): A sees B if they are paired directly or share a group. It is computed, never stored as pairs.
"""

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
from fastapi.responses import RedirectResponse
from pydantic import BaseModel, Field, field_validator

from . import __version__, config, db, fence, geo, push, tracker
from .ratelimit import FailureLimiter


@asynccontextmanager
async def lifespan(_: FastAPI) -> AsyncIterator[None]:
    db.migrate()
    stop = tracker.start()
    yield
    if stop is not None:
        stop.set()


app = FastAPI(title="K-Radar", version=__version__, docs_url=None, redoc_url=None, openapi_url=None, lifespan=lifespan)
limiter = FailureLimiter()


# ── helpers ──────────────────────────────────────────────────────────


def now() -> int:
    return int(time.time())


def hash_token(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


def new_invite_code() -> str:
    return "".join(secrets.choice("0123456789") for _ in range(config.INVITE_DIGITS))


def new_transfer_code() -> str:
    return "".join(secrets.choice(config.TRANSFER_ALPHABET) for _ in range(config.TRANSFER_LENGTH))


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


def check_group_name(v: str) -> str:
    v = " ".join(v.split())
    if not v:
        raise ValueError("empty name")
    if len(v) > config.GROUP_NAME_MAX:
        raise ValueError("name too long")
    return v


def check_name(v: str) -> str:
    v = " ".join(v.split())
    if not v:
        raise ValueError("empty name")
    if len(v) > config.NAME_MAX:
        raise ValueError("name too long")
    return v


def create_pair(conn: sqlite3.Connection, a: int, b: int) -> bool:
    """Pairs a and b directly. False if they already were."""
    ua, ub = pair_key(a, b)
    cur = conn.execute("INSERT OR IGNORE INTO pairs (user_a, user_b, created_at) VALUES (?, ?, ?)", (ua, ub, now()))
    return cur.rowcount > 0


def visible(conn: sqlite3.Connection, user: int) -> dict[int, int]:
    """Everyone this user sees (direct pair or a group in common) → since when (unix s)."""
    rows = conn.execute(
        """
        SELECT CASE WHEN user_a = :me THEN user_b ELSE user_a END AS id, created_at AS since
        FROM pairs WHERE :me IN (user_a, user_b)
        UNION ALL
        SELECT m2.user_id, MAX(m1.joined_at, m2.joined_at)
        FROM group_members m1 JOIN group_members m2 ON m2.group_id = m1.group_id
        WHERE m1.user_id = :me AND m2.user_id <> :me
        """,
        {"me": user},
    )
    out: dict[int, int] = {}
    for r in rows:
        out[r[0]] = min(out.get(r[0], r[1]), r[1])
    return out


def direct_friends(conn: sqlite3.Connection, user: int) -> set[int]:
    rows = conn.execute(
        "SELECT CASE WHEN user_a = :me THEN user_b ELSE user_a END AS id FROM pairs WHERE :me IN (user_a, user_b)",
        {"me": user},
    )
    return {r["id"] for r in rows}


def shared_groups(conn: sqlite3.Connection, user: int) -> dict[int, set[int]]:
    """Per person this user shares groups with: those groups."""
    out: dict[int, set[int]] = {}
    for r in conn.execute(
        "SELECT m2.user_id, m1.group_id FROM group_members m1 JOIN group_members m2 ON m2.group_id = m1.group_id "
        "WHERE m1.user_id = ? AND m2.user_id <> ?",
        (user, user),
    ):
        out.setdefault(r["user_id"], set()).add(r["group_id"])
    return out


def marks(ids) -> str:
    return ",".join("?" * len(ids))


def lost_sight(conn: sqlite3.Connection, users: set[int], before: dict[int, dict[int, int]]) -> None:
    """After a pair or a group goes: rules about people who no longer see each other go too."""
    for u in users:
        gone = set(before.get(u, {})) - set(visible(conn, u))
        if gone:
            conn.execute(f"DELETE FROM alert_rules WHERE user_id = ? AND friend_id IN ({marks(gone)})", (u, *gone))


def take_invite(conn: sqlite3.Connection, code: str) -> sqlite3.Row | None:
    """Consumes a valid invite (one use). Returns its (user_id, group_id), or None."""
    conn.execute("DELETE FROM invites WHERE expires_at <= ?", (now(),))
    row = conn.execute("SELECT user_id, group_id FROM invites WHERE code = ?", (code,)).fetchone()
    if row is None:
        return None
    conn.execute("DELETE FROM invites WHERE code = ?", (code,))
    return row


def join(conn: sqlite3.Connection, user: int, inviter: int, group_id: int | None) -> None:
    """What an invite does: into the group (everyone there sees the newcomer), or paired with whoever invited."""
    if group_id is not None:
        conn.execute(
            "INSERT OR IGNORE INTO group_members (group_id, user_id, joined_at) VALUES (?, ?, ?)", (group_id, user, now())
        )
    else:
        create_pair(conn, user, inviter)


def group_name(conn: sqlite3.Connection, group_id: int | None) -> str | None:
    if group_id is None:
        return None
    row = conn.execute("SELECT name FROM groups WHERE id = ?", (group_id,)).fetchone()
    return row["name"] if row else None


def group_members(conn: sqlite3.Connection, group_id: int) -> list[int]:
    return [r["user_id"] for r in conn.execute("SELECT user_id FROM group_members WHERE group_id = ?", (group_id,))]


def add_default_rule(conn: sqlite3.Connection, user: int) -> None:
    """Every new user: «anyone, nearer than 300 m» (§5.3), which they can remove."""
    conn.execute(
        "INSERT INTO alert_rules (user_id, kind, distance_m, created_at) VALUES (?, ?, ?, ?)",
        (user, fence.NEAR_RULE, config.ALERT_ENTER_M, now()),
    )


def applies(rule: sqlite3.Row, about: int, groups_in_common: set[int]) -> bool:
    if rule["friend_id"] is not None:
        return rule["friend_id"] == about
    if rule["group_id"] is not None:
        return rule["group_id"] in groups_in_common
    return True


def rules_between(conn: sqlite3.Connection, user: int, friends: list[int]) -> list[fence.Rule]:
    """Every alert rule between this user and these friends, both ways, resolved to one person each."""
    if not friends:
        return []
    shared = shared_groups(conn, user)
    fs = set(friends)
    out = []
    for r in conn.execute(
        f"SELECT * FROM alert_rules WHERE user_id = ? OR (user_id IN ({marks(fs)}) AND "
        f"(friend_id IS NULL OR friend_id = ?))",
        (user, *fs, user),
    ):
        owner = r["user_id"]
        if owner == user:
            targets = [f for f in fs if applies(r, f, shared.get(f, set()))]
        else:
            targets = [user] if applies(r, user, shared.get(owner, set())) else []
        out += [fence.Rule(r["id"], owner, t, r["kind"], r["distance_m"]) for t in targets]
    return out


def ble_key(conn: sqlite3.Connection, a: int, b: int) -> bytes:
    """The Bluetooth key of two people who see each other: made the first time it is needed."""
    ua, ub = pair_key(a, b)
    conn.execute(
        "INSERT OR IGNORE INTO pair_keys (user_a, user_b, ble_key) VALUES (?, ?, ?)", (ua, ub, secrets.token_bytes(32))
    )
    return conn.execute("SELECT ble_key FROM pair_keys WHERE user_a = ? AND user_b = ?", (ua, ub)).fetchone()[0]


def take_transfer(conn: sqlite3.Connection, code: str) -> int | None:
    """Consumes a valid transfer code (one use). Returns the account it moves, or None."""
    conn.execute("DELETE FROM transfers WHERE expires_at <= ?", (now(),))
    row = conn.execute("SELECT user_id FROM transfers WHERE code = ?", (code,)).fetchone()
    if row is None:
        return None
    conn.execute("DELETE FROM transfers WHERE code = ?", (code,))
    return row["user_id"]


def new_code(conn: sqlite3.Connection, table: str, user: int, group_id: int | None = None) -> tuple[str, int]:
    """A fresh one-use code: 5 digits in `invites`, a long one in `transfers` (they never look alike)."""
    conn.execute(f"DELETE FROM {table} WHERE expires_at <= ?", (now(),))
    invite = table == "invites"
    expires = now() + (config.INVITE_TTL_S if invite else config.TRANSFER_TTL_S)
    while True:
        code = new_invite_code() if invite else new_transfer_code()
        if conn.execute(f"SELECT 1 FROM {table} WHERE code = ?", (code,)).fetchone():
            continue
        if invite:
            conn.execute(
                "INSERT INTO invites (code, user_id, expires_at, group_id) VALUES (?, ?, ?, ?)",
                (code, user, expires, group_id),
            )
        else:
            conn.execute("INSERT INTO transfers (code, user_id, expires_at) VALUES (?, ?, ?)", (code, user, expires))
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
    paired_with: int | None = None  # who invited
    group_id: int | None = None  # the group the invite was to
    group_name: str | None = None
    moved: bool = False  # an account moved from another phone (same user, same friends)


class InviteIn(BaseModel):
    group_id: int | None = None  # to one of my groups
    new_group: str | None = None  # make this group and invite to it

    @field_validator("new_group")
    @classmethod
    def _group(cls, v: str | None) -> str | None:
        return None if v is None else check_group_name(v)


class InviteOut(BaseModel):
    code: str
    expires_at: int
    group_id: int | None = None
    group_name: str | None = None


class AcceptOut(BaseModel):
    friend_id: int  # who invited
    name: str
    group_id: int | None = None
    group_name: str | None = None


class Watch(BaseModel):
    """A rule a friend has about me (shown, discreetly, on their card)."""

    kind: str
    distance_m: float


class TrackerInfo(BaseModel):
    """A GPS tracker shown as a person (only to its owner): how it looks and what it last said."""

    icon: str
    color: str
    watch: bool  # theft alert on
    moving: bool
    battery: int | None = None
    speed_kmh: float | None = None
    lat: float | None = None  # where it is (it is the owner's: the map in its sheet)
    lon: float | None = None


class TrackerIn(BaseModel):
    name: str | None = None
    icon: str | None = Field(default=None, pattern="^(" + "|".join(tracker.ICONS) + ")$")
    color: str | None = Field(default=None, pattern="^#[0-9A-Fa-f]{6}$")
    watch: bool | None = None

    @field_validator("name")
    @classmethod
    def _name(cls, v: str | None) -> str | None:
        return None if v is None else check_name(v)


class Friend(BaseModel):
    id: int
    name: str
    paired_at: int  # since when we see each other
    direct: bool = False  # paired directly (not only through a group)
    groups: list[int] = []  # groups in common
    watching: list[Watch] = []
    last_seen: int | None = None
    distance_m: float | None = None
    bearing_deg: float | None = None
    position_ts: int | None = None
    accuracy_m: float | None = None
    tracker: TrackerInfo | None = None  # not a person: a GPS (a car), only ever seen by its owner


class Member(BaseModel):
    id: int
    name: str


class GroupOut(BaseModel):
    id: int
    name: str
    owner_id: int | None
    owner_only: bool  # only the owner may invite
    vehicles: bool = False  # my trackers' group: only renamed (nobody joins, leaves or deletes it)
    members: list[Member]
    pending: list[Member] = []  # asked to join, not answered yet


class NewGroupIn(BaseModel):
    name: str

    @field_validator("name")
    @classmethod
    def _name(cls, v: str) -> str:
        return check_group_name(v)


class AddMembersIn(BaseModel):
    user_ids: list[int] = Field(min_length=1, max_length=100)


class GroupRequestOut(BaseModel):
    group_id: int
    group_name: str
    by_name: str
    members: int
    member_names: list[str] = []  # who is in it: seen before deciding


class GroupIn(BaseModel):
    name: str | None = None
    owner_only: bool | None = None

    @field_validator("name")
    @classmethod
    def _name(cls, v: str | None) -> str | None:
        return None if v is None else check_group_name(v)


class RuleIn(BaseModel):
    friend_id: int | None = None  # one friend, or
    group_id: int | None = None  # everyone in one of my groups; neither: everyone
    kind: str = Field(pattern="^(near|far)$")
    distance_m: float = Field(ge=config.ALERT_MIN_M, le=config.ALERT_MAX_M)


class RuleOut(BaseModel):
    id: int
    friend_id: int | None
    group_id: int | None
    kind: str
    distance_m: float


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
    kind: str = fence.NEAR_RULE
    threshold_m: float = config.ALERT_ENTER_M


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


@app.get("/", include_in_schema=False)
def root() -> RedirectResponse:
    """In a browser, radar.<domain> is the administrator's page (behind Authelia)."""
    return RedirectResponse("/admin", status_code=302)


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

        # -- inviter: who invited (pair with them, or join their group), 0 = the registration secret, None = refused
        inviter = None
        group_id = None
        if body.invite:
            invite = take_invite(conn, normalize_code(body.invite))
            if invite is not None:
                inviter, group_id = invite["user_id"], invite["group_id"]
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
        add_default_rule(conn, user_id)
        paired = None
        if inviter:
            join(conn, user_id, inviter, group_id)
            paired = inviter
        gname = group_name(conn, group_id)
    return RegisterOut(user_id=user_id, token=token, ntfy_topic=topic, paired_with=paired, group_id=group_id,
                       group_name=gname)


@app.post("/invites")
def create_invite(user: User, conn: Conn, body: InviteIn | None = None) -> InviteOut:
    """A 5-digit code (one use, INVITE_TTL_S): to pair with me, to one of my groups, or to a new group made now."""
    body = body or InviteIn()
    with db.transaction(conn):
        group_id = body.group_id
        if body.new_group is not None:
            group_id = make_group(conn, user, body.new_group)
        elif group_id is not None:
            g = my_group(conn, group_id, user)
            if g["vehicles"]:
                raise HTTPException(403, "the vehicles group is only for vehicles")
            if g["owner_only"] and g["owner_id"] != user:
                raise HTTPException(403, "only the owner invites to this group")
        code, expires = new_code(conn, "invites", user, group_id)
        gname = group_name(conn, group_id)
    return InviteOut(code=code, expires_at=expires, group_id=group_id, group_name=gname)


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
        row = conn.execute(
            "SELECT user_id, group_id FROM invites WHERE code = ? AND expires_at > ?", (code, now())
        ).fetchone()
        if row is None:
            limiter.fail(*keys)
            raise HTTPException(404, "invalid or expired code")
        inviter, group_id = row["user_id"], row["group_id"]
        if inviter == user:
            raise HTTPException(400, "that is your own code")
        take_invite(conn, code)
        join(conn, user, inviter, group_id)
        name = conn.execute("SELECT name FROM users WHERE id = ?", (inviter,)).fetchone()["name"]
        gname = group_name(conn, group_id)
        others = [u for u in group_members(conn, group_id) if u != user] if group_id is not None else [inviter]
    # -- New people to watch: they recompute their geofences (the alert rules now include the newcomer)
    push.wake(others)
    return AcceptOut(friend_id=inviter, name=name, group_id=group_id, group_name=gname)


@app.get("/friends")
def friends(user: User, conn: Conn) -> list[Friend]:
    me = conn.execute("SELECT lat, lon FROM positions WHERE user_id = ?", (user,)).fetchone()
    seen = visible(conn, user)
    if not seen:
        return []
    direct = direct_friends(conn, user)
    shared = shared_groups(conn, user)
    watching: dict[int, list[Watch]] = {}
    for r in rules_between(conn, user, list(seen)):
        if r.about == user:
            watching.setdefault(r.owner, []).append(Watch(kind=r.kind, distance_m=r.distance))
    rows = conn.execute(
        f"""
        SELECT u.id, u.name, COALESCE(d.last_seen, p.ts) AS last_seen, s.ghost, p.lat, p.lon, p.accuracy_m, p.ts,
               t.icon, t.color, t.watch, t.moving, t.battery, t.speed_kmh, t.user_id AS is_tracker
        FROM users u
        LEFT JOIN devices d ON d.user_id = u.id
        LEFT JOIN settings s ON s.user_id = u.id
        LEFT JOIN positions p ON p.user_id = u.id
        LEFT JOIN trackers t ON t.user_id = u.id
        WHERE u.id IN ({marks(seen)})
        ORDER BY u.name COLLATE NOCASE
        """,
        tuple(seen),
    ).fetchall()
    out = []
    for r in rows:
        f = Friend(
            id=r["id"], name=r["name"], paired_at=seen[r["id"]], direct=r["id"] in direct,
            groups=sorted(shared.get(r["id"], ())),
            watching=sorted(watching.get(r["id"], []), key=lambda w: (w.kind, w.distance_m)),
        )
        if r["is_tracker"] is not None:
            f.tracker = TrackerInfo(icon=r["icon"], color=r["color"], watch=bool(r["watch"]), moving=bool(r["moving"]),
                                    battery=r["battery"], speed_kmh=r["speed_kmh"], lat=r["lat"], lon=r["lon"])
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
    seen = visible(conn, user)
    if not seen:
        return []
    ids = [r["user_id"] for r in conn.execute(
        f"SELECT user_id FROM settings WHERE ghost = 0 AND user_id IN ({marks(seen)}) "
        "AND user_id NOT IN (SELECT user_id FROM trackers)", tuple(seen))]
    with db.transaction(conn):
        keys = {f: ble_key(conn, user, f) for f in ids}
    return [BleKey(friend_id=f, key=base64.b64encode(k).decode()) for f, k in sorted(keys.items())]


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
    boosted: list[int] = []  # friends asked to go CLOSE (within RADAR_BOOST_M)
    woken: list[int] = []  # friends asked for one report (RADAR_BOOST_M – RADAR_FAR_M)


# -- (viewer, friend) -> last push for the radar (unix s, boosted?): nobody can keep another phone busy. A friend who
# -- was only woken may be boosted before the wait is over, once their fresh position puts them within RADAR_BOOST_M.
_radar_pushed: dict[tuple[int, int], tuple[int, bool]] = {}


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
    seen = visible(conn, user)
    rows = conn.execute(
        f"""
        SELECT u.id, p.lat, p.lon
        FROM users u
        JOIN settings s ON s.user_id = u.id AND s.ghost = 0
        JOIN positions p ON p.user_id = u.id
        WHERE u.id IN ({marks(seen)}) AND u.id NOT IN (SELECT user_id FROM trackers)
        """,
        tuple(seen),
    ).fetchall()
    t = now()
    for r in rows:
        if wanted and r["id"] not in wanted:
            continue
        d = geo.distance_m(me["lat"], me["lon"], r["lat"], r["lon"])
        last, was_boosted = _radar_pushed.get((user, r["id"]), (0, False))
        if t - last < config.RADAR_WAKE_EVERY_S and (was_boosted or d >= config.RADAR_BOOST_M):
            continue
        if d < config.RADAR_BOOST_M:
            out.boosted.append(r["id"])
        elif d < config.RADAR_FAR_M:
            out.woken.append(r["id"])
        else:
            continue
        _radar_pushed[(user, r["id"])] = (t, d < config.RADAR_BOOST_M)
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
    seen = visible(conn, user)
    rows = conn.execute(
        f"""
        SELECT u.id, u.name, p.lat, p.lon, p.accuracy_m, p.ts
        FROM users u
        JOIN settings s ON s.user_id = u.id AND s.ghost = 0
        JOIN positions p ON p.user_id = u.id
        WHERE u.id IN ({marks(seen)})
        ORDER BY u.name COLLATE NOCASE
        """,
        tuple(seen),
    ).fetchall()
    return [RadarFriend(**dict(r)) for r in rows if not wanted or r["id"] in wanted]


@app.delete("/friends/{friend_id}", status_code=204)
def unpair(friend_id: int, user: User, conn: Conn) -> None:
    """Ends a direct pair. Through a group in common they still see each other (leave the group for that)."""
    a, b = pair_key(user, friend_id)
    if friend_id in tracker.ids(conn):
        raise HTTPException(403, "a tracker stays with its owner")
    with db.transaction(conn):
        before = {u: visible(conn, u) for u in (user, friend_id)}
        cur = conn.execute("DELETE FROM pairs WHERE user_a = ? AND user_b = ?", (a, b))
        if cur.rowcount == 0:
            raise HTTPException(404, "not paired")
        lost_sight(conn, {user, friend_id}, before)


# ── groups ───────────────────────────────────────────────────────────


def make_group(conn: sqlite3.Connection, user: int, name: str) -> int:
    n = conn.execute("SELECT COUNT(*) FROM group_members WHERE user_id = ?", (user,)).fetchone()[0]
    if n >= config.GROUPS_MAX:
        raise HTTPException(409, "too many groups")
    group_id = conn.execute(
        "INSERT INTO groups (name, owner_id, created_at) VALUES (?, ?, ?)", (name, user, now())
    ).lastrowid
    conn.execute("INSERT INTO group_members (group_id, user_id, joined_at) VALUES (?, ?, ?)", (group_id, user, now()))
    return group_id


@app.post("/groups")
def create_group(body: NewGroupIn, user: User, conn: Conn) -> GroupOut:
    """An empty group (just me): people come in by code or by request (POST /groups/{id}/requests)."""
    with db.transaction(conn):
        group_id = make_group(conn, user, body.name)
    return next(g for g in groups(user, conn) if g.id == group_id)


@app.post("/groups/{group_id}/requests", status_code=204)
def add_members(group_id: int, body: AddMembersIn, user: User, conn: Conn) -> None:
    """Asks people I already see to join: each accepts or refuses (they would be seen by everyone in the group)."""
    with db.transaction(conn):
        g = my_group(conn, group_id, user)
        if g["vehicles"]:
            raise HTTPException(403, "the vehicles group is only for vehicles")
        if g["owner_only"] and g["owner_id"] != user:
            raise HTTPException(403, "only the owner invites to this group")
        seen = visible(conn, user)
        members = set(group_members(conn, group_id))
        wanted = [u for u in dict.fromkeys(body.user_ids) if u not in members]
        if any(u not in seen for u in wanted):
            raise HTTPException(404, "not a friend")
        if set(wanted) & tracker.ids(conn):
            raise HTTPException(403, "a tracker cannot join groups")
        for u in wanted:
            conn.execute(
                "INSERT OR REPLACE INTO group_requests (group_id, user_id, by_id, created_at) VALUES (?, ?, ?, ?)",
                (group_id, u, user, now()),
            )
        by = conn.execute("SELECT name FROM users WHERE id = ?", (user,)).fetchone()["name"]
    push.group_request(wanted, g["name"], by)


@app.get("/group-requests")
def group_requests(user: User, conn: Conn) -> list[GroupRequestOut]:
    db.expire_group_requests(conn)
    rows = conn.execute(
        """
        SELECT r.group_id, g.name AS group_name, u.name AS by_name,
               (SELECT COUNT(*) FROM group_members m WHERE m.group_id = r.group_id) AS members
        FROM group_requests r JOIN groups g ON g.id = r.group_id JOIN users u ON u.id = r.by_id
        WHERE r.user_id = ? ORDER BY r.created_at
        """,
        (user,),
    ).fetchall()
    out = []
    for r in rows:
        names = [m["name"] for m in conn.execute(
            "SELECT u.name FROM group_members m JOIN users u ON u.id = m.user_id WHERE m.group_id = ? ORDER BY m.joined_at",
            (r["group_id"],))]
        out.append(GroupRequestOut(**dict(r), member_names=names))
    return out


@app.post("/group-requests/{group_id}/accept", status_code=204)
def accept_request(group_id: int, user: User, conn: Conn) -> None:
    with db.transaction(conn):
        db.expire_group_requests(conn)
        if conn.execute(
            "DELETE FROM group_requests WHERE group_id = ? AND user_id = ?", (group_id, user)
        ).rowcount == 0:
            raise HTTPException(404, "no such request")
        conn.execute(
            "INSERT OR IGNORE INTO group_members (group_id, user_id, joined_at) VALUES (?, ?, ?)", (group_id, user, now())
        )
        others = [u for u in group_members(conn, group_id) if u != user]
    push.wake(others)


@app.delete("/group-requests/{group_id}", status_code=204)
def refuse_request(group_id: int, user: User, conn: Conn) -> None:
    with db.transaction(conn):
        if conn.execute(
            "DELETE FROM group_requests WHERE group_id = ? AND user_id = ?", (group_id, user)
        ).rowcount == 0:
            raise HTTPException(404, "no such request")


def my_group(conn: sqlite3.Connection, group_id: int, user: int) -> sqlite3.Row:
    g = conn.execute(
        "SELECT g.* FROM groups g JOIN group_members m ON m.group_id = g.id WHERE g.id = ? AND m.user_id = ?",
        (group_id, user),
    ).fetchone()
    if g is None:
        raise HTTPException(404, "not in that group")
    return g


@app.get("/groups")
def groups(user: User, conn: Conn) -> list[GroupOut]:
    db.expire_group_requests(conn)
    out = []
    for g in conn.execute(
        "SELECT g.* FROM groups g JOIN group_members m ON m.group_id = g.id WHERE m.user_id = ? "
        "ORDER BY g.name COLLATE NOCASE",
        (user,),
    ).fetchall():
        members = [
            Member(id=r["id"], name=r["name"])
            for r in conn.execute(
                "SELECT u.id, u.name FROM group_members m JOIN users u ON u.id = m.user_id WHERE m.group_id = ? "
                "ORDER BY m.joined_at",
                (g["id"],),
            )
        ]
        pending = [
            Member(id=r["id"], name=r["name"])
            for r in conn.execute(
                "SELECT u.id, u.name FROM group_requests r JOIN users u ON u.id = r.user_id WHERE r.group_id = ? "
                "ORDER BY r.created_at",
                (g["id"],),
            )
        ]
        out.append(GroupOut(id=g["id"], name=g["name"], owner_id=g["owner_id"], owner_only=bool(g["owner_only"]),
                            vehicles=bool(g["vehicles"]),
                            members=members, pending=pending))
    return out


@app.put("/groups/{group_id}", status_code=204)
def edit_group(group_id: int, body: GroupIn, user: User, conn: Conn) -> None:
    with db.transaction(conn):
        if my_group(conn, group_id, user)["owner_id"] != user:
            raise HTTPException(403, "only the owner")
        if body.name is not None:
            conn.execute("UPDATE groups SET name = ? WHERE id = ?", (body.name, group_id))
        if body.owner_only is not None:
            conn.execute("UPDATE groups SET owner_only = ? WHERE id = ?", (int(body.owner_only), group_id))


@app.delete("/groups/{group_id}", status_code=204)
def delete_group(group_id: int, user: User, conn: Conn) -> None:
    with db.transaction(conn):
        g = my_group(conn, group_id, user)
        if g["owner_id"] != user:
            raise HTTPException(403, "only the owner")
        if g["vehicles"]:
            raise HTTPException(403, "the vehicles group stays")
        members = set(group_members(conn, group_id))
        before = {u: visible(conn, u) for u in members}
        conn.execute("DELETE FROM groups WHERE id = ?", (group_id,))
        lost_sight(conn, members, before)


@app.delete("/groups/{group_id}/members/{member_id}", status_code=204)
def remove_member(group_id: int, member_id: int, user: User, conn: Conn) -> None:
    """Leave (yourself) or, the owner, put someone out. An owner who leaves passes the group on to the oldest member."""
    with db.transaction(conn):
        g = my_group(conn, group_id, user)
        if g["vehicles"]:
            raise HTTPException(403, "the vehicles group stays as it is")
        if member_id != user and g["owner_id"] != user:
            raise HTTPException(403, "only the owner")
        members = set(group_members(conn, group_id))
        if member_id not in members:
            raise HTTPException(404, "not in that group")
        before = {u: visible(conn, u) for u in members}
        conn.execute("DELETE FROM group_members WHERE group_id = ? AND user_id = ?", (group_id, member_id))
        conn.execute("DELETE FROM group_requests WHERE group_id = ? AND by_id = ?", (group_id, member_id))
        conn.execute("DELETE FROM alert_rules WHERE user_id = ? AND group_id = ?", (member_id, group_id))
        if g["owner_id"] == member_id:
            heir = conn.execute(
                "SELECT user_id FROM group_members WHERE group_id = ? ORDER BY joined_at LIMIT 1", (group_id,)
            ).fetchone()
            if heir is None:
                conn.execute("DELETE FROM groups WHERE id = ?", (group_id,))
            else:
                conn.execute("UPDATE groups SET owner_id = ? WHERE id = ?", (heir["user_id"], group_id))
        lost_sight(conn, members, before)


# ── alert rules ──────────────────────────────────────────────────────


def rule_out(r: sqlite3.Row) -> RuleOut:
    return RuleOut(id=r["id"], friend_id=r["friend_id"], group_id=r["group_id"], kind=r["kind"],
                   distance_m=r["distance_m"])


@app.get("/alerts")
def list_rules(user: User, conn: Conn) -> list[RuleOut]:
    return [rule_out(r) for r in conn.execute(
        "SELECT * FROM alert_rules WHERE user_id = ? ORDER BY kind, distance_m", (user,))]


def wake_for_rules(conn: sqlite3.Connection, user: int) -> None:
    """The rules changed: everyone involved recomputes their geofence (the edges moved), this phone included."""
    push.wake([user, *visible(conn, user)])


@app.post("/alerts")
def add_rule(body: RuleIn, user: User, conn: Conn) -> RuleOut:
    if body.friend_id is not None and body.group_id is not None:
        raise HTTPException(422, "a friend or a group, not both")
    with db.transaction(conn):
        if body.friend_id is not None and body.friend_id not in visible(conn, user):
            raise HTTPException(404, "not a friend")
        if body.friend_id is not None and body.friend_id in tracker.ids(conn):
            raise HTTPException(422, "a tracker has its own alert")
        if body.group_id is not None:
            my_group(conn, body.group_id, user)
        n = conn.execute("SELECT COUNT(*) FROM alert_rules WHERE user_id = ?", (user,)).fetchone()[0]
        if n >= config.ALERT_RULES_MAX:
            raise HTTPException(409, "too many alerts")
        rid = conn.execute(
            "INSERT INTO alert_rules (user_id, friend_id, group_id, kind, distance_m, created_at) "
            "VALUES (?, ?, ?, ?, ?, ?)",
            (user, body.friend_id, body.group_id, body.kind, body.distance_m, now()),
        ).lastrowid
        r = conn.execute("SELECT * FROM alert_rules WHERE id = ?", (rid,)).fetchone()
    wake_for_rules(conn, user)
    return rule_out(r)


@app.delete("/alerts/{rule_id}", status_code=204)
def delete_rule(rule_id: int, user: User, conn: Conn) -> None:
    with db.transaction(conn):
        if conn.execute("DELETE FROM alert_rules WHERE id = ? AND user_id = ?", (rule_id, user)).rowcount == 0:
            raise HTTPException(404, "no such alert")
    wake_for_rules(conn, user)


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

        seen = visible(conn, user)
        rows = conn.execute(
            f"""
            SELECT u.id, u.name, p.lat, p.lon, p.accuracy_m, p.ts,
                   f.lat AS f_lat, f.lon AS f_lon, f.acc_m AS f_acc, f.mode, f.radius_m, f.interval_s
            FROM users u
            JOIN settings s ON s.user_id = u.id AND s.ghost = 0
            JOIN positions p ON p.user_id = u.id
            JOIN fences f ON f.user_id = u.id
            WHERE u.id IN ({marks(seen)})
            """,
            tuple(seen),
        ).fetchall()
        friends = [
            fence.State(r["id"], r["f_lat"], r["f_lon"], r["f_acc"], r["mode"], r["radius_m"], r["interval_s"])
            for r in rows
        ]
        rules = rules_between(conn, user, [r["id"] for r in rows])
        me = fence.State(user, body.lat, body.lon, body.accuracy_m, fence.NEAR)
        d = fence.decide(me, friends, edges=fence.edges_of(user, rules))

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

        # -- Alerts (§5.3, phase 7), with the hysteresis state of every rule involved
        armed: dict[tuple[int, int, int], bool] = {}
        owners = {r.id: r.owner for r in rules}
        if owners:
            for r in conn.execute(
                f"SELECT rule_id, about, armed FROM rule_state WHERE rule_id IN ({marks(owners)})", tuple(owners)
            ):
                armed[(r["rule_id"], owners[r["rule_id"]], r["about"])] = bool(r["armed"])
        known = {r["id"]: (r["lat"], r["lon"], r["accuracy_m"], r["ts"]) for r in rows}
        prox = fence.proximity(user, (body.lat, body.lon, body.accuracy_m), known, t, rules, armed, push.available())
        alerts, refresh = prox.alerts, prox.refresh
        conn.executemany(
            "INSERT OR REPLACE INTO rule_state (rule_id, about, armed) VALUES (?, ?, ?)",
            [(rid, about, int(v)) for (rid, _, about), v in armed.items()],
        )

    names = {r["id"]: r["name"] for r in rows}
    my_name = None
    for a in alerts:
        if a.to != user:
            my_name = my_name or conn.execute("SELECT name FROM users WHERE id = ?", (user,)).fetchone()["name"]
            push.alert(a.to, my_name, a.distance_m, a.kind, a.threshold_m)
    push.wake(sorted(set(d.wake) | set(refresh)))
    return LocationOut(
        mode=d.mode,
        fence=FenceOut(lat=body.lat, lon=body.lon, radius_m=round(d.radius, 1)) if d.radius else None,
        interval_s=d.interval_s,
        high_accuracy=d.high_accuracy or prox.precise,  # CLOSE too: wifi is enough unless a radar is open
        alerts=[AlertOut(friend_id=a.about, name=names[a.about], distance_m=round(a.distance_m), kind=a.kind,
                         threshold_m=a.threshold_m) for a in alerts if a.to == user],
    )


@app.put("/trackers/{tracker_id}", status_code=204)
def edit_tracker(tracker_id: int, body: TrackerIn, user: User, conn: Conn) -> None:
    """Name, icon, colour and theft alert of one of my trackers."""
    with db.transaction(conn):
        row = conn.execute("SELECT owner_id FROM trackers WHERE user_id = ?", (tracker_id,)).fetchone()
        if row is None or row["owner_id"] != user:
            raise HTTPException(404, "not your tracker")
        if body.name is not None:
            conn.execute("UPDATE users SET name = ? WHERE id = ?", (body.name, tracker_id))
        for col in ("icon", "color", "watch"):
            v = getattr(body, col)
            if v is not None:
                conn.execute(f"UPDATE trackers SET {col} = ? WHERE user_id = ?", (int(v) if col == "watch" else v,
                                                                                tracker_id))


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


# -- The administrator's page (/admin, behind Authelia): it uses the helpers above
from . import admin  # noqa: E402

app.include_router(admin.router)


def run() -> None:
    import uvicorn

    uvicorn.run(app, host=config.HOST, port=config.PORT, proxy_headers=False, server_header=False, log_level="warning")


if __name__ == "__main__":
    run()
