"""Modes, dynamic geofences and proximity alerts (K-Radar.md §5.1–§5.3). Pure: no database, no network, no clock.

The guarantee, for every pair (A, B) of friends where at least one is in FENCE mode:

    reach(A) + reach(B) + acc_A + acc_B + M  <=  d(center_A, center_B) - R

where center is the fence centre (FENCE) or the last reported position (NEAR/CLOSE), and reach is how far the phone may
be from its centre without the server hearing about it: the fence radius in FENCE, and V_MAX * interval in NEAR/CLOSE
(it reports every interval). M = V_MAX * T_LAT covers the minutes Android may take to report a fence exit. While it
holds, A and B cannot be closer than R without one of them reporting first.

When a report breaks it for a friend X in FENCE (A comes closer, or A has to leave FENCE), X is woken (push) to report
too: `Decision.wake`. Until X reports, the pair is "pending". To avoid two phones fighting for the same room, each
side takes at most half of the slack of a pair, unless the other side leaves it more (it is in NEAR, or far).
"""

from __future__ import annotations

from dataclasses import dataclass, field

from . import config, geo

FENCE = "FENCE"
NEAR = "NEAR"
CLOSE = "CLOSE"


@dataclass(frozen=True)
class Params:
    r: float = config.ALERT_ENTER_M
    near_m: float = config.NEAR_M
    close_m: float = config.CLOSE_M
    near_interval_s: int = config.NEAR_INTERVAL_S
    close_interval_s: int = config.CLOSE_INTERVAL_S
    heartbeat_s: int = config.HEARTBEAT_S
    retry_high_accuracy_s: int = config.RETRY_HIGH_ACCURACY_S
    v_max: float = config.V_MAX_MS
    t_lat: float = config.T_LAT_S
    fence_min: float = config.FENCE_MIN_M
    fence_max_base: float = config.FENCE_MAX_BASE_M
    fence_max_div: float = config.FENCE_MAX_DIV
    good_accuracy: float = config.GOOD_ACCURACY_M
    enter_m: float = config.ALERT_ENTER_M
    exit_m: float = config.ALERT_EXIT_M
    fresh_s: int = config.ALERT_FRESH_S
    alert_max_acc: float = config.ALERT_MAX_ACC_M

    @property
    def margin(self) -> float:
        """M: how far a phone may travel while Android takes its time to report a fence exit."""
        return self.v_max * self.t_lat

    def interval(self, mode: str) -> int:
        return {NEAR: self.near_interval_s, CLOSE: self.close_interval_s}.get(mode, self.heartbeat_s)


DEFAULT = Params()


@dataclass(frozen=True)
class State:
    """What the server knows of a phone: its centre (fence centre, or last position outside FENCE), mode and radius."""

    id: int
    lat: float
    lon: float
    acc: float
    mode: str
    radius: float | None = None  # FENCE only
    interval: int | None = None  # NEAR/CLOSE: how often it reports (default: the mode's)

    def reach(self, p: Params) -> float:
        if self.mode == FENCE:
            return self.radius or 0.0
        return p.v_max * (self.interval or p.interval(self.mode))


@dataclass
class Decision:
    mode: str
    radius: float | None  # the geofence, centred on the reported position (FENCE only)
    interval_s: int
    high_accuracy: bool = False
    d_min: float | None = None
    wake: list[int] = field(default_factory=list)  # friends in FENCE that must report now (push)

    def state(self, id: int, lat: float, lon: float, acc: float) -> State:
        return State(id, lat, lon, acc, self.mode, self.radius, None if self.mode == FENCE else self.interval_s)


def slack(a: State, b: State, p: Params) -> float:
    """The room a pair has for both reaches: d - R - acc_a - acc_b - M."""
    return geo.distance_m(a.lat, a.lon, b.lat, b.lon) - p.r - a.acc - b.acc - p.margin


def holds(a: State, b: State, p: Params = DEFAULT) -> bool:
    """The invariant for a pair (only meaningful when at least one is in FENCE)."""
    return a.reach(p) + b.reach(p) <= slack(a, b, p) + 1e-6


def decide(me: State, friends: list[State], p: Params = DEFAULT) -> Decision:
    """
    A new report from `me` (its `lat/lon/acc`; its old mode and radius are ignored). `friends`: the current state of
    each friend that shares its position (not in ghost mode, has reported at least once).
    """
    if not friends:
        return Decision(FENCE, p.fence_max_base, p.heartbeat_s)

    dists = {f.id: geo.distance_m(me.lat, me.lon, f.lat, f.lon) for f in friends}
    d_min = min(dists.values())

    if d_min < p.near_m:
        mode = CLOSE if d_min < p.close_m else NEAR
        return _leave_fence(me, friends, mode, p.interval(mode), d_min, p)

    r_max = max(p.fence_max_base, d_min / p.fence_max_div)
    radius = r_max
    for f in friends:
        s = slack(me, f, p)
        avail = s - f.reach(p)  # never more than this: the invariant
        # -- Half of the pair's room, unless the friend leaves more (it is far, or will shrink when it reports)
        radius = min(radius, avail, max(s / 2, p.fence_min) if f.mode == FENCE else avail)

    if radius >= p.fence_min:
        return Decision(FENCE, radius, p.heartbeat_s, d_min=d_min)

    # -- No fence fits. A poor fix (wifi, cell towers): try again with GPS soon. Otherwise report every minute, and
    # -- wake the friends whose fences take more than their half, so they leave room.
    if me.acc > p.good_accuracy:
        return _leave_fence(me, friends, NEAR, p.retry_high_accuracy_s, d_min, p, high_accuracy=True)
    return _leave_fence(me, friends, NEAR, p.near_interval_s, d_min, p)


def _leave_fence(me: State, friends: list[State], mode: str, interval: int, d_min: float, p: Params,
                 high_accuracy: bool = False) -> Decision:
    """`me` reports every `interval` from now on: wake the friends in FENCE for which that breaks the invariant."""
    new = State(me.id, me.lat, me.lon, me.acc, mode, None, interval)
    wake = [f.id for f in friends if f.mode == FENCE and not holds(new, f, p)]
    return Decision(mode, None, interval, high_accuracy=high_accuracy, d_min=d_min, wake=wake)


# ── proximity alerts (§5.3) ───────────────────────────────────────────


def alert_step(distance: float, armed: bool, p: Params = DEFAULT) -> tuple[bool, bool]:
    """One direction of a pair: (alert now?, armed afterwards). Alerts on entering ENTER; re-arms beyond EXIT."""
    if distance < p.enter_m and armed:
        return True, False
    if distance > p.exit_m:
        return False, True
    return False, armed


@dataclass(frozen=True)
class Alert:
    to: int  # who gets the notice
    about: int  # who is near
    distance_m: float


def proximity(me: int, me_pos: tuple[float, float, float], friends: dict[int, tuple[float, float, float, float]], now: float,
              armed: dict[tuple[int, int], bool], push: bool, p: Params = DEFAULT) -> tuple[list[Alert], list[int]]:
    """
    Alerts after `me` reports (lat, lon, acc), from last positions: friends id → (lat, lon, acc, ts). Both directions:
    me→friend always (it goes back in the answer); friend→me only if it can be pushed now (`push`), else it waits for
    that friend's own report. Only with fresh, precise positions on both sides: if the friend's is old or rough, it
    goes in the second list, to be woken (its report decides); if mine is rough, my next one (in CLOSE, GPS) decides.
    `armed` (user, other) → bool, missing = armed; updated in place.
    """
    alerts, refresh = [], []
    for other, (lat, lon, acc, ts) in friends.items():
        d = geo.distance_m(me_pos[0], me_pos[1], lat, lon)
        if d < p.enter_m and (armed.get((me, other), True) or armed.get((other, me), True)):
            if now - ts > p.fresh_s or acc > p.alert_max_acc:
                refresh.append(other)
                continue
            if me_pos[2] > p.alert_max_acc:
                continue
        for to, about in ((me, other), (other, me)):
            if to == other and not push and d < p.enter_m:
                continue
            fire, armed[(to, about)] = alert_step(d, armed.get((to, about), True), p)
            if fire:
                alerts.append(Alert(to, about, d))
    return alerts, refresh
