"""K-Radar simulator: N friends move around Málaga for some hours (one more in London) and report like the app does.
Prints how many reports each phone sent, its time in each mode, and every proximity alert.

    cd server; uv run python ../sim/simulate.py [--friends 6] [--hours 24] [--seed 1] [--no-push]
"""

import argparse
import sys
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import engine  # noqa: E402
from k_radar import fence  # noqa: E402


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--friends", type=int, default=6)
    ap.add_argument("--hours", type=float, default=24)
    ap.add_argument("--seed", type=int, default=1)
    ap.add_argument("--no-push", action="store_true", help="no ntfy yet: alerts only on one's own report")
    args = ap.parse_args()

    w = engine.malaga_world(n=args.friends, seed=args.seed, push=not args.no_push)
    dt = 5.0
    modes: dict[int, Counter] = {p.id: Counter() for p in w.phones}
    meetings = 0
    together: set[tuple[int, int]] = set()
    for _ in range(int(args.hours * 3600 / dt)):
        w.step(dt)
        for p in w.phones:
            modes[p.id][p.mode] += dt
        for a, b in w.pairs:
            d = w.true_distance(a, b)
            if d < fence.DEFAULT.enter_m and (a, b) not in together:
                together.add((a, b))
                meetings += 1
            elif d > fence.DEFAULT.exit_m:
                together.discard((a, b))

    total = args.hours * 3600
    print(f"{args.hours:g} h, {len(w.phones)} teléfonos, push {'sí' if w.push else 'no'}\n")
    print(f"{'teléfono':<10} {'informes':>8} {'por hora':>9}   {'FENCE':>6} {'NEAR':>6} {'CLOSE':>6}")
    for p in w.phones:
        m = modes[p.id]
        pct = {k: 100 * m[k] / total for k in (fence.FENCE, fence.NEAR, fence.CLOSE)}
        print(f"{p.name:<10} {p.reports:>8} {p.reports / args.hours:>9.1f}   "
              f"{pct[fence.FENCE]:>5.0f}% {pct[fence.NEAR]:>5.0f}% {pct[fence.CLOSE]:>5.0f}%")
    names = {p.id: p.name for p in w.phones}
    print(f"\nEncuentros reales (a menos de {fence.DEFAULT.enter_m:g} m): {meetings}")
    print(f"Avisos: {len(w.alerts)}")
    for t, a, real, _ in w.alerts:
        print(f"  {int(t // 3600):02d}:{int(t % 3600 // 60):02d}  a {names[a.to]}: {names[a.about]} está cerca "
              f"(~{a.distance_m:.0f} m; de verdad {real:.0f} m)")


if __name__ == "__main__":
    main()
