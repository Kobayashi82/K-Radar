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

# -- Invites: 5 digits, said aloud (phase 7); one use, a few minutes. Transfers keep a long code (TRANSFER_*).
INVITE_TTL_S: int = _env("INVITE_TTL_S", 900)
INVITE_DIGITS: int = _env("INVITE_DIGITS", 5)
TRANSFER_TTL_S: int = _env("TRANSFER_TTL_S", 600)
TRANSFER_LENGTH: int = _env("TRANSFER_LENGTH", 8)
TRANSFER_ALPHABET: str = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"  # no 0/O, 1/I

# -- Groups
GROUP_NAME_MAX: int = 40
GROUPS_MAX: int = 20  # per user
# -- A request to join a group nobody answered goes away after this (it was forever before)
GROUP_REQUEST_TTL_S: int = _env("GROUP_REQUEST_TTL_S", 7 * 86400)

# -- Attempt limits (register and invite accept): failures per window, per IP and per token
RATE_MAX_FAILURES: int = _env("RATE_MAX_FAILURES", 10)
RATE_WINDOW_S: int = _env("RATE_WINDOW_S", 900)

# -- Proximity alerts (§5.3). ALERT_ENTER_M is also R, the radius the geofences protect (§5.2).
ALERT_ENTER_M: float = _env("ALERT_ENTER_M", 300.0)
ALERT_EXIT_M: float = _env("ALERT_EXIT_M", 1000.0)
# -- Rules at any distance X (phase 7): «near» re-arms beyond max(X·FACTOR, X + MIN) (300 m → 1000 m, as above);
# -- «far» re-arms within X / FACTOR. Beyond ALERT_ENTER_M positions may be older: max(FRESH_FAR_S, X / 10 m/s).
ALERT_REARM_FACTOR: float = _env("ALERT_REARM_FACTOR", 1.5)
ALERT_REARM_MIN_M: float = _env("ALERT_REARM_MIN_M", 700.0)
ALERT_FRESH_FAR_S: int = _env("ALERT_FRESH_FAR_S", 90)
ALERT_MIN_M: float = 100.0  # what a rule may ask for
ALERT_MAX_M: float = 1_000_000.0
ALERT_RULES_MAX: int = 50  # per user
# -- An alert needs a fresh position of the other one too: older than this, it is woken first (it may be driving)
ALERT_FRESH_S: int = _env("ALERT_FRESH_S", 30)
# -- …and precise ones (GPS): a rough one (wifi, cell towers) waits for the next, which comes in CLOSE (GPS)
ALERT_MAX_ACC_M: float = _env("ALERT_MAX_ACC_M", 100.0)

# -- Modes by distance to the nearest friend (§5.1)
NEAR_M: float = _env("NEAR_M", 500.0)  # below: NEAR (no geofence); beyond it, always a geofence
CLOSE_M: float = _env("CLOSE_M", 300.0)  # below: CLOSE
NEAR_INTERVAL_S: int = _env("NEAR_INTERVAL_S", 60)
CLOSE_INTERVAL_S: int = _env("CLOSE_INTERVAL_S", 10)
HEARTBEAT_S: int = _env("HEARTBEAT_S", 1800)  # FENCE: a report every so often anyway (last_seen)
RETRY_HIGH_ACCURACY_S: int = _env("RETRY_HIGH_ACCURACY_S", 15)  # fix rougher than the fence it gets: one GPS fix

# -- Geofences (§5.2). The simulator moves phones at up to V_MAX and delays exits by up to T_LAT (no longer a margin
# -- the fences keep: that kept every friend within ~6 km in NEAR all day, see K-Radar.md §5.2)
V_MAX_MS: float = _env("V_MAX_MS", 120 / 3.6)
T_LAT_S: float = _env("T_LAT_S", 120.0)
FENCE_MIN_M: float = _env("FENCE_MIN_M", 150.0)  # Android geofences are not reliable below this
FENCE_MAX_BASE_M: float = _env("FENCE_MAX_BASE_M", 5000.0)  # r_max = max(this, d_min / FENCE_MAX_DIV)
FENCE_MAX_DIV: float = _env("FENCE_MAX_DIV", 20.0)
GOOD_ACCURACY_M: float = _env("GOOD_ACCURACY_M", 50.0)  # worse than this and than the fence: ask for one GPS fix

# -- Pushes through ntfy (§2). Empty token: no pushes (each phone hears about things on its own report)
NTFY_URL: str = _env("NTFY_URL", "http://127.0.0.1:4025")
NTFY_TOKEN: str = _env("NTFY_TOKEN", "")  # the server's: writes kr-*
NTFY_APP_TOKEN: str = _env("NTFY_APP_TOKEN", "")  # the phones': reads kr-* (each one only knows its own topic)
NTFY_PUBLIC_URL: str = _env("NTFY_PUBLIC_URL", "https://radar.kobayashi82.net/push")

# -- Opening the radar (§5.4): beyond RADAR_FAR_M nobody is woken; below RADAR_BOOST_M the friend goes CLOSE for
# -- RADAR_BOOST_S, renewed while the radar stays open; in between, one report.
RADAR_FAR_M: float = _env("RADAR_FAR_M", 50_000.0)
RADAR_BOOST_M: float = _env("RADAR_BOOST_M", 1000.0)
RADAR_BOOST_S: int = _env("RADAR_BOOST_S", 300)
RADAR_WAKE_EVERY_S: int = _env("RADAR_WAKE_EVERY_S", 60)  # at most one push per viewer and friend this often

# -- Positions sent by the app
MAX_ACCURACY_M: float = 50_000.0

# -- Names
NAME_MAX: int = 40

# -- GPS trackers (K-Radar.md, «Fase 8»): a TK-Star GPS read from its maker's servers, shown to its owner as a person.
# -- Without user, password and owner (a user id) nothing is read.
TKSTAR_USER: str = _env("TKSTAR_USER", "")
TKSTAR_PASS: str = _env("TKSTAR_PASS", "")
TKSTAR_OWNER: int = _env("TKSTAR_OWNER", 0)
TKSTAR_URL: str = _env("TKSTAR_URL", "http://www.mytkstar.net/getapp.aspx")  # answers with the API's address
TKSTAR_POLL_S: int = _env("TKSTAR_POLL_S", 60)
TKSTAR_POLL_FAST_S: int = _env("TKSTAR_POLL_FAST_S", 20)  # while finding out whether the owner is in the car
CAR_NAME: str = _env("CAR_NAME", "Scénic")  # the first time; then the owner names it in the app
CAR_COLOR: str = "#EF6F6C"  # a soft red
VEHICLES_GROUP: str = "Vehículos"  # the group the owner's trackers are always in (they can rename it)
CAR_GPS_ACC_M: float = 15.0  # what a fix is shown with (the API gives no accuracy)
CAR_ROUGH_ACC_M: float = 1000.0  # cell towers
# -- The watch: the car moves (a GPS fix beyond CAR_MOVE_M from where it stood) and its owner is not in it
CAR_MOVE_M: float = _env("CAR_MOVE_M", 200.0)
CAR_STOP_S: int = _env("CAR_STOP_S", 900)  # no further than CAR_MOVE_M for this long: parked again
CAR_WITH_M: float = _env("CAR_WITH_M", 300.0)  # owner this close (plus accuracy and the fix's lag): with it
CAR_SPEED_FLOOR_MS: float = _env("CAR_SPEED_FLOOR_MS", 10.0)  # the fix's speed may be 0 while it is moving
CAR_STATIC_M: float = _env("CAR_STATIC_M", 1000.0)  # the car goes this far while the phone…
CAR_STATIC_STILL_M: float = _env("CAR_STATIC_STILL_M", 150.0)  # …stays within this: not in it
CAR_TOGETHER_M: float = _env("CAR_TOGETHER_M", 3000.0)  # this far with the owner always close: together
CAR_FRESH_S: int = _env("CAR_FRESH_S", 60)  # an owner position this old when the car starts moving still counts
CAR_GRACE_S: int = _env("CAR_GRACE_S", 240)  # no fresh position from the owner by then: alert anyway
CAR_WAKE_EVERY_S: int = _env("CAR_WAKE_EVERY_S", 45)
# -- Telegram: a command that sends the text it gets on stdin (on the VPS: doas -n /usr/local/sbin/projectai-telegram)
TELEGRAM_CMD: str = _env("TELEGRAM_CMD", "")
