import math

import pytest
from fastapi.testclient import TestClient

from k_radar import config, db, main, push, tracker
from k_radar.tracker import Fix, Owner, Watch, step

SECRET = "test-secret"
HOME = (36.69898, -4.43988)


def north(p, metres):
    return (p[0] + metres / 111_320.0, p[1])


def east(p, metres):
    return (p[0], p[1] + metres / (111_320.0 * math.cos(math.radians(p[0]))))


class Trip:
    """A car going north at `speed` m/s from HOME; the tracker reports every `every` s, `lag` s late."""

    def __init__(self, speed=12.0, every=60, lag=60, start=1000):
        self.speed, self.every, self.lag, self.start = speed, every, lag, start

    def car_at(self, t):
        return north(HOME, max(0, t - self.start) * self.speed)

    def fix_seen_at(self, t):
        """The newest fix the API shows at time t."""
        ft = self.start + ((t - self.lag - self.start) // self.every) * self.every
        if ft < self.start:
            ft = self.start - 600
        lat, lon = self.car_at(ft)
        return Fix(lat, lon, ft, self.speed * 3.6 if ft >= self.start else 0.0)


def run(trip, owner_at, until, watching=True, answers=True, poll=20):
    """Polls like the server does; the owner's phone answers each wake 10 s later. Returns (steps, watch)."""
    w = Watch()
    owner = None
    last_ts = 0
    pending_wake = None
    steps = []
    for t in range(0, until, poll):
        if pending_wake is not None and t >= pending_wake:
            lat, lon = owner_at(pending_wake)
            owner = Owner(lat, lon, 20.0, pending_wake)
            pending_wake = None
        f = trip.fix_seen_at(t)
        new = f.ts > last_ts
        last_ts = max(last_ts, f.ts)
        s = step(w, f if new else None, f, owner, t, watching)
        steps.append((t, s))
        if s.wake and answers:
            pending_wake = t + 10
        if s.alert or s.together:
            break
    return steps, w


def outcome(steps):
    for t, s in steps:
        if s.alert:
            return s.alert, t
        if s.together:
            return "together", t
    return None, None


def test_owner_driving_is_never_an_alert():
    for speed in (5.0, 12.0, 25.0, 33.0):
        trip = Trip(speed=speed)
        what, _ = outcome(run(trip, trip.car_at, 3000)[0])
        assert what == "together", speed


def test_owner_driving_with_a_slow_tracker():
    trip = Trip(speed=15.0, every=120, lag=90)
    assert outcome(run(trip, trip.car_at, 3000)[0])[0] == "together"


def test_thief_from_home_while_owner_stays_home():
    trip = Trip(speed=10.0)
    what, t = outcome(run(trip, lambda _t: east(HOME, 30), 3000)[0])
    assert what in ("static", "far")
    assert t - trip.start <= 300  # within 5 minutes


def test_thief_while_owner_far_away():
    trip = Trip(speed=10.0)
    what, t = outcome(run(trip, lambda _t: east(HOME, 8000), 3000)[0])
    assert what == "far"
    assert t - trip.start <= 150


def test_owner_phone_silent_still_alerts():
    trip = Trip(speed=10.0)
    steps, _ = run(trip, trip.car_at, 3000, answers=False)
    what, t = outcome(steps)
    assert what == "unknown"


def test_watch_off_never_checks():
    trip = Trip(speed=10.0)
    steps, w = run(trip, lambda _t: east(HOME, 8000), 3000, watching=False)
    assert outcome(steps) == (None, None)
    assert not any(s.wake for _, s in steps)
    assert w.moving


def test_drift_while_parked_is_not_moving():
    w = Watch()
    owner = Owner(*east(HOME, 5000), 20.0, 0)
    for i, d in enumerate((0, 40, 120, 80, 150)):
        lat, lon = north(HOME, d)
        s = step(w, Fix(lat, lon, 100 * i), Fix(lat, lon, 100 * i), owner, 100 * i + 30, True)
        assert not s.wake and not s.alert
    assert not w.moving


def test_parks_again_after_stop_and_watches_the_next_trip():
    w = Watch()
    owner = Owner(*east(HOME, 8000), 20.0, 0)
    step(w, Fix(*HOME, 0), Fix(*HOME, 0), owner, 10, True)
    p = north(HOME, 500)
    s = step(w, Fix(*p, 100), Fix(*p, 100), owner, 110, True)
    assert w.moving and s.wake  # owner's position is old: wake first
    owner = Owner(*p, 20.0, 115)  # the owner was in it
    s = step(w, None, Fix(*p, 100), owner, 120, True)
    assert not s.alert
    w.check = None  # (say it settled as together)
    s = step(w, None, Fix(*p, 100), owner, 100 + config.CAR_STOP_S, True)
    assert not w.moving and "parked" in s.events
    q = north(p, 600)
    s = step(w, Fix(*q, 2000), Fix(*q, 2000), Owner(*east(HOME, 8000), 20.0, 1990), 2010, True)
    assert s.alert == "far"


def test_message():
    assert tracker.message("Scénic", "far", 2345, *HOME).startswith("🚗 Scénic se está moviendo sin ti (estás a 2,3 km)")
    assert "no sé dónde estás" in tracker.message("Scénic", "unknown", None, *HOME)
    assert "maps.google.com/?q=36.69898,-4.43988" in tracker.message("Scénic", "far", 400, *HOME)


# ── API ──────────────────────────────────────────────────────────────


@pytest.fixture()
def client(tmp_path, monkeypatch):
    monkeypatch.setattr(config, "DB_PATH", str(tmp_path / "t.db"))
    monkeypatch.setattr(config, "REGISTER_SECRET", SECRET)
    main.limiter.reset()
    with TestClient(main.app) as c:
        yield c


def register(client, name, **kw):
    r = client.post("/register", json={"name": name, **kw})
    assert r.status_code == 200, r.text
    return r.json()


def auth(user):
    return {"Authorization": f"Bearer {user['token']}"}


class FakeClient:
    device_id = "861837"

    def __init__(self):
        self.fix = Fix(*HOME, 1_000_000, 0.0, True, 30)

    def last_fix(self):
        return self.fix


def test_tracker_is_seen_only_by_its_owner(client, monkeypatch):
    koba = register(client, "Koba", secret=SECRET)
    code = client.post("/invites", headers=auth(koba)).json()["code"]
    dani = register(client, "Dani", invite=code)
    monkeypatch.setattr(config, "TKSTAR_OWNER", koba["user_id"])
    conn = db.connect()
    tracker.poll_once(FakeClient(), conn, 1_000_030)
    car = conn.execute("SELECT user_id FROM trackers").fetchone()[0]

    friends = client.get("/friends", headers=auth(koba)).json()
    f = next(f for f in friends if f["id"] == car)
    assert f["name"] == "Scénic"
    assert f["tracker"] == {"icon": "car", "color": "#E53935", "watch": True, "moving": False, "battery": 30,
                            "speed_kmh": 0.0, "lat": HOME[0], "lon": HOME[1]}
    assert f["last_seen"] == 1_000_000
    assert all(f["tracker"] is None for f in friends if f["id"] != car)
    assert [f["name"] for f in client.get("/friends", headers=auth(dani)).json()] == ["Koba"]
    assert [r["name"] for r in client.get("/radar", headers=auth(koba)).json()] == ["Scénic"]

    # -- It stays with its owner: no unpairing, no groups, no Bluetooth key, no alert rules of its own
    assert client.delete(f"/friends/{car}", headers=auth(koba)).status_code == 403
    g = client.post("/groups", headers=auth(koba), json={"name": "Casa"}).json()
    assert client.post(f"/groups/{g['id']}/requests", headers=auth(koba), json={"user_ids": [car]}).status_code == 403
    assert [k["friend_id"] for k in client.get("/ble-keys", headers=auth(koba)).json()] == [dani["user_id"]]
    r = client.post("/alerts", headers=auth(koba), json={"friend_id": car, "kind": "near", "distance_m": 500})
    assert r.status_code == 422

    # -- The owner names it and sets it up; nobody else can
    body = {"name": "La Roja", "icon": "van", "color": "#1E88E5", "watch": False}
    assert client.put(f"/trackers/{car}", headers=auth(dani), json=body).status_code == 404
    assert client.put(f"/trackers/{car}", headers=auth(koba), json={"icon": "bus"}).status_code == 422
    assert client.put(f"/trackers/{car}", headers=auth(koba), json=body).status_code == 204
    f = next(f for f in client.get("/friends", headers=auth(koba)).json() if f["id"] == car)
    assert f["name"] == "La Roja" and f["tracker"]["icon"] == "van" and f["tracker"]["watch"] is False


def test_poll_alerts_owner_when_car_leaves(client, monkeypatch):
    koba = register(client, "Koba", secret=SECRET)
    monkeypatch.setattr(config, "TKSTAR_OWNER", koba["user_id"])
    sent, texts = [], []
    monkeypatch.setattr(push, "send", lambda ids, msg: sent.append((ids, msg)))
    monkeypatch.setattr(tracker, "telegram", texts.append)
    monkeypatch.setattr(main, "now", lambda: 1_000_080)
    assert client.post("/location", headers=auth(koba), json={"lat": east(HOME, 5000)[0], "lon": east(HOME, 5000)[1],
                                                              "accuracy_m": 20}).status_code == 200
    conn = db.connect()
    fake = FakeClient()
    tracker.poll_once(fake, conn, 1_000_030)
    fake.fix = Fix(*north(HOME, 800), 1_000_060, 40.0, True, 30)
    busy = tracker.poll_once(fake, conn, 1_000_090)
    assert not busy
    assert sent[-1][1]["t"] == "car" and sent[-1][1]["name"] == "Scénic"
    assert texts and "sin ti" in texts[0]
    assert conn.execute("SELECT accuracy_m FROM positions WHERE user_id <> ?", (koba["user_id"],)).fetchone()[0] == 15


def test_tracker_is_always_in_the_vehicles_group(client, monkeypatch):
    koba = register(client, "Koba", secret=SECRET)
    code = client.post("/invites", headers=auth(koba)).json()["code"]
    dani = register(client, "Dani", invite=code)
    monkeypatch.setattr(config, "TKSTAR_OWNER", koba["user_id"])
    conn = db.connect()
    tracker.poll_once(FakeClient(), conn, 1_000_030)
    tracker.poll_once(FakeClient(), conn, 1_000_090)  # (once)
    car = conn.execute("SELECT user_id FROM trackers").fetchone()[0]
    groups = client.get("/groups", headers=auth(koba)).json()
    assert len(groups) == 1
    g = groups[0]
    assert g["name"] == "Vehículos" and g["vehicles"] is True
    assert [m["id"] for m in g["members"]] == [koba["user_id"], car]
    f = next(f for f in client.get("/friends", headers=auth(koba)).json() if f["id"] == car)
    assert f["groups"] == [g["id"]]
    assert client.get("/groups", headers=auth(dani)).json() == []

    # -- Only renamed: no invites, no new members, nobody leaves or is put out, never deleted
    gid = g["id"]
    assert client.put(f"/groups/{gid}", headers=auth(koba), json={"name": "Coches"}).status_code == 204
    assert client.get("/groups", headers=auth(koba)).json()[0]["name"] == "Coches"
    assert client.post("/invites", headers=auth(koba), json={"group_id": gid}).status_code == 403
    r = client.post(f"/groups/{gid}/requests", headers=auth(koba), json={"user_ids": [dani["user_id"]]})
    assert r.status_code == 403
    assert client.delete(f"/groups/{gid}/members/{car}", headers=auth(koba)).status_code == 403
    assert client.delete(f"/groups/{gid}/members/{koba['user_id']}", headers=auth(koba)).status_code == 403
    assert client.delete(f"/groups/{gid}", headers=auth(koba)).status_code == 403
