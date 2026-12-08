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

# -- Proximity alerts (§5.3). ALERT_ENTER_M is also R, the radius the geofences protect (§5.2).
ALERT_ENTER_M: float = _env("ALERT_ENTER_M", 300.0)
ALERT_EXIT_M: float = _env("ALERT_EXIT_M", 1000.0)
# -- An alert needs a fresh position of the other one too: older than this, it is woken first (it may be driving)
ALERT_FRESH_S: int = _env("ALERT_FRESH_S", 30)
# -- …and precise ones (GPS): a rough one (wifi, cell towers) waits for the next, which comes in CLOSE (GPS)
ALERT_MAX_ACC_M: float = _env("ALERT_MAX_ACC_M", 100.0)

# -- Modes by distance to the nearest friend (§5.1)
NEAR_M: float = _env("NEAR_M", 1000.0)  # below: NEAR (no geofence)
CLOSE_M: float = _env("CLOSE_M", 300.0)  # below: CLOSE
NEAR_INTERVAL_S: int = _env("NEAR_INTERVAL_S", 60)
CLOSE_INTERVAL_S: int = _env("CLOSE_INTERVAL_S", 10)
HEARTBEAT_S: int = _env("HEARTBEAT_S", 1800)  # FENCE: a report every so often anyway (last_seen)
RETRY_HIGH_ACCURACY_S: int = _env("RETRY_HIGH_ACCURACY_S", 15)  # accuracy too poor for a fence: try again, precise

# -- Geofences (§5.2): latency margin M = V_MAX * T_LAT (how far a phone may go before Android reports the exit)
V_MAX_MS: float = _env("V_MAX_MS", 120 / 3.6)
T_LAT_S: float = _env("T_LAT_S", 120.0)
FENCE_MIN_M: float = _env("FENCE_MIN_M", 150.0)  # Android geofences are not reliable below this
FENCE_MAX_BASE_M: float = _env("FENCE_MAX_BASE_M", 5000.0)  # r_max = max(this, d_min / FENCE_MAX_DIV)
FENCE_MAX_DIV: float = _env("FENCE_MAX_DIV", 20.0)
GOOD_ACCURACY_M: float = _env("GOOD_ACCURACY_M", 50.0)  # worse than this and no fence fits: ask for HIGH_ACCURACY

# -- Pushes through ntfy (§2). Empty token: no pushes (each phone hears about things on its own report)
NTFY_URL: str = _env("NTFY_URL", "http://127.0.0.1:4025")
NTFY_TOKEN: str = _env("NTFY_TOKEN", "")  # the server's: writes kr-*
NTFY_APP_TOKEN: str = _env("NTFY_APP_TOKEN", "")  # the phones': reads kr-* (each one only knows its own topic)
NTFY_PUBLIC_URL: str = _env("NTFY_PUBLIC_URL", "https://radar.kobayashi82.net/push")

# -- Opening the radar (§5.4): beyond RADAR_FAR_M nobody is woken; below NEAR_M the friend goes CLOSE for
# -- RADAR_BOOST_S, renewed while the radar stays open; in between, one report.
RADAR_FAR_M: float = _env("RADAR_FAR_M", 50_000.0)
RADAR_BOOST_S: int = _env("RADAR_BOOST_S", 300)
RADAR_WAKE_EVERY_S: int = _env("RADAR_WAKE_EVERY_S", 60)  # at most one push per viewer and friend this often

# -- Positions sent by the app
MAX_ACCURACY_M: float = 50_000.0

# -- Names
NAME_MAX: int = 40
