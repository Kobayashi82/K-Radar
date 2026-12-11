"""The administrator's page (K-Radar.md, «Administración»): https://radar.<domain>/admin, behind Authelia.

Caddy sends /admin* through Authelia, which adds Remote-User; everywhere else Caddy removes that header, and K-Radar
only listens on loopback. So a request here with Remote-User is the administrator. From the page: every user (who
they see, groups, last seen), revoke (delete) or rename them; every group, put anyone out or delete it; the pending
invite codes, cancel them.
"""

import sqlite3
import time
from pathlib import Path
from typing import Annotated

from fastapi import APIRouter, Depends, Header, HTTPException
from fastapi.responses import HTMLResponse
from pydantic import BaseModel, field_validator

from . import db, push

router = APIRouter(prefix="/admin")
PAGE = Path(__file__).with_name("admin.html")


def admin(remote_user: Annotated[str | None, Header()] = None) -> str:
    if not remote_user:
        raise HTTPException(403, "only through the admin page")
    return remote_user


Admin = Annotated[str, Depends(admin)]


def get_conn():
    conn = db.connect()
    try:
        yield conn
    finally:
        conn.close()


Conn = Annotated[sqlite3.Connection, Depends(get_conn)]


def now() -> int:
    return int(time.time())


# ── the page ─────────────────────────────────────────────────────────


@router.get("", response_class=HTMLResponse)
@router.get("/", response_class=HTMLResponse)
def page(_: Admin) -> HTMLResponse:
    return HTMLResponse(PAGE.read_text(encoding="utf-8"), headers={"Cache-Control": "no-store"})


# ── state ────────────────────────────────────────────────────────────


class AdminUser(BaseModel):
    id: int
    name: str
    created_at: int
    last_seen: int | None
    position_ts: int | None
    ghost: bool
    tracker: bool  # a GPS (the car), not a person
    has_phone: bool
    paired_with: list[int]
    groups: list[int]


class AdminGroup(BaseModel):
    id: int
    name: str
    owner_id: int | None
    vehicles: bool
    members: list[int]
    pending: list[int]


class AdminInvite(BaseModel):
    code: str
    user_id: int
    group_id: int | None
    expires_at: int


class AdminState(BaseModel):
    users: list[AdminUser]
    groups: list[AdminGroup]
    invites: list[AdminInvite]
    now: int


@router.get("/api/state")
def state(_: Admin, conn: Conn) -> AdminState:
    db.expire_group_requests(conn)
    pairs: dict[int, list[int]] = {}
    for r in conn.execute("SELECT user_a, user_b FROM pairs"):
        pairs.setdefault(r[0], []).append(r[1])
        pairs.setdefault(r[1], []).append(r[0])
    member_of: dict[int, list[int]] = {}
    members: dict[int, list[int]] = {}
    for r in conn.execute("SELECT group_id, user_id FROM group_members ORDER BY joined_at"):
        member_of.setdefault(r[1], []).append(r[0])
        members.setdefault(r[0], []).append(r[1])
    pending: dict[int, list[int]] = {}
    for r in conn.execute("SELECT group_id, user_id FROM group_requests ORDER BY created_at"):
        pending.setdefault(r[0], []).append(r[1])
    trackers = {r[0] for r in conn.execute("SELECT user_id FROM trackers")}
    users = [
        AdminUser(
            id=r["id"], name=r["name"], created_at=r["created_at"], last_seen=r["last_seen"], position_ts=r["ts"],
            ghost=bool(r["ghost"]), tracker=r["id"] in trackers, has_phone=r["has_phone"] is not None,
            paired_with=sorted(pairs.get(r["id"], [])), groups=member_of.get(r["id"], []),
        )
        for r in conn.execute(
            "SELECT u.id, u.name, u.created_at, d.last_seen, d.user_id AS has_phone, s.ghost, p.ts FROM users u "
            "LEFT JOIN devices d ON d.user_id = u.id LEFT JOIN settings s ON s.user_id = u.id "
            "LEFT JOIN positions p ON p.user_id = u.id ORDER BY u.name COLLATE NOCASE"
        )
    ]
    groups = [
        AdminGroup(id=r["id"], name=r["name"], owner_id=r["owner_id"], vehicles=bool(r["vehicles"]),
                   members=members.get(r["id"], []), pending=pending.get(r["id"], []))
        for r in conn.execute("SELECT * FROM groups ORDER BY name COLLATE NOCASE")
    ]
    conn.execute("DELETE FROM invites WHERE expires_at <= ?", (now(),))
    invites = [AdminInvite(**dict(r)) for r in conn.execute(
        "SELECT code, user_id, group_id, expires_at FROM invites ORDER BY expires_at")]
    return AdminState(users=users, groups=groups, invites=invites, now=now())


# ── actions ──────────────────────────────────────────────────────────


def pass_on_or_delete(conn: sqlite3.Connection, group_id: int) -> None:
    """A group whose owner is gone: to its oldest member, or deleted if nobody is left."""
    heir = conn.execute(
        "SELECT user_id FROM group_members WHERE group_id = ? ORDER BY joined_at LIMIT 1", (group_id,)
    ).fetchone()
    if heir is None:
        conn.execute("DELETE FROM groups WHERE id = ?", (group_id,))
    else:
        conn.execute("UPDATE groups SET owner_id = ? WHERE id = ?", (heir["user_id"], group_id))


def everyone_around(conn: sqlite3.Connection, user_id: int) -> set[int]:
    from .main import visible  # (main includes this router at its end)

    return set(visible(conn, user_id))


@router.delete("/api/users/{user_id}", status_code=204)
def revoke(user_id: int, _: Admin, conn: Conn) -> None:
    """Deletes the account: gone from every radar, pair, group and alert; its phone's token stops working."""
    from .main import lost_sight, visible

    with db.transaction(conn):
        if conn.execute("SELECT 1 FROM users WHERE id = ?", (user_id,)).fetchone() is None:
            raise HTTPException(404, "no such user")
        # -- A GPS comes back on the next reading anyway (with its defaults): it is set up in k-radar.conf
        if conn.execute("SELECT 1 FROM trackers WHERE user_id = ?", (user_id,)).fetchone() is not None:
            raise HTTPException(403, "a GPS is removed from the server's settings, not here")
        around = everyone_around(conn, user_id)
        before = {u: visible(conn, u) for u in around}
        owned = [r["id"] for r in conn.execute("SELECT id FROM groups WHERE owner_id = ?", (user_id,))]
        # -- Their trackers go with them (a car nobody can see)
        cars = [r["user_id"] for r in conn.execute("SELECT user_id FROM trackers WHERE owner_id = ?", (user_id,))]
        for uid in [user_id, *cars]:
            conn.execute("DELETE FROM users WHERE id = ?", (uid,))
        for gid in owned:
            if conn.execute("SELECT vehicles FROM groups WHERE id = ?", (gid,)).fetchone() is not None:
                pass_on_or_delete(conn, gid)
        lost_sight(conn, around, before)
    # -- Those who saw them recompute their geofences (one person fewer)
    push.wake(sorted(around))


class RenameIn(BaseModel):
    name: str

    @field_validator("name")
    @classmethod
    def _name(cls, v: str) -> str:
        from .main import check_name

        return check_name(v)


@router.put("/api/users/{user_id}", status_code=204)
def rename(user_id: int, body: RenameIn, _: Admin, conn: Conn) -> None:
    with db.transaction(conn):
        if conn.execute("UPDATE users SET name = ? WHERE id = ?", (body.name, user_id)).rowcount == 0:
            raise HTTPException(404, "no such user")


def group_row(conn: sqlite3.Connection, group_id: int) -> sqlite3.Row:
    g = conn.execute("SELECT * FROM groups WHERE id = ?", (group_id,)).fetchone()
    if g is None:
        raise HTTPException(404, "no such group")
    if g["vehicles"]:
        raise HTTPException(403, "a vehicles group stays as it is")
    return g


@router.delete("/api/groups/{group_id}/members/{user_id}", status_code=204)
def put_out(group_id: int, user_id: int, _: Admin, conn: Conn) -> None:
    from .main import group_members, lost_sight, visible

    with db.transaction(conn):
        g = group_row(conn, group_id)
        members = set(group_members(conn, group_id))
        if user_id not in members:
            raise HTTPException(404, "not in that group")
        before = {u: visible(conn, u) for u in members}
        conn.execute("DELETE FROM group_members WHERE group_id = ? AND user_id = ?", (group_id, user_id))
        conn.execute("DELETE FROM group_requests WHERE group_id = ? AND by_id = ?", (group_id, user_id))
        conn.execute("DELETE FROM alert_rules WHERE user_id = ? AND group_id = ?", (user_id, group_id))
        if g["owner_id"] == user_id:
            pass_on_or_delete(conn, group_id)
        lost_sight(conn, members, before)
    push.wake(sorted(members))


@router.delete("/api/groups/{group_id}", status_code=204)
def delete_group(group_id: int, _: Admin, conn: Conn) -> None:
    from .main import group_members, lost_sight, visible

    with db.transaction(conn):
        group_row(conn, group_id)
        members = set(group_members(conn, group_id))
        before = {u: visible(conn, u) for u in members}
        conn.execute("DELETE FROM groups WHERE id = ?", (group_id,))
        lost_sight(conn, members, before)
    push.wake(sorted(members))


@router.delete("/api/invites/{code}", status_code=204)
def cancel_invite(code: str, _: Admin, conn: Conn) -> None:
    with db.transaction(conn):
        if conn.execute("DELETE FROM invites WHERE code = ?", (code,)).rowcount == 0:
            raise HTTPException(404, "no such code")
