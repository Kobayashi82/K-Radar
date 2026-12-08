"""SQLite storage (WAL). One short-lived connection per request."""

import sqlite3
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
]


def connect(path: str | None = None) -> sqlite3.Connection:
    conn = sqlite3.connect(path or config.DB_PATH, timeout=10, isolation_level=None)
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


@contextmanager
def transaction(conn: sqlite3.Connection) -> Iterator[sqlite3.Connection]:
    conn.execute("BEGIN IMMEDIATE")
    try:
        yield conn
    except BaseException:
        conn.execute("ROLLBACK")
        raise
    conn.execute("COMMIT")
