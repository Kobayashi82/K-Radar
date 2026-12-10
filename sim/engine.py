"""K-Radar simulator: fake phones move around Málaga (and further), report like the app does, and the server's pure logic
(server/k_radar/fence.py) decides modes, geofences and alerts. Used by sim/simulate.py and by the server's tests.

Phone rules (what the app does, K-Radar.md §5):
- FENCE: silent until it leaves its geofence; Android reports the exit after a random delay of up to T_LAT. Also a
  heartbeat every HEARTBEAT_S.
- NEAR / CLOSE: a report every interval, only if it moved (MIN_MOVE_M), and the heartbeat anyway.
- Woken by a push (the server's `wake`): reports after a few seconds.
"""

from __future__ import annotations

import math
import random
import sys
from dataclasses import dataclass, field
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "server"))

from k_radar import fence, geo  # noqa: E402

LAT0, LON0 = 36.7213, -4.4214  # Málaga
M_PER_DEG = 111_320.0
# -- What the app asks Fused for: no update unless the phone moved this much since the last one (none in a boost)
MIN_MOVE_M = {fence.NEAR: 50.0, fence.CLOSE: 15.0}


def to_latlon(x: float, y: float) -> tuple[float, float]:
    return LAT0 + y / M_PER_DEG, LON0 + x / (M_PER_DEG * math.cos(math.radians(LAT0)))


@dataclass
class Phone:
    id: int
    name: str
    x: float
    y: float
    places: list[tuple[float, float]]
    rng: random.Random
    speed: float = 0.0  # m/s while travelling
    target: tuple[float, float] | None = None
    stay_until: float = 0.0
    # -- client state
    mode: str | None = None
    fence_c: tuple[float, float] | None = None  # lat, lon
    fence_r: float = 0.0
    interval: int = 0
    last_report: float = -1e9
    exit_at: float | None = None
    wake_at: float | None = None
    high_accuracy: bool = False
    reports: int = 0
    report_xy: tuple[float, float] = (0.0, 0.0)

    @property
    def latlon(self) -> tuple[float, float]:
        return to_latlon(self.x, self.y)

    def move(self, t: float, dt: float) -> None:
        if self.target is None:
            if t < self.stay_until or not self.places:
                return
            self.target = self.rng.choice(self.places)
            dist = math.hypot(self.target[0] - self.x, self.target[1] - self.y)
            # -- Walk short trips, drive long ones (up to V_MAX)
            self.speed = 1.4 if dist < 1500 else self.rng.uniform(5, fence.DEFAULT.v_max) if dist < 6000 else \
                self.rng.uniform(15, fence.DEFAULT.v_max)
        tx, ty = self.target
        dx, dy = tx - self.x, ty - self.y
        dist = math.hypot(dx, dy)
        step = self.speed * dt
        if dist <= step:
            self.x, self.y = tx, ty
            self.target = None
            self.stay_until = t + self.rng.uniform(10, 120) * 60
        else:
            self.x += dx / dist * step
            self.y += dy / dist * step


@dataclass
class World:
    phones: list[Phone]
    pairs: set[tuple[int, int]]
    params: fence.Params = fence.DEFAULT
    push: bool = True  # pushes for wakes and alerts (ntfy, phase 4)
    seed: int = 1
    t: float = 0.0
    states: dict[int, fence.State] = field(default_factory=dict)
    positions: dict[int, tuple[float, float, float, float]] = field(default_factory=dict)  # lat, lon, acc, ts
    armed: dict[tuple[int, int, int], bool] = field(default_factory=dict)
    rules: list[fence.Rule] = field(default_factory=list)  # empty: the default alert (§5.3) for every pair
    # -- (t, alert, true distance, fastest of the two in m/s)
    alerts: list[tuple[float, fence.Alert, float, float]] = field(default_factory=list)
    pending: set[int] = field(default_factory=set)

    def __post_init__(self) -> None:
        self.rng = random.Random(self.seed)
        self.by_id = {p.id: p for p in self.phones}
        if not self.rules:
            self.rules = fence.default_rules(self.pairs, self.params)

    def friends(self, uid: int) -> list[int]:
        return [b if a == uid else a for a, b in self.pairs if uid in (a, b)]

    def report(self, ph: Phone) -> None:
        p = self.params
        lat, lon = ph.latlon
        # -- The fix: precise when asked, otherwise network-ish; sometimes very rough
        if ph.high_accuracy:
            acc = self.rng.uniform(4, 15)
        else:
            acc = self.rng.choice([15, 25, 40, 60, 100, 100, 300, 800])
        err = self.rng.uniform(0, acc * 0.8)
        ang = self.rng.uniform(0, 2 * math.pi)
        rx, ry = ph.x + err * math.cos(ang), ph.y + err * math.sin(ang)
        lat, lon = to_latlon(rx, ry)

        friends = [self.states[f] for f in self.friends(ph.id) if f in self.states]
        me = fence.State(ph.id, lat, lon, acc, fence.NEAR)
        mine = [r for r in self.rules if ph.id in (r.owner, r.about)]
        d = fence.decide(me, friends, p, fence.edges_of(ph.id, mine, p))
        self.states[ph.id] = d.state(ph.id, lat, lon, acc)
        self.positions[ph.id] = (lat, lon, acc, self.t)
        self.pending.discard(ph.id)

        ph.reports += 1
        ph.mode, ph.interval, ph.high_accuracy = d.mode, d.interval_s, d.high_accuracy
        ph.fence_c = (lat, lon) if d.mode == fence.FENCE else None
        ph.fence_r = d.radius or 0.0
        ph.last_report, ph.exit_at, ph.wake_at = self.t, None, None
        ph.report_xy = (ph.x, ph.y)

        known = {f: self.positions[f] for f in self.friends(ph.id) if f in self.positions}
        prox = fence.proximity(ph.id, (lat, lon, acc), known, self.t, mine, self.armed, self.push, p)
        alerts, refresh = prox.alerts, prox.refresh
        ph.high_accuracy = ph.high_accuracy or prox.precise
        for a in alerts:
            speed = max(self.by_id[i].speed if self.by_id[i].target else 0.0 for i in (a.to, a.about))
            self.alerts.append((self.t, a, self.true_distance(a.to, a.about), speed))

        for w in d.wake:
            self.pending.add(w)
        for w in d.wake + refresh:
            if self.push:
                other = self.by_id[w]
                if other.wake_at is None:
                    other.wake_at = self.t + self.rng.uniform(2, 15)

    def step(self, dt: float = 5.0) -> None:
        p = self.params
        self.t += dt
        for ph in self.phones:
            ph.move(self.t, dt)
        for ph in self.phones:
            due = ph.mode is None
            if ph.wake_at is not None and self.t >= ph.wake_at:
                due = True
            elif ph.mode == fence.FENCE:
                lat, lon = ph.latlon
                if ph.exit_at is None and geo.distance_m(lat, lon, *ph.fence_c) > ph.fence_r:
                    ph.exit_at = self.t + self.rng.uniform(0, p.t_lat)  # Android takes its time
                if ph.exit_at is not None and self.t >= ph.exit_at:
                    due = True
                if self.t - ph.last_report >= p.heartbeat_s:
                    due = True
            elif ph.mode is not None and self.t - ph.last_report >= ph.interval:
                moved = math.hypot(ph.x - ph.report_xy[0], ph.y - ph.report_xy[1])
                if ph.high_accuracy or moved >= MIN_MOVE_M.get(ph.mode, 0.0) or self.t - ph.last_report >= p.heartbeat_s:
                    due = True
            if due:
                self.report(ph)

    def true_distance(self, a: int, b: int) -> float:
        pa, pb = self.by_id[a], self.by_id[b]
        return math.hypot(pa.x - pb.x, pa.y - pb.y)


def malaga_world(n: int = 6, seed: int = 1, far: bool = True, push: bool = True) -> World:
    """n friends (all paired) around Málaga with shared places where they meet; with `far`, one more in London."""
    rng = random.Random(seed)
    shared = [(rng.uniform(-6000, 6000), rng.uniform(-4000, 4000)) for _ in range(4)]
    phones = []
    for i in range(n):
        home = (rng.uniform(-9000, 9000), rng.uniform(-6000, 6000))
        work = (rng.uniform(-9000, 9000), rng.uniform(-6000, 6000))
        places = [home, work, rng.choice(shared)]
        phones.append(Phone(i + 1, f"amigo{i + 1}", home[0], home[1], places, random.Random(seed * 100 + i)))
    if far:
        # -- London: about 1,680 km north; stays put
        phones.append(Phone(n + 1, "londres", 383_000, 1_646_000, [], random.Random(seed)))
    ids = [p.id for p in phones]
    pairs = {(a, b) for a in ids for b in ids if a < b}
    return World(phones, pairs, push=push, seed=seed)
