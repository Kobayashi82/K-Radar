"""Modes, dynamic geofences and proximity alerts (K-Radar.md §5.1–§5.3). Pure: no database, no network, no clock.

Beyond NEAR_M of every friend a phone is always in FENCE. For each pair (A, B) the room is

    room(A, B) = min over the pair's edges e of |d(center_A, center_B) - e|  -  acc_A - acc_B

where center is the fence centre (FENCE) or the last reported position (NEAR/CLOSE). The edges of a pair are the
distances where an alert rule of either side fires or re-arms (phase 7: «a menos de 2 km», «a más de 5 km»…); the
default is R of §5.3 and where it re-arms. Each side's fence takes at most half the room, never less than FENCE_MIN:

    radius_A <= max(room / 2, FENCE_MIN)

so two fences cannot both hide a crossing of an edge (but for FENCE_MIN). A phone outside FENCE is not counted: it
reports when it moves. There is no margin for the minutes Android may take to report an exit (it used to be
V_MAX * T_LAT = 4 km, and with it every friend within ~6 km stayed in NEAR all day): an alert may come that late.

When a report leaves a friend X in FENCE with more than its half (A comes closer), X is woken (push) to report too and
shrink: `Decision.wake`. Until X reports, the pair is "pending". Nobody at FENCE_MIN is woken, so two phones never
wake each other back and forth.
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


def default_edges(p: Params = DEFAULT) -> tuple[float, ...]:
    """The default alert of §5.3: where it fires (R) and where it re-arms."""
    return (p.enter_m, p.exit_m)


def room(a: State, b: State, p: Params = DEFAULT, edges: tuple[float, ...] | None = None) -> float:
    """The room a pair has for both fences: distance to the nearest edge - acc_a - acc_b (no edges: unlimited)."""
    edges = default_edges(p) if edges is None else edges
    if not edges:
        return math.inf
    d = geo.distance_m(a.lat, a.lon, b.lat, b.lon)
    return min(abs(d - e) for e in edges) - a.acc - b.acc


def share(a: State, b: State, p: Params = DEFAULT, edges: tuple[float, ...] | None = None) -> float:
    """The most a fence of either side may take: half the room, never below FENCE_MIN."""
    return max(room(a, b, p, edges) / 2, p.fence_min)


def holds(a: State, b: State, p: Params = DEFAULT, edges: tuple[float, ...] | None = None) -> bool:
    """For a pair both in FENCE: neither takes more than its share."""
    s = share(a, b, p, edges) + 1e-6
    return (a.radius or 0.0) <= s and (b.radius or 0.0) <= s


def decide(me: State, friends: list[State], p: Params = DEFAULT, edges: Edges | None = None) -> Decision:
    """
    A new report from `me` (its `lat/lon/acc`; its old mode and radius are ignored). `friends`: the current state of
    each friend that shares its position (not in ghost mode, has reported at least once). `edges`: per friend, the
    distances to watch ([edges_of]); None = the default alert for everyone.
    """
    if not friends:
        return Decision(FENCE, p.fence_max_base, p.heartbeat_s)

    d_min = min(geo.distance_m(me.lat, me.lon, f.lat, f.lon) for f in friends)

    if d_min < p.near_m:
        # -- No GPS here unless the fix is rough: the phone reports only when it moves, so a rough fix would stay
        mode = CLOSE if d_min < p.close_m else NEAR
        return Decision(mode, None, p.interval(mode), high_accuracy=me.acc > p.good_accuracy, d_min=d_min,
                        wake=_wake(me, friends, p, edges))

    radius = max(p.fence_max_base, d_min / p.fence_max_div)
    for f in friends:
        radius = min(radius, share(me, f, p, _edges(edges, f.id)))

    # -- A fix rougher than the fence it would get (cell towers, a bad wifi one): the centre could be off by more than
    # -- the fence, so ask for one GPS fix first. Only once per exit: the next one is precise.
    if me.acc > p.good_accuracy and me.acc > radius:
        return Decision(NEAR, None, p.retry_high_accuracy_s, high_accuracy=True, d_min=d_min)
    return Decision(FENCE, radius, p.heartbeat_s, d_min=d_min, wake=_wake(me, friends, p, edges, radius))


def _edges(edges: Edges | None, friend: int) -> tuple[float, ...] | None:
    return None if edges is None else edges.get(friend, ())


def _wake(me: State, friends: list[State], p: Params, edges: Edges | None, radius: float | None = None) -> list[int]:
    """The friends in FENCE left with more than their share by this report: they must report and shrink."""
    new = State(me.id, me.lat, me.lon, me.acc, FENCE if radius else NEAR, radius)
    return [f.id for f in friends if f.mode == FENCE and (f.radius or 0.0) > share(new, f, p, _edges(edges, f.id)) + 1e-6]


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
