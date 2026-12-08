"""All server settings in one place.

Every value can be overridden with an environment variable named KRADAR_<NAME> (the OpenRC service loads them
from /etc/k-radar/k-radar.conf). Distances in metres, times in seconds.
"""

import os


def _env(name: str, default):
    raw = os.environ.get(f"KRADAR_{name}")
    if raw is None:
        return default
    if isinstance(default, bool):
        return raw.strip().lower() in ("1", "yes", "true", "on")
    return type(default)(raw)


# -- Storage and network
DB_PATH: str = _env("DB_PATH", "k-radar.db")
HOST: str = _env("HOST", "127.0.0.1")
PORT: int = _env("PORT", 4020)

# -- Registration: a new user needs this secret or a valid invite code. Empty secret = only invites.
REGISTER_SECRET: str = _env("REGISTER_SECRET", "")

# -- Invites
INVITE_TTL_S: int = _env("INVITE_TTL_S", 600)
INVITE_LENGTH: int = _env("INVITE_LENGTH", 8)
INVITE_ALPHABET: str = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"  # no 0/O, 1/I

# -- Attempt limits (register and invite accept): failures per window, per IP and per token
RATE_MAX_FAILURES: int = _env("RATE_MAX_FAILURES", 10)
RATE_WINDOW_S: int = _env("RATE_WINDOW_S", 900)

# -- Proximity alerts (§5.3)
ALERT_ENTER_M: float = _env("ALERT_ENTER_M", 300.0)
ALERT_EXIT_M: float = _env("ALERT_EXIT_M", 1000.0)

# -- Names
NAME_MAX: int = 40
