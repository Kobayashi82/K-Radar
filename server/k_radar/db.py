"""SQLite storage (WAL). One short-lived connection per request."""

import sqlite3
import time
from collections.abc import Iterator
from contextlib import contextmanager

from . import config

SCHEMA = [
    # -- version 1
    """
    CREATE TABLE users (
        id          INTEGER PRIMARY KEY,
        name        TEXT NOT NULL,
        created_at  INTEGER NOT NULL
    );
    CREATE TABLE devices (
        id          INTEGER PRIMARY KEY,
        user_id     INTEGER NOT NULL UNIQUE REFERENCES users(id) ON DELETE CASCADE,
        token_hash  TEXT NOT NULL UNIQUE,
        ntfy_topic  TEXT NOT NULL UNIQUE,
        created_at  INTEGER NOT NULL,
        last_seen   INTEGER
    );
    CREATE TABLE pairs (
        user_a      INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        user_b      INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        created_at  INTEGER NOT NULL,
        ble_key     BLOB NOT NULL,
        PRIMARY KEY (user_a, user_b),
        CHECK (user_a < user_b)
    );
    CREATE INDEX pairs_b ON pairs(user_b);
    CREATE TABLE invites (
        code        TEXT PRIMARY KEY,
        user_id     INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        expires_at  INTEGER NOT NULL
    );
    CREATE TABLE positions (
        user_id     INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
        lat         REAL NOT NULL,
        lon         REAL NOT NULL,
        accuracy_m  REAL NOT NULL,
        ts          INTEGER NOT NULL
    );
    CREATE TABLE fences (
        user_id     INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
        lat         REAL,
        lon         REAL,
        radius_m    REAL,
        mode        TEXT NOT NULL,
        ts          INTEGER NOT NULL
    );
    CREATE TABLE alert_state (
        user_id     INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        other_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        armed       INTEGER NOT NULL DEFAULT 1,
        PRIMARY KEY (user_id, other_id)
    );
    CREATE TABLE settings (
        user_id     INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
        ghost       INTEGER NOT NULL DEFAULT 0
    );
    """,
    # -- version 2: what the fence was computed with (accuracy of that report, and the interval outside FENCE)
    """
    ALTER TABLE fences ADD COLUMN acc_m REAL NOT NULL DEFAULT 0;
    ALTER TABLE fences ADD COLUMN interval_s INTEGER;
    """,
    # -- version 3: moving an account to another phone (one use, a few minutes; the old phone stops working)
    """
    CREATE TABLE transfers (
        code        TEXT PRIMARY KEY,
        user_id     INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        expires_at  INTEGER NOT NULL
    );
    """,
    # -- version 4 (phase 7): groups (who sees whom is computed: a direct pair or a group in common), Bluetooth keys
    # -- for any two people who see each other, 5-digit invites (to me or to a group) and alert rules at any distance
    """
    CREATE TABLE groups (
        id          INTEGER PRIMARY KEY,
        name        TEXT NOT NULL,
        owner_id    INTEGER REFERENCES users(id) ON DELETE SET NULL,
        owner_only  INTEGER NOT NULL DEFAULT 0,
        created_at  INTEGER NOT NULL
    );
    CREATE TABLE group_members (
        group_id    INTEGER NOT NULL REFERENCES groups(id) ON DELETE CASCADE,
        user_id     INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        joined_at   INTEGER NOT NULL,
        PRIMARY KEY (group_id, user_id)
    );
    CREATE INDEX group_members_user ON group_members(user_id);
    CREATE TABLE pair_keys (
        user_a      INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        user_b      INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        ble_key     BLOB NOT NULL,
        PRIMARY KEY (user_a, user_b),
        CHECK (user_a < user_b)
    );
    INSERT INTO pair_keys (user_a, user_b, ble_key) SELECT user_a, user_b, ble_key FROM pairs;
    ALTER TABLE pairs DROP COLUMN ble_key;
    DELETE FROM invites;
    ALTER TABLE invites ADD COLUMN group_id INTEGER REFERENCES groups(id) ON DELETE CASCADE;
    CREATE TABLE alert_rules (
        id          INTEGER PRIMARY KEY,
        user_id     INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        friend_id   INTEGER REFERENCES users(id) ON DELETE CASCADE,
        group_id    INTEGER REFERENCES groups(id) ON DELETE CASCADE,
        kind        TEXT NOT NULL,
        distance_m  REAL NOT NULL,
        created_at  INTEGER NOT NULL
    );
    CREATE INDEX alert_rules_user ON alert_rules(user_id);
    CREATE TABLE rule_state (
        rule_id     INTEGER NOT NULL REFERENCES alert_rules(id) ON DELETE CASCADE,
        about       INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        armed       INTEGER NOT NULL,
        PRIMARY KEY (rule_id, about)
    );
    INSERT INTO alert_rules (user_id, kind, distance_m, created_at) SELECT id, 'near', 300, created_at FROM users;
    DROP TABLE alert_state;
    """,
    # -- version 5: adding someone I already see to a group is a request they accept (they would be seen by strangers)
    """
    CREATE TABLE group_requests (
        group_id    INTEGER NOT NULL REFERENCES groups(id) ON DELETE CASCADE,
        user_id     INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        by_id       INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        created_at  INTEGER NOT NULL,
        PRIMARY KEY (group_id, user_id)
    );
    CREATE INDEX group_requests_user ON group_requests(user_id);
    """,
    # -- version 6 (phase 8): GPS trackers shown as people (a user without a phone, paired only with its owner)
    """
    CREATE TABLE trackers (
        user_id     INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
        owner_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        source      TEXT NOT NULL UNIQUE,
        icon        TEXT NOT NULL DEFAULT 'car',
        color       TEXT NOT NULL DEFAULT '#E53935',
        watch       INTEGER NOT NULL DEFAULT 1,
        created_at  INTEGER NOT NULL,
        last_fix    INTEGER,
        battery     INTEGER,
        speed_kmh   REAL,
        moving      INTEGER NOT NULL DEFAULT 0,
        gps_lat     REAL,
        gps_lon     REAL,
        gps_ts      INTEGER,
        gps_speed   REAL,
        state       TEXT
    );
    CREATE INDEX trackers_owner ON trackers(owner_id);
    """,
    # -- version 7: a tracker is always in its owner's vehicles group (only renamed: nobody joins, leaves or deletes it)
    """
    ALTER TABLE groups ADD COLUMN vehicles INTEGER NOT NULL DEFAULT 0;
    """,
    # -- version 8: the car's red, softer (like the people's colours); new trackers get it from config.CAR_COLOR
    """
    UPDATE trackers SET color = '#EF6F6C' WHERE color = '#E53935';
    """,
]


def connect(path: str | None = None) -> sqlite3.Connection:
    # -- FastAPI runs a sync dependency's setup, the endpoint and its teardown in whichever threadpool worker is free,
    # so one request's connection can be used from several threads (one at a time, never concurrently).
    conn = sqlite3.connect(path or config.DB_PATH, timeout=10, isolation_level=None, check_same_thread=False)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA foreign_keys = ON")
    conn.execute("PRAGMA busy_timeout = 10000")
    return conn


def migrate(path: str | None = None) -> None:
    conn = connect(path)
    try:
        conn.execute("PRAGMA journal_mode = WAL")
        version = conn.execute("PRAGMA user_version").fetchone()[0]
        for i, script in enumerate(SCHEMA[version:], start=version + 1):
            conn.executescript(f"BEGIN; {script}; PRAGMA user_version = {i}; COMMIT;")
    finally:
        conn.close()


def expire_group_requests(conn: sqlite3.Connection) -> None:
    """Drops the requests to join a group older than GROUP_REQUEST_TTL_S (called before reading them)."""
    conn.execute("DELETE FROM group_requests WHERE created_at <= ?", (int(time.time()) - config.GROUP_REQUEST_TTL_S,))


@contextmanager
def transaction(conn: sqlite3.Connection) -> Iterator[sqlite3.Connection]:
    conn.execute("BEGIN IMMEDIATE")
    try:
        yield conn
    except BaseException:
        conn.execute("ROLLBACK")
        raise
    conn.execute("COMMIT")
