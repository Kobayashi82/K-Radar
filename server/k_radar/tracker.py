"""GPS trackers shown as people (K-Radar.md, «Fase 8»): a car's TK-Star GPS, read from its maker's servers.

The tracker is a user without a phone, paired only with its owner: it shows up in their list and radar like anyone
else, but it has no device, no geofence and no alert rules. Its row in `trackers` holds how it looks (icon, colour),
whether it is watched, and the state of the watch.

The watch (theft alert): when the car moves (a GPS fix more than CAR_MOVE_M from where it stood) and the owner is not
in it, the owner is told by the app and by Telegram. «Not in it» is worked out from the owner's phone, woken for a
fresh position: the car's position always arrives a minute or two late, so the owner may be up to
CAR_WITH_M + speed × lag behind it and still be driving it. Beyond that: alert. And if the car goes on for CAR_STATIC_M
while the phone stays put: alert too (that catches a thief who leaves from where the owner is). Once the car has gone
CAR_TOGETHER_M with the owner always close enough, they are together and the watch rests until the car parks again.

The maker's API (worked out from its Android app; the web login has a captcha, the app's does not): SOAP 1.1 in
http://tempuri.org/, `Login` by device and `GetTracking` with the session key it returns.
"""

import json
import logging
import re
import shlex
import sqlite3
import subprocess
import threading
import time
import urllib.request
from dataclasses import asdict, dataclass, field
from datetime import datetime, timezone
from xml.sax.saxutils import escape

from . import config, db, geo, push

log = logging.getLogger("k_radar.tracker")

ICONS = ("car", "van", "moto")


# ── the maker's API ──────────────────────────────────────────────────


@dataclass
class Fix:
    lat: float
    lon: float
    ts: int  # unix s (the tracker's own time of the fix)
    speed_kmh: float = 0.0
    gps: bool = True  # False: a rough one from cell towers
    battery: int | None = None


class TkStar:
    """A logged-in session with the TK-Star servers (it logs in again when the key stops working)."""

    APP_KEY = "7DU2DJFDR8321"  # the app's own key, for Login

    def __init__(self, user: str, password: str):
        self.user, self.password = user, password
        self.endpoint: str | None = None
        self.key: str | None = None
        self.device_id: str | None = None
        self.device_name: str | None = None

    @staticmethod
    def _http(url: str, data: bytes | None = None, headers: dict | None = None) -> str:
        req = urllib.request.Request(url, data=data, headers=headers or {})
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.read().decode("utf-8", "replace")

    def _soap(self, method: str, params: dict) -> dict:
        body = "".join(f"<{k}>{escape(str(v))}</{k}>" for k, v in params.items())
        env = (
            '<?xml version="1.0" encoding="utf-8"?><soap:Envelope '
            'xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"><soap:Body>'
            f'<{method} xmlns="http://tempuri.org/">{body}</{method}></soap:Body></soap:Envelope>'
        )
        xml = self._http(self.endpoint, env.encode(), {
            "Content-Type": "text/xml; charset=utf-8", "SOAPAction": f'"http://tempuri.org/{method}"'})
        m = re.search(rf"<{method}Result>(.*?)</{method}Result>", xml, re.S)
        if not m:
            raise RuntimeError(f"{method}: unexpected answer")
        txt = m.group(1).replace("&quot;", '"').replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
        return json.loads(txt)

    def login(self) -> None:
        self.endpoint = self._http(config.TKSTAR_URL).strip().splitlines()[0].strip()
        # -- LoginType 1: by device (IMEI or its number) and its password; GMT 0:00 so times come in UTC
        res = self._soap("Login", {"Name": self.user, "Pass": self.password, "LoginType": "1", "GMT": "0:00",
                                   "LoginAPP": "TKSTAR2", "Key": self.APP_KEY})
        if str(res.get("state")) != "0" or "deviceInfo" not in res:
            raise RuntimeError(f"login refused (state {res.get('state')})")
        info = res["deviceInfo"]
        self.key, self.device_id, self.device_name = info["key2018"], str(info["deviceID"]), info.get("deviceName")

    def last_fix(self) -> Fix | None:
        if self.key is None:
            self.login()
        try:
            r = self._get_tracking()
        except Exception:  # noqa: BLE001 - an expired key looks like anything: log in again once
            self.login()
            r = self._get_tracking()
        if str(r.get("state")) != "0":
            self.login()
            r = self._get_tracking()
            if str(r.get("state")) != "0":
                return None
        ts = datetime.strptime(r["positionTime"], "%Y-%m-%d %H:%M:%S").replace(tzinfo=timezone.utc).timestamp()
        battery = r.get("battery")
        return Fix(lat=float(r["olat"] or r["lat"]), lon=float(r["olng"] or r["lng"]), ts=int(ts),
                   speed_kmh=float(r.get("speed") or 0), gps=str(r.get("isGPS")) == "1",
                   battery=int(battery) if str(battery or "").isdigit() else None)

    def _get_tracking(self) -> dict:
        return self._soap("GetTracking", {"DeviceID": self.device_id, "Model": 0, "TimeZones": "0:00",
                                          "MapType": "Google", "Language": "es", "Key": self.key})


# ── the watch (pure: tested on its own) ──────────────────────────────


@dataclass
class Owner:
    lat: float
    lon: float
    accuracy_m: float
    ts: int


@dataclass
class Check:
    """The car started moving: is the owner in it?"""

    since: int
    last_wake: int = 0
    owner0: list | None = None  # [lat, lon, ts]: the owner's first fresh position
    travel_m: float = 0.0  # how far the car has gone since the check started
    travel_after_owner0_m: float = 0.0  # …counting only fixes taken after owner0
    last_fix_ts: int = 0


@dataclass
class Watch:
    anchor: list | None = None  # [lat, lon, ts]: where the car stands (or its last GPS fix while it moves)
    moving: bool = False
    check: Check | None = None

    @staticmethod
    def load(text: str | None) -> "Watch":
        if not text:
            return Watch()
        d = json.loads(text)
        c = d.get("check")
        return Watch(anchor=d.get("anchor"), moving=d.get("moving", False), check=Check(**c) if c else None)

    def dump(self) -> str:
        return json.dumps(asdict(self))


@dataclass
class Step:
    wake: bool = False  # ask the owner's phone for a fresh position
    alert: str | None = None  # why: far (away from the car), static (the phone stays while the car goes), unknown
    distance_m: float | None = None  # owner to car, if known
    together: bool = False  # the owner is in the car: the watch rests until it parks
    events: list[str] = field(default_factory=list)  # for the log


def step(w: Watch, fix: Fix | None, car: Fix | None, owner: Owner | None, t: int, watching: bool) -> Step:
    """One look at the car: `fix` is a new GPS fix (or None), `car` the latest GPS fix, `owner` the owner's last
    position. Changes `w` in place."""
    out = Step()
    if fix is not None and fix.gps:
        if w.anchor is None:
            w.anchor = [fix.lat, fix.lon, fix.ts]
        else:
            moved = geo.distance_m(w.anchor[0], w.anchor[1], fix.lat, fix.lon)
            if moved > config.CAR_MOVE_M:
                w.anchor = [fix.lat, fix.lon, fix.ts]
                if not w.moving:
                    w.moving = True
                    out.events.append(f"moving ({moved:.0f} m)")
                    if watching:
                        w.check = Check(since=t)
                elif w.check is not None:
                    w.check.travel_m += moved
                    if w.check.owner0 is not None and fix.ts > w.check.owner0[2]:
                        w.check.travel_after_owner0_m += moved
                if w.check is not None:
                    w.check.last_fix_ts = fix.ts
    if w.moving and w.anchor is not None and t - w.anchor[2] >= config.CAR_STOP_S:
        w.moving, w.check = False, None
        out.events.append("parked")
    if not watching:
        w.check = None
    c = w.check
    if c is None or car is None:
        return out

    fresh = owner is not None and owner.ts >= c.since - config.CAR_FRESH_S
    if not fresh:
        if t - c.since >= config.CAR_GRACE_S:
            out.alert = "unknown"
            if owner is not None:
                out.distance_m = geo.distance_m(owner.lat, owner.lon, car.lat, car.lon)
            w.check = None
        elif t - c.last_wake >= config.CAR_WAKE_EVERY_S:
            out.wake, c.last_wake = True, t
        return out

    d = geo.distance_m(owner.lat, owner.lon, car.lat, car.lon)
    # -- The car's fix is late: while it moves, the owner may be that far along the road
    speed = max(car.speed_kmh / 3.6, config.CAR_SPEED_FLOOR_MS)
    tolerance = config.CAR_WITH_M + owner.accuracy_m + 1.5 * speed * abs(owner.ts - car.ts)
    if d > tolerance:
        out.alert, out.distance_m, w.check = "far", d, None
        return out
    if c.owner0 is None:
        c.owner0 = [owner.lat, owner.lon, owner.ts]
    elif (c.travel_after_owner0_m >= config.CAR_STATIC_M and owner.ts >= c.last_fix_ts
          and geo.distance_m(c.owner0[0], c.owner0[1], owner.lat, owner.lon) < config.CAR_STATIC_STILL_M):
        out.alert, out.distance_m, w.check = "static", d, None
        return out
    if c.travel_m >= config.CAR_TOGETHER_M:
        out.together, w.check = True, None
        out.events.append("together")
        return out
    # -- Not settled yet: a fresh position from the owner after each new fix of the car
    if owner.ts < c.last_fix_ts and t - c.last_wake >= config.CAR_WAKE_EVERY_S:
        out.wake, c.last_wake = True, t
    return out


# ── storage ──────────────────────────────────────────────────────────


def ensure(conn: sqlite3.Connection, source: str, owner_id: int, name: str) -> int:
    """The tracker's user (made the first time, paired with its owner): its user id."""
    row = conn.execute("SELECT user_id FROM trackers WHERE source = ?", (source,)).fetchone()
    if row is not None:
        return row["user_id"]
    t = int(time.time())
    with db.transaction(conn):
        uid = conn.execute("INSERT INTO users (name, created_at) VALUES (?, ?)", (name, t)).lastrowid
        conn.execute("INSERT INTO settings (user_id) VALUES (?)", (uid,))
        a, b = (uid, owner_id) if uid < owner_id else (owner_id, uid)
        conn.execute("INSERT OR IGNORE INTO pairs (user_a, user_b, created_at) VALUES (?, ?, ?)", (a, b, t))
        conn.execute("INSERT INTO trackers (user_id, owner_id, source, color, created_at) VALUES (?, ?, ?, ?, ?)",
                     (uid, owner_id, source, config.CAR_COLOR, t))
    return uid


def vehicles_group(conn: sqlite3.Connection, owner_id: int) -> int:
    """The owner's vehicles group (made the first time, «Vehículos»): every tracker of theirs is in it."""
    row = conn.execute("SELECT id FROM groups WHERE owner_id = ? AND vehicles = 1", (owner_id,)).fetchone()
    if row is not None:
        return row["id"]
    t = int(time.time())
    gid = conn.execute("INSERT INTO groups (name, owner_id, owner_only, vehicles, created_at) VALUES (?, ?, 1, 1, ?)",
                       (config.VEHICLES_GROUP, owner_id, t)).lastrowid
    conn.execute("INSERT INTO group_members (group_id, user_id, joined_at) VALUES (?, ?, ?)", (gid, owner_id, t))
    return gid


def in_vehicles_group(conn: sqlite3.Connection, uid: int, owner_id: int) -> None:
    with db.transaction(conn):
        gid = vehicles_group(conn, owner_id)
        conn.execute("INSERT OR IGNORE INTO group_members (group_id, user_id, joined_at) VALUES (?, ?, ?)",
                     (gid, uid, int(time.time())))


def ids(conn: sqlite3.Connection) -> set[int]:
    return {r[0] for r in conn.execute("SELECT user_id FROM trackers")}


def message(name: str, why: str, distance_m: float | None, lat: float, lon: float) -> str:
    where = f"https://maps.google.com/?q={lat:.5f},{lon:.5f}"
    if why == "unknown":
        lead = f"🚗 {name} se está moviendo y no sé dónde estás"
    elif distance_m is not None and distance_m >= 1000:
        lead = f"🚗 {name} se está moviendo sin ti (estás a {distance_m / 1000:.1f} km)".replace(".", ",")
    elif distance_m is not None:
        lead = f"🚗 {name} se está moviendo sin ti (estás a {distance_m:.0f} m)"
    else:
        lead = f"🚗 {name} se está moviendo sin ti"
    return f"{lead}\n{where}"


def telegram(text: str) -> None:
    if not config.TELEGRAM_CMD:
        return
    try:
        subprocess.run(shlex.split(config.TELEGRAM_CMD), input=text.encode(), timeout=60, check=True,
                       capture_output=True)
    except Exception as e:  # noqa: BLE001 - the app still gets it
        log.warning("telegram failed: %s", e)


def poll_once(client: TkStar, conn: sqlite3.Connection, t: int) -> bool:
    """Reads the tracker and runs the watch. True while a check is going on (poll faster)."""
    fix = client.last_fix()
    uid = ensure(conn, f"tkstar:{client.device_id}", config.TKSTAR_OWNER, config.CAR_NAME)
    in_vehicles_group(conn, uid, config.TKSTAR_OWNER)
    tr = conn.execute("SELECT * FROM trackers WHERE user_id = ?", (uid,)).fetchone()
    w = Watch.load(tr["state"])
    new = fix is not None and fix.ts > (tr["last_fix"] or 0)
    car = None
    with db.transaction(conn):
        if new:
            # -- A rough fix (cell towers) never replaces a GPS one that is still the same stop
            conn.execute(
                "INSERT OR REPLACE INTO positions (user_id, lat, lon, accuracy_m, ts) VALUES (?, ?, ?, ?, ?)",
                (uid, fix.lat, fix.lon, config.CAR_GPS_ACC_M if fix.gps else config.CAR_ROUGH_ACC_M, fix.ts),
            )
            conn.execute("UPDATE trackers SET last_fix = ?, battery = ?, speed_kmh = ? WHERE user_id = ?",
                         (fix.ts, fix.battery, fix.speed_kmh, uid))
            log.warning("car fix %s %.5f,%.5f %.0f km/h gps=%d battery=%s age=%ds", time.strftime(
                "%H:%M:%S", time.localtime(fix.ts)), fix.lat, fix.lon, fix.speed_kmh, fix.gps, fix.battery, t - fix.ts)
            if fix.gps:
                conn.execute("UPDATE trackers SET gps_lat = ?, gps_lon = ?, gps_ts = ?, gps_speed = ? WHERE user_id = ?",
                             (fix.lat, fix.lon, fix.ts, fix.speed_kmh, uid))
        tr = conn.execute("SELECT * FROM trackers WHERE user_id = ?", (uid,)).fetchone()
        if tr["gps_ts"] is not None:
            car = Fix(tr["gps_lat"], tr["gps_lon"], tr["gps_ts"], tr["gps_speed"] or 0.0)
        p = conn.execute(
            "SELECT p.lat, p.lon, p.accuracy_m, p.ts FROM positions p JOIN settings s ON s.user_id = p.user_id "
            "AND s.ghost = 0 WHERE p.user_id = ?", (tr["owner_id"],)).fetchone()
        owner = Owner(p["lat"], p["lon"], p["accuracy_m"], p["ts"]) if p else None
        s = step(w, fix if new else None, car, owner, t, bool(tr["watch"]))
        conn.execute("UPDATE trackers SET state = ?, moving = ? WHERE user_id = ?", (w.dump(), int(w.moving), uid))
    for e in s.events:
        log.warning("car %s", e)
    if s.wake:
        push.wake([tr["owner_id"]])
    if s.alert is not None and car is not None:
        name = conn.execute("SELECT name FROM users WHERE id = ?", (uid,)).fetchone()["name"]
        log.warning("car alert: %s, owner at %s m", s.alert, None if s.distance_m is None else round(s.distance_m))
        push.car(tr["owner_id"], name, s.distance_m, car.lat, car.lon)
        telegram(message(name, s.alert, s.distance_m, car.lat, car.lon))
    return w.check is not None


def run_forever(stop: threading.Event) -> None:
    client = TkStar(config.TKSTAR_USER, config.TKSTAR_PASS)
    failures = 0
    while not stop.is_set():
        busy = False
        conn = db.connect()
        try:
            busy = poll_once(client, conn, int(time.time()))
            failures = 0
        except Exception as e:  # noqa: BLE001 - the maker's servers come and go: try again later
            failures += 1
            client.key = None
            if failures in (1, 10) or failures % 60 == 0:
                log.warning("car: could not read the tracker (%d in a row): %s", failures, e)
        finally:
            conn.close()
        stop.wait(config.TKSTAR_POLL_FAST_S if busy else config.TKSTAR_POLL_S)


def start() -> threading.Event | None:
    """Starts the poller if the server has a tracker configured. Returns what stops it."""
    if not (config.TKSTAR_USER and config.TKSTAR_PASS and config.TKSTAR_OWNER):
        return None
    logging.basicConfig(format="%(asctime)s %(name)s %(message)s", level=logging.WARNING)
    stop = threading.Event()
    threading.Thread(target=run_forever, args=(stop,), name="tracker", daemon=True).start()
    return stop
