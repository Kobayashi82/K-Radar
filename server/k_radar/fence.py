"""Modes, dynamic geofences and proximity alerts (K-Radar.md §5.1–§5.3). Pure: no database, no network, no clock.

The guarantee, for every pair (A, B) of friends where at least one is in FENCE mode:

    reach(A) + reach(B) + acc_A + acc_B + M  <=  min over the pair's edges e of |d(center_A, center_B) - e|

where center is the fence centre (FENCE) or the last reported position (NEAR/CLOSE), and reach is how far the phone may
be from its centre without the server hearing about it: the fence radius in FENCE, and V_MAX * interval in NEAR/CLOSE
(it reports every interval). M = V_MAX * T_LAT covers the minutes Android may take to report a fence exit. While it
holds, the distance between A and B cannot cross an edge without one of them reporting first. The edges of a pair
are the distances where an alert rule of either side fires or re-arms (phase 7: «a menos de 2 km», «a más de 5 km»…);
the default is the single R of §5.3.

When a report breaks it for a friend X in FENCE (A comes closer, or A has to leave FENCE), X is woken (push) to report
too: `Decision.wake`. Until X reports, the pair is "pending". To avoid two phones fighting for the same room, each
side takes at most half of the slack of a pair, unless the other side leaves it more (it is in NEAR, or far).
"""

from __future__ import annotations

import math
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
    rearm_factor: float = config.ALERT_REARM_FACTOR
    rearm_min: float = config.ALERT_REARM_MIN_M
    fresh_far_s: int = config.ALERT_FRESH_FAR_S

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


Edges = dict[int, tuple[float, ...]]  # friend id -> the distances that pair must not cross unseen


def slack(a: State, b: State, p: Params, edges: tuple[float, ...] | None = None) -> float:
    """The room a pair has for both reaches: distance to the nearest edge - acc_a - acc_b - M (no edges: unlimited)."""
    edges = (p.r,) if edges is None else edges
    if not edges:
        return math.inf
    d = geo.distance_m(a.lat, a.lon, b.lat, b.lon)
    return min(abs(d - e) for e in edges) - a.acc - b.acc - p.margin


def holds(a: State, b: State, p: Params = DEFAULT, edges: tuple[float, ...] | None = None) -> bool:
    """The invariant for a pair (only meaningful when at least one is in FENCE)."""
    return a.reach(p) + b.reach(p) <= slack(a, b, p, edges) + 1e-6


def decide(me: State, friends: list[State], p: Params = DEFAULT, edges: Edges | None = None) -> Decision:
    """
    A new report from `me` (its `lat/lon/acc`; its old mode and radius are ignored). `friends`: the current state of
    each friend that shares its position (not in ghost mode, has reported at least once). `edges`: per friend, the
    distances to watch ([edges_of]); None = just R for everyone.
    """
    if not friends:
        return Decision(FENCE, p.fence_max_base, p.heartbeat_s)

    dists = {f.id: geo.distance_m(me.lat, me.lon, f.lat, f.lon) for f in friends}
    d_min = min(dists.values())

    if d_min < p.near_m:
        mode = CLOSE if d_min < p.close_m else NEAR
        return _leave_fence(me, friends, mode, p.interval(mode), d_min, p, edges)

    r_max = max(p.fence_max_base, d_min / p.fence_max_div)
    radius = r_max
    for f in friends:
        s = slack(me, f, p, _edges(edges, f.id))
        avail = s - f.reach(p)  # never more than this: the invariant
        # -- Half of the pair's room, unless the friend leaves more (it is far, or will shrink when it reports)
        radius = min(radius, avail, max(s / 2, p.fence_min) if f.mode == FENCE else avail)

    if radius >= p.fence_min:
        return Decision(FENCE, radius, p.heartbeat_s, d_min=d_min)

    # -- No fence fits. A poor fix (wifi, cell towers): try again with GPS soon. Otherwise report every minute, and
    # -- wake the friends whose fences take more than their half, so they leave room.
    if me.acc > p.good_accuracy:
        return _leave_fence(me, friends, NEAR, p.retry_high_accuracy_s, d_min, p, edges, high_accuracy=True)
    return _leave_fence(me, friends, NEAR, p.near_interval_s, d_min, p, edges)


def _edges(edges: Edges | None, friend: int) -> tuple[float, ...] | None:
    return None if edges is None else edges.get(friend, ())


def _leave_fence(me: State, friends: list[State], mode: str, interval: int, d_min: float, p: Params,
                 edges: Edges | None, high_accuracy: bool = False) -> Decision:
    """`me` reports every `interval` from now on: wake the friends in FENCE for which that breaks the invariant."""
    new = State(me.id, me.lat, me.lon, me.acc, mode, None, interval)
    wake = [f.id for f in friends if f.mode == FENCE and not holds(new, f, p, _edges(edges, f.id))]
    return Decision(mode, None, interval, high_accuracy=high_accuracy, d_min=d_min, wake=wake)


# ── alerts (§5.3, phase 7) ────────────────────────────────────────────

NEAR_RULE = "near"  # «cuando esté a menos de X»
FAR_RULE = "far"  # «cuando esté a más de X»


@dataclass(frozen=True)
class Rule:
    """One alert rule, already resolved to one friend: `owner` is told when `about` is nearer (or farther) than X."""

    id: int
    owner: int
    about: int
    kind: str = NEAR_RULE
    distance: float = config.ALERT_ENTER_M

    @property
    def key(self) -> tuple[int, int, int]:
        return self.id, self.owner, self.about

    def rearm(self, p: Params = DEFAULT) -> float:
        """Where it arms again: well beyond X (near), well within it (far)."""
        if self.kind == NEAR_RULE:
            return max(self.distance * p.rearm_factor, self.distance + p.rearm_min)
        return self.distance / p.rearm_factor

    def met(self, d: float) -> bool:
        return d < self.distance if self.kind == NEAR_RULE else d > self.distance

    def rearmed(self, d: float, p: Params = DEFAULT) -> bool:
        return d > self.rearm(p) if self.kind == NEAR_RULE else d < self.rearm(p)

    def fresh_s(self, p: Params = DEFAULT) -> float:
        """How old the positions may be: ALERT_FRESH_S at short range, longer for kilometres."""
        if self.distance <= p.enter_m:
            return p.fresh_s
        return max(p.fresh_far_s, self.distance / 10)

    def max_acc(self, p: Params = DEFAULT) -> float:
        """How rough the positions may be: GPS at short range, wifi is fine for kilometres."""
        return max(p.alert_max_acc, self.distance / 5)


def default_rules(pairs: set[tuple[int, int]], p: Params = DEFAULT) -> list[Rule]:
    """The alert of §5.3 for every pair, both ways (the simulator and the tests)."""
    return [Rule(0, a, b, NEAR_RULE, p.enter_m) for x, y in pairs for a, b in ((x, y), (y, x))]


def edges_of(me: int, rules: list[Rule], p: Params = DEFAULT) -> Edges:
    """Per friend, the distances where a rule between us (either way) fires or re-arms: what geofences must watch."""
    out: dict[int, set[float]] = {}
    for r in rules:
        if me not in (r.owner, r.about):
            continue
        other = r.about if r.owner == me else r.owner
        out.setdefault(other, set()).update((r.distance, r.rearm(p)))
    return {k: tuple(sorted(v)) for k, v in out.items()}


def alert_step(distance: float, armed: bool, p: Params = DEFAULT) -> tuple[bool, bool]:
    """The default rule, one direction: (alert now?, armed afterwards)."""
    r = Rule(0, 0, 0, NEAR_RULE, p.enter_m)
    if r.met(distance) and armed:
        return True, False
    if r.rearmed(distance, p):
        return False, True
    return False, armed


@dataclass(frozen=True)
class Alert:
    to: int  # who gets the notice
    about: int  # who is near (or far)
    distance_m: float
    kind: str = NEAR_RULE
    threshold_m: float = config.ALERT_ENTER_M


@dataclass
class Proximity:
    alerts: list[Alert] = field(default_factory=list)
    refresh: list[int] = field(default_factory=list)  # friends whose position is too old or rough: wake them
    precise: bool = False  # mine is too rough for a rule that is about to fire: next fix with GPS


def proximity(me: int, me_pos: tuple[float, float, float], friends: dict[int, tuple[float, float, float, float]],
              now: float, rules: list[Rule], armed: dict[tuple[int, int, int], bool], push: bool,
              p: Params = DEFAULT) -> Proximity:
    """
    Alerts after `me` reports (lat, lon, acc), from last positions: friends id → (lat, lon, acc, ts). `rules`: those
    between me and these friends, both ways. Mine go back in the answer; a friend's only if it can be pushed now
    (`push`), else they wait for that friend's own report. A rule fires only with positions fresh and precise enough
    for its distance: if the friend's is not, it goes to `refresh` (its report decides); if mine is not, `precise`.
    `armed` rule.key → bool, missing = armed; updated in place.
    """
    out = Proximity()
    for r in rules:
        if me not in (r.owner, r.about):
            continue
        other = r.about if r.owner == me else r.owner
        if other not in friends:
            continue
        lat, lon, acc, ts = friends[other]
        d = geo.distance_m(me_pos[0], me_pos[1], lat, lon)
        is_armed = armed.get(r.key, True)
        if r.met(d) and is_armed:
            if now - ts > r.fresh_s(p) or acc > r.max_acc(p):
                if other not in out.refresh:
                    out.refresh.append(other)
                continue
            if me_pos[2] > r.max_acc(p):
                out.precise = True
                continue
            if r.owner == other and not push:
                continue
            armed[r.key] = False
            out.alerts.append(Alert(r.owner, r.about, d, r.kind, r.distance))
        elif r.rearmed(d, p):
            armed[r.key] = True
    return out
