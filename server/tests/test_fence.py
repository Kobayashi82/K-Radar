import math
import random
import sys
from pathlib import Path

import pytest

from k_radar import fence, geo
from k_radar.fence import CLOSE, FENCE, NEAR, State

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "sim"))
import engine  # noqa: E402

P = fence.DEFAULT
MALAGA = (36.7213, -4.4214)
LONDON = (51.5072, -0.1276)


def offset(lat: float, lon: float, east_m: float, north_m: float) -> tuple[float, float]:
    return lat + north_m / 111_320, lon + east_m / (111_320 * math.cos(math.radians(lat)))


def check_invariant(states: dict[int, State], pending: set[int], rules: list[fence.Rule] | None = None) -> None:
    ids = sorted(states)
    for i, a in enumerate(ids):
        for b in ids[i + 1:]:
            sa, sb = states[a], states[b]
            if sa.mode != FENCE or sb.mode != FENCE or a in pending or b in pending:
                continue
            edges = None if rules is None else fence.edges_of(a, rules).get(b, ())
            assert fence.holds(sa, sb, P, edges), (sa, sb, fence.share(sa, sb, P, edges))


# ── modes ────────────────────────────────────────────────────────────


def test_alone_gets_a_big_fence():
    d = fence.decide(State(1, *MALAGA, 20, NEAR), [])
    assert d.mode == FENCE and d.radius == P.fence_max_base and d.interval_s == P.heartbeat_s


def test_modes_by_distance():
    me = State(1, *MALAGA, 10, NEAR)
    for dist, mode in ((100, CLOSE), (400, NEAR)):
        friend = State(2, *offset(*MALAGA, dist, 0), 10, NEAR)
        d = fence.decide(me, [friend])
        assert d.mode == mode and d.radius is None and not d.high_accuracy
        assert d.interval_s == P.interval(mode)


@pytest.mark.parametrize("dist", [600, 2100, 3900, 6000])
def test_beyond_near_m_always_a_fence(dist):
    # -- What kept everyone in NEAR all day (2026-12-10): friends a few km away, also in NEAR
    me = State(1, *MALAGA, 20, NEAR)
    friends = [State(2, *offset(*MALAGA, dist, 0), 20, NEAR), State(3, *offset(*MALAGA, dist + 600, 300), 20, NEAR)]
    d = fence.decide(me, friends)
    assert d.mode == FENCE and P.fence_min <= d.radius and not d.high_accuracy


def test_london_fence_is_large():
    d = fence.decide(State(1, *MALAGA, 50, NEAR), [State(2, *LONDON, 50, FENCE, 20_000)])
    assert d.mode == FENCE
    assert d.radius == pytest.approx(geo.distance_m(*MALAGA, *LONDON) / P.fence_max_div)
    assert d.radius > 80_000


def test_rough_fix_asks_for_one_gps_fix():
    friend = State(2, *offset(*MALAGA, 2000, 0), 30, FENCE, 300)
    d = fence.decide(State(1, *MALAGA, 1500, NEAR), [friend])
    assert d.mode == NEAR and d.high_accuracy and d.interval_s == P.retry_high_accuracy_s
    # -- A wifi one rougher than GOOD_ACCURACY but smaller than its fence: fine
    d = fence.decide(State(1, *MALAGA, 80, NEAR), [friend])
    assert d.mode == FENCE and not d.high_accuracy


def test_coming_close_wakes_friend_in_fence():
    friend_pos = offset(*MALAGA, 30_000, 0)
    friend = fence.decide(State(2, *friend_pos, 20, NEAR), [State(1, *MALAGA, 20, FENCE, 5000)])
    assert friend.mode == FENCE
    fs = friend.state(2, *friend_pos, 20)
    d = fence.decide(State(1, *offset(*friend_pos, -800, 0), 20, NEAR), [fs])
    assert d.mode == FENCE and d.wake == [2]
    # -- Woken, it shrinks to its share, and wakes nobody back
    d2 = fence.decide(State(2, *friend_pos, 20, NEAR), [d.state(1, *offset(*friend_pos, -800, 0), 20)])
    assert d2.mode == FENCE and d2.wake == [] and d2.radius == pytest.approx(d.radius)


def test_half_of_the_room():
    # -- Two phones 20 km apart, both in FENCE: neither takes more than half of the pair's room
    a = State(1, *MALAGA, 20, NEAR)
    b_pos = offset(*MALAGA, 20_000, 0)
    da = fence.decide(a, [State(2, *b_pos, 20, FENCE, 150)])
    sa = da.state(1, *MALAGA, 20)
    db = fence.decide(State(2, *b_pos, 20, NEAR), [sa])
    sb = db.state(2, *b_pos, 20)
    assert fence.holds(sa, sb)
    assert sa.radius + sb.radius <= fence.room(sa, sb) + 1e-6


# ── the invariant under random reports ───────────────────────────────


@pytest.mark.parametrize("seed", range(8))
def test_invariant_random_reports(seed):
    rng = random.Random(seed)
    n = rng.randint(2, 8)
    states: dict[int, State] = {}
    pending: set[int] = set()
    centre = {i: offset(*MALAGA, rng.uniform(-40_000, 40_000), rng.uniform(-40_000, 40_000)) for i in range(n)}
    if seed % 2:
        centre[0] = LONDON
    for _ in range(3000):
        # -- Woken phones report first, most of the time
        u = rng.choice(sorted(pending)) if pending and rng.random() < 0.7 else rng.randrange(n)
        lat, lon = centre[u]
        jump = rng.choice([50, 500, 2000, 8000, 30_000])
        lat, lon = offset(lat, lon, rng.uniform(-jump, jump), rng.uniform(-jump, jump))
        centre[u] = (lat, lon)
        acc = rng.choice([5, 15, 30, 60, 150, 600, 2000])
        friends = [s for i, s in states.items() if i != u]
        d = fence.decide(State(u, lat, lon, acc, NEAR), friends)
        if d.mode == FENCE:
            assert P.fence_min <= d.radius
        states[u] = d.state(u, lat, lon, acc)
        pending.discard(u)
        pending.update(d.wake)
        check_invariant(states, pending)


# ── alerts ───────────────────────────────────────────────────────────


def test_alert_hysteresis():
    armed = True
    fired = []
    for d in (2000, 800, 290, 250, 500, 900, 290, 1200, 250):
        fire, armed = fence.alert_step(d, armed)
        fired.append(fire)
    assert fired == [False, False, True, False, False, False, False, False, True]


def prox(me, pos, friends, now, armed, push=True, rules=None):
    rules = rules if rules is not None else fence.default_rules({(1, 2)})
    r = fence.proximity(me, pos, friends, now, rules, armed, push)
    return r.alerts, r.refresh, r.precise


def test_proximity_both_directions():
    armed: dict = {}
    near = offset(*MALAGA, 100, 0)
    fresh = {2: (*near, 10, 100)}
    alerts, refresh, _ = prox(1, (*MALAGA, 10), fresh, 110, armed)
    assert {(a.to, a.about) for a in alerts} == {(1, 2), (2, 1)} and refresh == []
    assert prox(1, (*MALAGA, 10), fresh, 110, armed)[:2] == ([], [])
    # -- Without push the friend hears it on its own report
    armed = {}
    alerts, _, _ = prox(1, (*MALAGA, 10), fresh, 110, armed, push=False)
    assert [(a.to, a.about) for a in alerts] == [(1, 2)]
    alerts, _, _ = prox(2, (*near, 10), {1: (*MALAGA, 10, 110)}, 120, armed, push=False)
    assert [(a.to, a.about) for a in alerts] == [(2, 1)]


def test_proximity_waits_for_a_fresh_position():
    armed: dict = {}
    near = offset(*MALAGA, 100, 0)
    alerts, refresh, _ = prox(1, (*MALAGA, 10), {2: (*near, 10, 0)}, 600, armed)
    assert alerts == [] and refresh == [2]
    # -- A rough position (wifi) of the friend: woken too; a rough one of mine: my next, with GPS
    alerts, refresh, _ = prox(1, (*MALAGA, 10), {2: (*near, 400, 600)}, 600, armed)
    assert alerts == [] and refresh == [2]
    alerts, refresh, precise = prox(1, (*MALAGA, 400), {2: (*near, 10, 600)}, 600, armed)
    assert alerts == [] and refresh == [] and precise


def test_far_and_kilometre_rules():
    rules = [fence.Rule(7, 1, 2, fence.FAR_RULE, 5000), fence.Rule(8, 1, 2, fence.NEAR_RULE, 2000)]
    armed: dict = {}
    pos = lambda m: offset(*MALAGA, m, 0)  # noqa: E731
    # -- 1 km: the near one fires (wifi accuracy is fine for 2 km), the far one stays armed
    alerts, _, _ = prox(1, (*MALAGA, 150), {2: (*pos(1000), 150, 0)}, 60, armed, rules=rules)
    assert [(a.kind, a.threshold_m) for a in alerts] == [("near", 2000)]
    # -- 6 km: the far one; 2.5 km is not enough to re-arm the near one (3 km), 3.5 km is
    alerts, _, _ = prox(1, (*MALAGA, 150), {2: (*pos(6000), 150, 100)}, 120, armed, rules=rules)
    assert [(a.kind, a.threshold_m) for a in alerts] == [("far", 5000)]
    assert armed[(8, 1, 2)] is True
    alerts, _, _ = prox(1, (*MALAGA, 150), {2: (*pos(1000), 150, 200)}, 220, armed, rules=rules)
    assert [a.threshold_m for a in alerts] == [2000]
    # -- Edges for the geofences: where each rule fires and re-arms
    assert fence.edges_of(1, rules) == {2: (2000.0, 3000.0, 5000 / 1.5, 5000.0)}


# ── the simulator: moving at up to V_MAX, exits reported up to T_LAT late ──


@pytest.mark.parametrize("seed", [1, 2, 3, 4, 5, 6, 7, 8])
def test_simulation_detects_meetings(seed):
    w = engine.malaga_world(n=6, seed=seed)
    hours = 12
    dt = 5.0
    close_since: dict[tuple[int, int], float] = {}
    last_far: dict[tuple[int, int], float] = {}
    misses = []
    for _ in range(int(hours * 3600 / dt)):
        w.step(dt)
        check_invariant(w.states, w.pending)
        for a, b in w.pairs:
            d = w.true_distance(a, b)
            key = (a, b)
            if d > P.exit_m:
                last_far[key] = w.t
                close_since.pop(key, None)
            elif d < P.enter_m - 100:
                start = close_since.setdefault(key, w.t)
                # -- Together for 3 minutes: someone must have been told since they were last apart
                if w.t - start == 180:
                    told = [t for t, al, _, _ in w.alerts if {al.to, al.about} == {a, b} and t >= last_far.get(key, 0)]
                    if not told:
                        misses.append((key, start))
    assert not misses, misses
    # -- Nobody is told about someone far away
    for t, al, real, speed in w.alerts:
        assert al.distance_m < P.enter_m
        # -- Precise unless someone drives past (then they were near up to ALERT_FRESH_S ago)
        if speed < 3:
            assert real < P.enter_m + 150, (t, al, real)
    # -- The one in London never has to report more than the heartbeat
    london = w.phones[-1]
    assert london.reports <= hours * 3600 / P.heartbeat_s + 2


@pytest.mark.parametrize("seed", [1, 2, 3, 4])
def test_simulation_with_rules_at_several_distances(seed):
    """Phase 7: «a menos de 2 km», «a menos de 500 m» and «a más de 5 km», for every pair. Each fires once per
    crossing (re-armed in between), and no crossing that lasts goes unseen."""
    base = engine.malaga_world(n=5, seed=seed, far=False)
    rules = []
    for i, (a, b) in enumerate(sorted(base.pairs)):
        rules += [fence.Rule(10 * i + 1, a, b, fence.NEAR_RULE, 2000), fence.Rule(10 * i + 2, b, a, fence.NEAR_RULE, 500),
                  fence.Rule(10 * i + 3, a, b, fence.FAR_RULE, 5000)]
    w = engine.World(base.phones, base.pairs, seed=seed, rules=rules)
    dt = 5.0
    # -- Per rule: when its condition started holding (well inside it) and when it last re-armed (well beyond)
    since: dict[tuple, float] = {}
    rearmed: dict[tuple, float] = {}
    misses = []
    for _ in range(int(10 * 3600 / dt)):
        w.step(dt)
        check_invariant(w.states, w.pending, rules)
        for r in rules:
            d = w.true_distance(r.owner, r.about)
            margin = 300
            inside = d < r.distance - margin if r.kind == fence.NEAR_RULE else d > r.distance + margin
            beyond = d > r.rearm() + margin if r.kind == fence.NEAR_RULE else d < r.rearm() - margin
            if beyond:
                rearmed[r.key] = w.t
                since.pop(r.key, None)
            elif inside:
                start = since.setdefault(r.key, w.t)
                if w.t - start == 300:
                    told = [t for t, al, _, _ in w.alerts if (al.to, al.about, al.threshold_m, al.kind) ==
                            (r.owner, r.about, r.distance, r.kind) and t >= rearmed.get(r.key, 0)]
                    if not told:
                        misses.append((r, start))
    assert not misses, misses[:5]
    for t, al, real, speed in w.alerts:
        if al.kind == fence.NEAR_RULE:
            assert al.distance_m < al.threshold_m
        else:
            assert al.distance_m > al.threshold_m
